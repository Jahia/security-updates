package org.jahia.community.securityupdates.feed;

import com.sun.net.httpserver.HttpServer;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.jahia.services.notification.HttpClientService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Which client a request goes through, and the screening of the module on a Jahia that does not screen outbound
 * requests itself (before 8.2.3.6). The store is a loopback server: an internal address.
 */
class JahiaHttpFetcherScreeningTest {

    private static final String BODY = "{\"schemaVersion\":1}";

    private HttpServer server;
    private String url;
    private CloseableHttpClient jahiaClient;
    private HttpClientService httpClientService;
    private final Map<String, String> properties = new HashMap<>();
    private JahiaHttpFetcher.HostResolver dns = java.net.InetAddress::getAllByName;
    private JahiaHttpFetcher fetcher;
    /** Whether the URL goes through the JVM's HTTP proxy. */
    private boolean proxied;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/feed.json", exchange -> {
            byte[] bytes = BODY.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort() + "/feed.json";
        jahiaClient = HttpClients.createDefault();
        httpClientService = mock(HttpClientService.class);
        when(httpClientService.getHttpClient(anyString())).thenReturn(jahiaClient);
        when(httpClientService.getRequestConfigBuilder(any())).thenReturn(RequestConfig.custom());
    }

    @AfterEach
    void tearDown() throws IOException {
        if (fetcher != null) {
            fetcher.deactivate();
        }
        server.stop(0);
        jahiaClient.close();
    }

    private JahiaHttpFetcher fetcher(boolean jahiaScreens) {
        fetcher = new JahiaHttpFetcher(JahiaHttpFetcher.Timeouts.DEFAULT, jahiaScreens,
                () -> ScreeningSettings.read(properties::get), host -> dns.resolve(host), uri -> proxied);
        fetcher.setHttpClientService(httpClientService);
        return fetcher;
    }

    private void blocking() {
        properties.put("jahia.httpClient.blockInternalAddresses", "true");
    }

    private HttpResult get(JahiaHttpFetcher f) throws IOException {
        return f.get(url, Collections.emptyMap(), 1024);
    }

    @Test
    @DisplayName("Jahia screens (8.2.3.6+): Jahia's client is used, whatever jahia.properties says")
    void jahiaScreens() throws IOException {
        blocking();

        assertThat(get(fetcher(true)).getBody()).isEqualTo(BODY);
        verify(httpClientService).getHttpClient(url);
    }

    @Test
    @DisplayName("older Jahia, screening off (the default): Jahia's client is used, as on a default 8.2.3.x")
    void olderJahiaScreeningOff() throws IOException {
        assertThat(get(fetcher(false)).getBody()).isEqualTo(BODY);
        verify(httpClientService).getHttpClient(url);
    }

    @Test
    @DisplayName("older Jahia, screening on, no proxy: the module's client refuses an internal address at connect time")
    void olderJahiaRefusesInternal() {
        blocking();
        JahiaHttpFetcher f = fetcher(false);

        assertThatThrownBy(() -> get(f)).isInstanceOf(OutboundRequestRefusedException.class);
        verify(httpClientService, never()).getHttpClient(anyString());
    }

    @Test
    @DisplayName("older Jahia, screening on: an allowed internal host is fetched through the module's client")
    void olderJahiaAllowedHost() throws IOException {
        blocking();
        properties.put("jahia.httpClient.allowedInternalHosts", "127.0.0.1");

        assertThat(get(fetcher(false)).getBody()).isEqualTo(BODY);
        verify(httpClientService, never()).getHttpClient(anyString());
    }

    @Test
    @DisplayName("older Jahia, screening on, behind a proxy: the target is screened before Jahia's client is asked")
    void olderJahiaProxiedTargetRefused() {
        blocking();
        proxied = true;
        JahiaHttpFetcher f = fetcher(false);

        assertThatThrownBy(() -> get(f)).isInstanceOf(OutboundRequestRefusedException.class);
        verify(httpClientService, never()).getHttpClient(anyString());
    }

    @Test
    @DisplayName("older Jahia, screening on, behind a proxy: an allowed target goes through the module's client, never "
            + "Jahia's (whose proxy lookup fails on Jahia 8.2.2.0 and JDK 14+, which then connects directly, unscreened)")
    void olderJahiaProxiedTargetAllowed() throws IOException {
        blocking();
        properties.put("jahia.httpClient.allowedInternalHosts", "127.0.0.1");
        proxied = true;

        assertThat(get(fetcher(false)).getBody()).isEqualTo(BODY);
        verify(httpClientService, never()).getHttpClient(anyString());
    }

    @Test
    @DisplayName("older Jahia, screening on: the module's client goes through the JVM proxy, which is exempt from the "
            + "screening, after the target was screened")
    void throughTheJvmProxy() throws IOException {
        blocking();
        dns = host -> "store.example".equals(host)
                ? new java.net.InetAddress[]{java.net.InetAddress.getByName("8.8.8.8")}
                : java.net.InetAddress.getAllByName(host);
        String[] keys = {"http.proxyHost", "http.proxyPort", "http.nonProxyHosts"};
        String[] saved = new String[keys.length];
        for (int i = 0; i < keys.length; i++) {
            saved[i] = System.getProperty(keys[i]);
        }
        try {
            // the loopback server acts as the proxy: it gets "GET http://store.example/feed.json"
            System.setProperty("http.proxyHost", "127.0.0.1");
            System.setProperty("http.proxyPort", String.valueOf(server.getAddress().getPort()));
            System.clearProperty("http.nonProxyHosts");
            fetcher = new JahiaHttpFetcher(JahiaHttpFetcher.Timeouts.DEFAULT, false,
                    () -> ScreeningSettings.read(properties::get), host -> dns.resolve(host), JahiaHttpFetcher::isProxied);
            fetcher.setHttpClientService(httpClientService);

            assertThat(fetcher.get("http://store.example/feed.json", Collections.emptyMap(), 1024).getBody()).isEqualTo(BODY);
            verify(httpClientService, never()).getHttpClient(anyString());
        } finally {
            for (int i = 0; i < keys.length; i++) {
                if (saved[i] == null) {
                    System.clearProperty(keys[i]);
                } else {
                    System.setProperty(keys[i], saved[i]);
                }
            }
        }
    }

    @Test
    @DisplayName("older Jahia, screening on: a store on the proxy host, reached directly (a loopback proxy is never "
            + "proxied), is screened: the exemption covers the connection to the proxy only (SECUPD-SEC-003)")
    void proxyHostReachedDirectlyIsScreened() {
        blocking();
        String saved = System.getProperty("http.proxyHost");
        try {
            System.setProperty("http.proxyHost", "127.0.0.1");
            JahiaHttpFetcher f = fetcher(false);

            assertThatThrownBy(() -> get(f)).isInstanceOf(OutboundRequestRefusedException.class);
            verify(httpClientService, never()).getHttpClient(anyString());
        } finally {
            if (saved == null) {
                System.clearProperty("http.proxyHost");
            } else {
                System.setProperty("http.proxyHost", saved);
            }
        }
    }

    @Test
    @DisplayName("older Jahia, screening on: a store on the proxy host, reached directly, stays reachable when allowed")
    void proxyHostReachedDirectlyAllowed() throws IOException {
        blocking();
        properties.put("jahia.httpClient.allowedInternalHosts", "127.0.0.1");
        String saved = System.getProperty("http.proxyHost");
        try {
            System.setProperty("http.proxyHost", "127.0.0.1");

            assertThat(get(fetcher(false)).getBody()).isEqualTo(BODY);
        } finally {
            if (saved == null) {
                System.clearProperty("http.proxyHost");
            } else {
                System.setProperty("http.proxyHost", saved);
            }
        }
    }

    @Test
    @DisplayName("behind a proxy, a numeric host that the proxy may read otherwise than Java (0177.0.0.1) is refused")
    void ambiguousNumericProxiedTarget() {
        blocking();
        proxied = true;
        JahiaHttpFetcher f = fetcher(false);

        assertThatThrownBy(() -> f.get("http://0177.0.0.1/feed.json", Collections.emptyMap(), 1024))
                .isInstanceOf(OutboundRequestRefusedException.class);
        assertThatThrownBy(() -> f.get("http://017700000001/feed.json", Collections.emptyMap(), 1024))
                .isInstanceOf(OutboundRequestRefusedException.class);
        verify(httpClientService, never()).getHttpClient(anyString());
    }

    @Test
    @DisplayName("behind a proxy, a target this server cannot resolve is left to the proxy by default: not refused")
    void unresolvableProxiedTargetDeferred() {
        blocking();
        proxied = true;
        dns = host -> {
            throw new UnknownHostException(host);
        };
        JahiaHttpFetcher f = fetcher(false);

        // past the screening; the test has no proxy, so the module's client then fails to resolve the name itself
        assertThatThrownBy(() -> get(f)).isInstanceOf(UnknownHostException.class)
                .isNotInstanceOf(OutboundRequestRefusedException.class);
        verify(httpClientService, never()).getHttpClient(anyString());
    }

    @Test
    @DisplayName("behind a proxy, with blockUnresolvableProxiedTargets, a target this server cannot resolve is refused")
    void unresolvableProxiedTargetRefused() {
        blocking();
        properties.put("jahia.httpClient.blockUnresolvableProxiedTargets", "true");
        proxied = true;
        dns = host -> {
            throw new UnknownHostException(host);
        };
        JahiaHttpFetcher f = fetcher(false);

        assertThatThrownBy(() -> get(f)).isInstanceOf(OutboundRequestRefusedException.class);
        verify(httpClientService, never()).getHttpClient(anyString());
    }

    @Test
    @DisplayName("the JVM's proxy settings decide the route, as for Jahia's client: never a proxy for loopback")
    void proxyDecision() throws Exception {
        String saved = System.getProperty("http.proxyHost");
        System.setProperty("http.proxyHost", "proxy.example");
        try {
            assertThat(JahiaHttpFetcher.isProxied(new java.net.URI("http://store.example/feed.json"))).isTrue();
            assertThat(JahiaHttpFetcher.isProxied(new java.net.URI(url))).isFalse();
        } finally {
            if (saved == null) {
                System.clearProperty("http.proxyHost");
            } else {
                System.setProperty("http.proxyHost", saved);
            }
        }
        assertThat(JahiaHttpFetcher.isProxied(new java.net.URI("http://store.example/feed.json")))
                .isEqualTo(saved != null);
    }

    @Test
    @DisplayName("Jahia's own screening is detected by its class")
    void detection() {
        // the test sources hold a double of Jahia's class; a name that does not exist is not found
        assertThat(JahiaHttpFetcher.isClassPresent(JahiaHttpFetcher.JAHIA_SCREENING_CLASS)).isTrue();
        assertThat(JahiaHttpFetcher.isClassPresent("org.jahia.services.notification.NoSuchResolver")).isFalse();
    }
}
