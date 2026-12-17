package org.jahia.community.securityupdates.feed;

import org.apache.hc.client5.http.DnsResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The DNS resolver of the module's own HTTP client (Jahia before 8.2.3.6): it refuses a host that resolves to an
 * internal address while the screening is on, as Jahia's {@code SsrfProtectionDnsResolver} does. It runs when the
 * connection is opened, on the addresses the connection uses, so a name that changes its answer (DNS rebinding) is
 * screened too. The JVM proxy hosts are exempt, as in Jahia's screening: the connection to a proxy resolves the proxy,
 * and the target is screened before the request (JahiaHttpFetcher).
 */
final class ScreenedDnsResolver implements DnsResolver {

    private static final Logger logger = LoggerFactory.getLogger(ScreenedDnsResolver.class);

    private final DnsResolver delegate;
    private final Supplier<ScreeningSettings> settings;
    private final Supplier<Set<String>> exemptHosts;

    ScreenedDnsResolver(DnsResolver delegate, Supplier<ScreeningSettings> settings) {
        this(delegate, settings, Collections::emptySet);
    }

    /** @param exemptHosts canonical host names never screened: the proxies */
    ScreenedDnsResolver(DnsResolver delegate, Supplier<ScreeningSettings> settings, Supplier<Set<String>> exemptHosts) {
        this.delegate = delegate;
        this.settings = settings;
        this.exemptHosts = exemptHosts;
    }

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
        InetAddress[] addresses = delegate.resolve(host);
        if (!exemptHosts.get().contains(InternalAddresses.canonicalize(host))) {
            screen(host, addresses, settings.get());
        }
        return addresses;
    }

    /** The hosts of the JVM proxy settings ({@code http.proxyHost}, {@code https.proxyHost}), canonical. */
    static Set<String> jvmProxyHosts() {
        Set<String> hosts = new HashSet<>();
        for (String key : new String[]{"http.proxyHost", "https.proxyHost"}) {
            String host = InternalAddresses.canonicalize(System.getProperty(key));
            if (!host.isEmpty()) {
                hosts.add(host);
            }
        }
        return hosts;
    }

    /**
     * Screened too: HttpClient 5.5 and later call this overload, which HttpClient 5.1 (Jahia 8.2.2) does not have,
     * hence no {@code @Override}. It does not rely on a default method of the interface.
     */
    @SuppressWarnings("java:S1161")
    public List<InetSocketAddress> resolve(String host, int port) throws UnknownHostException {
        InetAddress[] addresses = resolve(host);
        List<InetSocketAddress> result = new ArrayList<>(addresses.length);
        for (InetAddress address : addresses) {
            result.add(new InetSocketAddress(address, port));
        }
        return result;
    }

    @Override
    public String resolveCanonicalHostname(String host) throws UnknownHostException {
        return delegate.resolveCanonicalHostname(host);
    }

    /**
     * Refuses the host when the screening is on, the host is not allowed, and one of its addresses is internal and not
     * allowed either.
     */
    static void screen(String host, InetAddress[] addresses, ScreeningSettings settings)
            throws OutboundRequestRefusedException {
        if (!settings.isBlocking() || settings.getAllowedHosts().contains(InternalAddresses.canonicalize(host))) {
            return;
        }
        for (InetAddress address : addresses) {
            if (InternalAddresses.isInternal(address)
                    && !settings.getAllowedHosts().contains(InternalAddresses.canonicalize(address.getHostAddress()))) {
                logger.warn("Security updates: refused a request to the host '{}', which resolves to the internal address {}."
                        + " Add the host to '{}' in jahia.properties to allow it.", host, address.getHostAddress(),
                        ScreeningSettings.ALLOWED_INTERNAL_HOSTS);
                throw new OutboundRequestRefusedException("Access to internal address " + address.getHostAddress()
                        + " (host '" + host + "') is not allowed");
            }
        }
    }
}
