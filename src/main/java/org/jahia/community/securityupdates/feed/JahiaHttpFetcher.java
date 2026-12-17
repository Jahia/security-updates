package org.jahia.community.securityupdates.feed;

import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.auth.AuthScope;
import org.apache.hc.client5.http.auth.UsernamePasswordCredentials;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.auth.BasicCredentialsProvider;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.impl.routing.SystemDefaultRoutePlanner;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.jahia.services.notification.HttpClientService;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * {@link HttpFetcher} over Jahia's {@link HttpClientService}, so that Jahia's proxy settings and its outbound
 * request screening apply. The URLs come from settings an {@code adminTemplates} user can change, so this class
 * never uses an unscreened client ({@code getHttpClientForConfiguredTarget}).
 *
 * <p>Screening ({@code jahia.httpClient.blockInternalAddresses}, off unless set to true):
 * <ul>
 * <li>Jahia 8.2.3.6 and later screen in {@link HttpClientService#getHttpClient(String)} itself
 * ({@code SsrfProtectionDnsResolver}): every request goes through that client.</li>
 * <li>On an older Jahia, while the screening is off, the same: Jahia's client.</li>
 * <li>On an older Jahia, with the screening on, every request goes through the module's own client, never Jahia's:
 * its DNS resolver ({@link ScreenedDnsResolver}) refuses internal addresses when the connection is opened, which
 * also covers DNS rebinding. It follows the JVM proxy settings, as Jahia's client does ({@code http(s).proxyHost},
 * {@code proxyPort}, {@code proxyUser}, {@code proxyPassword}, {@code http.nonProxyHosts}); the proxy hosts are
 * exempt, and a target reached through a proxy is resolved and screened here first, as Jahia's own screening does
 * for a proxied route. Jahia's client is not used there because Jahia 8.2.2.0 looks its proxy client up under a
 * key that does not match on Java 14 and later, and then hands back its direct client, unscreened.</li>
 * </ul>
 *
 * <p>The status code is kept
 * for every response, which {@code HttpClientService.executeGet} does not do. Redirects are not followed and
 * every request is bounded in time and size.
 *
 * <p>Time bounds: the connection, then each read of the socket (response timeout), and the whole request (read
 * deadline, counted from the start of the request): a watchdog thread aborts the request when the read deadline
 * passes, so a body that trickles in, each byte within the response timeout, cannot hold the check thread.
 *
 * <p>The HTTP client reads the rest of a body that its handler did not read to the end (to reuse the connection),
 * with no size or time bound. So a body that is not read to the end (an error status, a body too large, the
 * deadline) is never left to the client: the request is aborted, which closes the connection instead.
 */
@Component(service = HttpFetcher.class)
public class JahiaHttpFetcher implements HttpFetcher {

    /** Bytes kept of the body of a response whose status is not 200. */
    static final int MAX_ERROR_BODY_BYTES = 4096;
    static final String DEADLINE_EXCEEDED = "Response read deadline exceeded";
    /** Present from Jahia 8.2.3.6: Jahia then screens outbound requests itself. */
    static final String JAHIA_SCREENING_CLASS = "org.jahia.services.notification.SsrfProtectionDnsResolver";
    private static final long WATCHDOG_KEEP_ALIVE_SECONDS = 30;
    /** As Jahia's own pool: 2 connections per route. */
    private static final int MAX_CONNECTIONS_PER_ROUTE = 2;
    private static final int MAX_CONNECTIONS = 20;
    /** A kept-alive connection is closed after that long unused, so a host removed from the allow-list stays out. */
    private static final long IDLE_CONNECTION_SECONDS = 30;
    private static final Logger logger = LoggerFactory.getLogger(JahiaHttpFetcher.class);

    /** Resolves a host name to its addresses; a seam for the tests. */
    interface HostResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private final Timeouts timeouts;
    private final boolean jahiaScreens;
    private final Supplier<ScreeningSettings> screeningSettings;
    private final HostResolver hostResolver;
    private final Predicate<URI> proxied;
    /** The module's own screened client, built on first use (older Jahia, screening on); closed on deactivation. */
    private CloseableHttpClient screenedClient;
    private boolean stopped;
    /** Requests in flight, aborted by {@link #cancelAll()}. */
    private final Set<HttpGet> inFlight = ConcurrentHashMap.newKeySet();
    /** Aborts each request at its read deadline; its daemon thread ends when no request is in flight. */
    private final ScheduledThreadPoolExecutor watchdog;
    private HttpClientService httpClientService;

    public JahiaHttpFetcher() {
        this(Timeouts.DEFAULT);
    }

