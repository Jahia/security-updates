package org.jahia.community.securityupdates.feed;

import org.apache.hc.client5.http.DnsResolver;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ScreenedDnsResolverTest {

    private final Map<String, InetAddress[]> names = new HashMap<>();
    private final Map<String, String> properties = new HashMap<>();
    private final DnsResolver dns = new DnsResolver() {
        @Override
        public InetAddress[] resolve(String host) throws UnknownHostException {
            InetAddress[] addresses = names.get(host);
            if (addresses == null) {
                throw new UnknownHostException(host);
            }
            return addresses;
        }

        @Override
        public String resolveCanonicalHostname(String host) {
            return host;
        }
    };
    private final ScreenedDnsResolver resolver = new ScreenedDnsResolver(dns,
            () -> ScreeningSettings.read(properties::get));

    private void name(String host, String... ips) throws UnknownHostException {
        InetAddress[] addresses = new InetAddress[ips.length];
        for (int i = 0; i < ips.length; i++) {
            addresses[i] = InetAddress.getByName(ips[i]);
        }
        names.put(host, addresses);
    }

    private void blocking() {
        properties.put("jahia.httpClient.blockInternalAddresses", "true");
    }

    @Test
    @DisplayName("screening off: an internal address is returned")
    void offLetsEverythingThrough() throws UnknownHostException {
        name("intranet.example", "10.0.0.5");

        assertThat(resolver.resolve("intranet.example")).extracting(InetAddress::getHostAddress).containsExactly("10.0.0.5");
    }

    @Test
    @DisplayName("screening on: a host that resolves to an internal address is refused")
    void refusesInternal() throws UnknownHostException {
        blocking();
        name("rebind.example", "169.254.169.254");

        assertThatThrownBy(() -> resolver.resolve("rebind.example"))
                .isInstanceOf(OutboundRequestRefusedException.class)
                .isInstanceOf(UnknownHostException.class)
                .hasMessageContaining("169.254.169.254");
    }

    @Test
    @DisplayName("screening on: one internal address among public ones is enough to refuse")
    void refusesMixed() throws UnknownHostException {
        blocking();
        name("mixed.example", "8.8.8.8", "127.0.0.1");

        assertThatThrownBy(() -> resolver.resolve("mixed.example")).isInstanceOf(OutboundRequestRefusedException.class);
    }

    @Test
    @DisplayName("screening on: the port overload, called by HttpClient 5.5 and later, is screened too")
    void refusesWithPort() throws UnknownHostException {
        blocking();
        name("local.example", "127.0.0.1");
        name("public.example", "8.8.8.8");

        assertThatThrownBy(() -> resolver.resolve("local.example", 443)).isInstanceOf(OutboundRequestRefusedException.class);
        List<InetSocketAddress> resolved = resolver.resolve("public.example", 443);
        assertThat(resolved).singleElement().satisfies(a -> {
            assertThat(a.getAddress().getHostAddress()).isEqualTo("8.8.8.8");
            assertThat(a.getPort()).isEqualTo(443);
        });
    }

    @Test
    @DisplayName("screening on: a public address is returned")
    void publicPasses() throws UnknownHostException {
        blocking();
        name("store.example", "8.8.8.8");

        assertThat(resolver.resolve("store.example")).hasSize(1);
    }

    @Test
    @DisplayName("screening on: an allowed host name, in any case, passes")
    void allowedByName() throws UnknownHostException {
        blocking();
        properties.put("jahia.httpClient.allowedInternalHosts", "Store.Intranet");
        name("STORE.intranet", "10.0.0.5");

        assertThat(resolver.resolve("STORE.intranet")).hasSize(1);
    }

    @Test
    @DisplayName("screening on: an allowed IP address passes, and only that one")
    void allowedByAddress() throws UnknownHostException {
        blocking();
        properties.put("jahia.httpClient.allowedInternalHosts", "10.0.0.5");
        name("store.intranet", "10.0.0.5");
        name("other.intranet", "10.0.0.6");

        assertThat(resolver.resolve("store.intranet")).hasSize(1);
        assertThatThrownBy(() -> resolver.resolve("other.intranet")).isInstanceOf(OutboundRequestRefusedException.class);
    }

    @Test
    @DisplayName("screening on: the JVM proxy is exempt, as in Jahia's screening, whatever address it has")
    void proxyExempt() throws UnknownHostException {
        blocking();
        name("Proxy.Intranet", "10.0.0.9");
        name("other.intranet", "10.0.0.9");
        ScreenedDnsResolver withProxy = new ScreenedDnsResolver(dns, () -> ScreeningSettings.read(properties::get),
                () -> java.util.Collections.singleton("proxy.intranet"));

        assertThat(withProxy.resolve("Proxy.Intranet")).hasSize(1);
        assertThatThrownBy(() -> withProxy.resolve("other.intranet")).isInstanceOf(OutboundRequestRefusedException.class);
    }

    @Test
    @DisplayName("the proxy hosts are read from the JVM proxy properties")
    void proxyHostsFromSystemProperties() {
        String savedHttp = System.getProperty("http.proxyHost");
        String savedHttps = System.getProperty("https.proxyHost");
        try {
            System.setProperty("http.proxyHost", " Proxy.Intranet ");
            System.setProperty("https.proxyHost", "10.0.0.9");
            assertThat(ScreenedDnsResolver.jvmProxyHosts()).containsExactlyInAnyOrder("proxy.intranet", "10.0.0.9");
            System.clearProperty("http.proxyHost");
            System.clearProperty("https.proxyHost");
            assertThat(ScreenedDnsResolver.jvmProxyHosts()).isEmpty();
        } finally {
            restore("http.proxyHost", savedHttp);
            restore("https.proxyHost", savedHttps);
        }
    }

    private static void restore(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }

    @Test
    @DisplayName("a name that does not resolve fails as a plain unknown host, not as a refusal")
    void unknownHost() {
        blocking();

        assertThatThrownBy(() -> resolver.resolve("nowhere.example"))
                .isInstanceOf(UnknownHostException.class)
                .isNotInstanceOf(OutboundRequestRefusedException.class);
    }

    @Test
    @DisplayName("the canonical host name comes from the delegate")
    void canonicalName() throws UnknownHostException {
        assertThat(resolver.resolveCanonicalHostname("a.example")).isEqualTo("a.example");
    }
}