    JahiaHttpFetcher(Timeouts timeouts) {
        this(timeouts, isClassPresent(JAHIA_SCREENING_CLASS), ScreeningSettings::fromJahia, InetAddress::getAllByName,
                JahiaHttpFetcher::isProxied);
    }

    /**
     * @param proxied whether a URL goes through an HTTP proxy; the JVM's {@link ProxySelector} decides, as in Jahia's
     *                client selection, and it never sends a loopback address to a proxy
     */
    JahiaHttpFetcher(Timeouts timeouts, boolean jahiaScreens, Supplier<ScreeningSettings> screeningSettings,
            HostResolver hostResolver, Predicate<URI> proxied) {
        this.timeouts = timeouts;
        this.jahiaScreens = jahiaScreens;
        this.screeningSettings = screeningSettings;
        this.hostResolver = hostResolver;
        this.proxied = proxied;
        watchdog = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "security-updates-http-deadline");
            thread.setDaemon(true);
            return thread;
        });
        watchdog.setRemoveOnCancelPolicy(true);
        watchdog.setKeepAliveTime(WATCHDOG_KEEP_ALIVE_SECONDS, TimeUnit.SECONDS);
        watchdog.allowCoreThreadTimeOut(true);
    }

    /** Static mandatory reference, set by Declarative Services before the component is used. */
    @Reference
    void setHttpClientService(HttpClientService httpClientService) {
        this.httpClientService = httpClientService;
    }

    @Override
    public HttpResult get(String url, Map<String, String> headers, int maxBytes) throws IOException {
        HttpClientService service = httpClientService;
        if (service == null) {
            throw new IOException("Jahia HTTP client service not available");
        }
        Selected selected = selectClient(service, url);
        CloseableHttpClient client = selected.client;
        HttpGet request = new HttpGet(url);
        RequestConfig.Builder builder = selected.isModuleClient ? RequestConfig.custom()
                : service.getRequestConfigBuilder(client);
        RequestConfig config = connectTimeout(builder, timeouts.connect)
                .setConnectionRequestTimeout(Timeout.ofMilliseconds(timeouts.connect.toMillis()))
                .setResponseTimeout(Timeout.ofMilliseconds(timeouts.response.toMillis()))
                .setRedirectsEnabled(false)
                .build();
        request.setConfig(config);
        headers.forEach(request::addHeader);

        long deadlineNanos = timeouts.readDeadline.toNanos();
        long deadline = System.nanoTime() + deadlineNanos;
        AtomicBoolean timedOut = new AtomicBoolean();
        ScheduledFuture<?> abortAtDeadline;
        try {
            abortAtDeadline = watchdog.schedule(() -> {
                timedOut.set(true);
                request.cancel();
            }, deadlineNanos, TimeUnit.NANOSECONDS);
        } catch (RejectedExecutionException e) {
            throw new IOException("The HTTP fetcher is stopped", e);
        }
        inFlight.add(request);
        AtomicReference<HttpResult> handled = new AtomicReference<>();
        try {
            return client.execute(request, response -> {
                HttpResult result = read(request, response, maxBytes, deadline);
                handled.set(result);
                return result;
            });
        } catch (IOException e) {
            HttpResult result = handled.get();
            if (result != null) {
                // the response was read; only the release of the aborted connection failed
                return result;
            }
            if (timedOut.get()) {
                throw new SocketTimeoutException(DEADLINE_EXCEEDED);
            }
            throw e;
        } finally {
            abortAtDeadline.cancel(false);
            inFlight.remove(request);
        }
    }

    /** The client of one request, and whether it is the module's own. */
    private static final class Selected {
        private final CloseableHttpClient client;
        private final boolean isModuleClient;

        Selected(CloseableHttpClient client, boolean isModuleClient) {
            this.client = client;
            this.isModuleClient = isModuleClient;
        }
    }

    /**
     * The client for one URL, by the list of the class comment. Throws {@link OutboundRequestRefusedException} when
     * the module's screening refuses a proxied target.
     */
    private Selected selectClient(HttpClientService service, String url) throws IOException {
        if (jahiaScreens) {
            return new Selected(service.getHttpClient(url), false);
        }
        ScreeningSettings settings = screeningSettings.get();
        if (!settings.isBlocking()) {
            return new Selected(service.getHttpClient(url), false);
        }
        URI uri = toUri(url);
        if (proxied.test(uri)) {
            screenProxiedTarget(uri.getHost(), settings);
        } else {
            screenDirectProxyHost(uri.getHost(), settings);
        }
        return new Selected(screenedClient(), true);
    }

    /**
     * The resolver of the module's client never screens the JVM proxy hosts, because the connection to the proxy
     * resolves them. A store on one of those hosts that the request reaches directly (a loopback proxy is never
     * proxied, nor a host of {@code http.nonProxyHosts}) would then go unscreened: it is screened here. The proxy host
     * is the server owner's, so its address does not change between this check and the connection.
     */
    private void screenDirectProxyHost(String host, ScreeningSettings settings) throws IOException {
        String bareHost = bare(host);
        if (ScreenedDnsResolver.jvmProxyHosts().contains(InternalAddresses.canonicalize(bareHost))) {
            ScreenedDnsResolver.screen(bareHost, hostResolver.resolve(bareHost), settings);
        }
    }

    private static String bare(String host) {
        return host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
    }

    private static URI toUri(String url) throws IOException {
        try {
            URI uri = new URI(url);
            if (uri.getHost() == null) {
                throw new IOException("No host in the URL");
            }
            return uri;
        } catch (java.net.URISyntaxException e) {
            throw new IOException("Invalid URL", e);
        }
    }

    /**
     * Whether the JVM's proxy settings send this URL through an HTTP proxy: the same {@link ProxySelector} as the route
     * planner of the module's client. The default selector never proxies the hosts of {@code http.nonProxyHosts},
     * which by default include loopback.
     */
    static boolean isProxied(URI uri) {
        ProxySelector selector = ProxySelector.getDefault();
        if (selector == null) {
            return false;
        }
        for (Proxy proxy : selector.select(uri)) {
            if (proxy.type() == Proxy.Type.HTTP) {
                return true;
            }
        }
        return false;
    }

    /**
     * The proxy resolves the target, so this server cannot screen the connection itself: it resolves the name here
     * and screens that answer, best effort. A name this server cannot resolve is left to the proxy, unless
     * {@code jahia.httpClient.blockUnresolvableProxiedTargets} is true.
     */
    private void screenProxiedTarget(String host, ScreeningSettings settings) throws OutboundRequestRefusedException {
        String bareHost = bare(host);
        if (settings.getAllowedHosts().contains(InternalAddresses.canonicalize(bareHost))) {
            return;
        }
        if (InternalAddresses.isAmbiguousNumericHost(bareHost)) {
            throw new OutboundRequestRefusedException("The host '" + bareHost
                    + "' is a numeric form that the proxy may read as another address");
        }
        InetAddress[] addresses;
        try {
            addresses = hostResolver.resolve(bareHost);
        } catch (UnknownHostException e) {
            if (settings.isBlockingUnresolvableProxiedTargets()) {
                throw new OutboundRequestRefusedException("The host '" + bareHost
                        + "' cannot be resolved by this server to be screened", e);
            }
            // WARN, as Jahia does from 8.2.3.6: the screening of this store is left to the proxy
            logger.warn("Security updates: the host '{}' cannot be resolved here to be screened; the proxy resolves it."
                    + " Set '{}=true' in jahia.properties to refuse such hosts.", bareHost,
                    ScreeningSettings.BLOCK_UNRESOLVABLE_PROXIED_TARGETS);
            return;
        }
        ScreenedDnsResolver.screen(bareHost, addresses, settings);
    }

    private synchronized CloseableHttpClient screenedClient() throws IOException {
        if (stopped) {
            throw new IOException("The HTTP fetcher is stopped");
        }
        if (screenedClient == null) {
            DnsResolver dns = new ScreenedDnsResolver(new DnsResolver() {
                @Override
                public InetAddress[] resolve(String host) throws UnknownHostException {
                    return hostResolver.resolve(host);
                }

                @Override
                public String resolveCanonicalHostname(String host) throws UnknownHostException {
                    return SystemDefaultDnsResolver.INSTANCE.resolveCanonicalHostname(host);
                }
            }, screeningSettings, ScreenedDnsResolver::jvmProxyHosts);
            HttpClientBuilder builder = HttpClients.custom()
                    .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create()
                            .setDnsResolver(dns)
                            .setMaxConnPerRoute(MAX_CONNECTIONS_PER_ROUTE)
                            .setMaxConnTotal(MAX_CONNECTIONS)
                            .build())
                    .evictExpiredConnections()
                    .evictIdleConnections(TimeValue.ofSeconds(IDLE_CONNECTION_SECONDS))
                    .disableCookieManagement()
                    .disableRedirectHandling()
                    .disableAutomaticRetries();
            ProxySelector selector = ProxySelector.getDefault();
            if (selector != null) {
                builder.setRoutePlanner(new SystemDefaultRoutePlanner(selector));
            }
            BasicCredentialsProvider proxyCredentials = proxyCredentials();
            if (proxyCredentials != null) {
                builder.setDefaultCredentialsProvider(proxyCredentials);
            }
            screenedClient = builder.build();
        }
        return screenedClient;
    }

    /**
     * The credentials of the JVM proxies, read as Jahia's client reads them ({@code http(s).proxyUser} and
     * {@code proxyPassword}), for their host only; null when none is set. Never logged.
     */
    private static BasicCredentialsProvider proxyCredentials() {
        BasicCredentialsProvider provider = null;
        for (String protocol : new String[]{"http", "https"}) {
            String host = System.getProperty(protocol + ".proxyHost");
            String user = System.getProperty(protocol + ".proxyUser");
            if (host == null || host.trim().isEmpty() || user == null || user.isEmpty()) {
                continue;
            }
            if (provider == null) {
                provider = new BasicCredentialsProvider();
            }
            String password = System.getProperty(protocol + ".proxyPassword", "");
            provider.setCredentials(new AuthScope(host.trim(), Integer.getInteger(protocol + ".proxyPort", -1)),
                    new UsernamePasswordCredentials(user, password.toCharArray()));
        }
        return provider;
    }

    /** Whether a class can be loaded from the Jahia API, without initialising it. */
    static boolean isClassPresent(String className) {
        try {
            Class.forName(className, false, HttpClientService.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /**
     * Jahia owns and shares the HTTP client, so its connection manager cannot be given a per-request connect
     * timeout; the request-level setting, deprecated in HttpClient 5.2 in favour of the connection manager, is the
     * only way to bound the connection of one request.
     */
    @SuppressWarnings({"deprecation", "java:S1874"})
    private static RequestConfig.Builder connectTimeout(RequestConfig.Builder builder, Duration connect) {
        return builder.setConnectTimeout(Timeout.ofMilliseconds(connect.toMillis()));
    }

    /**
     * Reads a 200 body to its end, or aborts the request. Reads at most {@link #MAX_ERROR_BODY_BYTES} of any other
     * status, then aborts the request: the status is what matters, and the rest of the body is never read.
     */
    private static HttpResult read(HttpGet request, ClassicHttpResponse response, int maxBytes, long deadline)
            throws IOException {
        int status = response.getCode();
        HttpEntity entity = response.getEntity();
        if (status != HttpStatus.OK) {
            return new HttpResult(status, readErrorBody(request, entity, deadline));
        }
        try {
            if (entity != null && entity.getContentLength() > maxBytes) {
                throw new ResponseTooLargeException(maxBytes);
            }
            return new HttpResult(status, BoundedReader.read(entity == null ? null : entity.getContent(), maxBytes,
                    deadline, false));
        } catch (IOException | RuntimeException e) {
            request.cancel();
            throw e;
        }
    }

    /** The first bytes of an error body, or what came of them before the deadline or a failure; then aborts. */
    private static String readErrorBody(HttpGet request, HttpEntity entity, long deadline) {
        try {
            InputStream body = entity == null ? null : entity.getContent();
            return BoundedReader.read(body, MAX_ERROR_BODY_BYTES, deadline, true);
        } catch (IOException e) {
            return "";
        } finally {
            request.cancel();
        }
    }

    @Override
    public void cancelAll() {
        for (HttpGet request : inFlight) {
            request.cancel();
        }
    }

    /** Aborts the requests in flight and stops the watchdog thread; later requests fail. */
    @Deactivate
    void deactivate() {
        cancelAll();
        watchdog.shutdownNow();
        CloseableHttpClient client;
        synchronized (this) {
            stopped = true;
            client = screenedClient;
            screenedClient = null;
        }
        if (client != null) {
            try {
                client.close();
            } catch (IOException e) {
                logger.debug("Security updates: could not close the HTTP client", e);
            }
        }
    }

    /** Time bounds of one request. */
    static final class Timeouts {
        static final Timeouts DEFAULT = new Timeouts(Duration.ofSeconds(10), Duration.ofSeconds(30), Duration.ofSeconds(60));

        private final Duration connect;
        private final Duration response;
        private final Duration readDeadline;

        /**
         * @param connect      to connect, and to get a connection from the pool
         * @param response     between two packets of the response
         * @param readDeadline to read the whole body
         */
        Timeouts(Duration connect, Duration response, Duration readDeadline) {
            this.connect = connect;
            this.response = response;
            this.readDeadline = readDeadline;
        }

        Duration getConnect() {
            return connect;
        }

        Duration getResponse() {
            return response;
        }

        Duration getReadDeadline() {
            return readDeadline;
        }
    }
}
