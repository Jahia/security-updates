package org.jahia.community.securityupdates.feed;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.net.UnknownHostException;

import static org.assertj.core.api.Assertions.assertThat;

class InternalAddressesTest {

    private static InetAddress literal(String ip) throws UnknownHostException {
        // an IP literal: no DNS lookup
        return InetAddress.getByName(ip);
    }

    @ParameterizedTest(name = "{0} is internal")
    @ValueSource(strings = {
            "127.0.0.1", "127.255.255.254", "10.1.2.3", "172.16.0.1", "172.31.255.255", "192.168.1.1",
            "169.254.169.254", "100.64.0.1", "100.127.255.255", "0.1.2.3", "0.0.0.0", "240.0.0.1",
            "255.255.255.255", "224.0.0.1",
            "::1", "::", "fe80::1", "fc00::1", "fd00:ec2::254", "fec0::1", "ff02::1",
            // IPv4-mapped (Java turns it into the IPv4 address), IPv4-compatible, 6to4, Teredo, NAT64
            "::ffff:127.0.0.1", "::7f00:1", "2002:7f00:1::", "2002:a9fe:a9fe::1", "2001:0:0:0:0:0:80ff:fffe",
            "64:ff9b::a00:1", "64:ff9b::a9fe:a9fe"
    })
    void internal(String ip) throws UnknownHostException {
        assertThat(InternalAddresses.isInternal(literal(ip))).isTrue();
    }

    @ParameterizedTest(name = "{0} is public")
    @ValueSource(strings = {
            "8.8.8.8", "1.1.1.1", "100.63.255.255", "100.128.0.1", "172.32.0.1", "192.169.0.1", "223.255.255.255",
            "2606:4700::1111", "2002:808:808::", "2001:0:0:0:0:0:f7f7:f7f7", "64:ff9b::808:808", "::808:808"
    })
    void publicAddress(String ip) throws UnknownHostException {
        assertThat(InternalAddresses.isInternal(literal(ip))).isFalse();
    }

    private static InetAddress ipv6(int... bytes) throws UnknownHostException {
        byte[] address = new byte[16];
        for (int i = 0; i < 16; i++) {
            address[i] = (byte) bytes[i];
        }
        // an Inet6Address even for an IPv4-mapped address, as a native lookup may return it
        return java.net.Inet6Address.getByAddress(null, address, -1);
    }

    @Test
    @DisplayName("IPv6 forms that wrap an internal IPv4 address, held as Inet6Address, are internal")
    void wrappedForms() throws UnknownHostException {
        // ::ffff:169.254.169.254 (IPv4-mapped)
        assertThat(InternalAddresses.isInternal(ipv6(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xff, 0xff, 169, 254, 169, 254))).isTrue();
        // ::ffff:0:127.0.0.1 (SIIT, IPv4-translated)
        assertThat(InternalAddresses.isInternal(ipv6(0, 0, 0, 0, 0, 0, 0, 0, 0xff, 0xff, 0, 0, 127, 0, 0, 1))).isTrue();
        // 64:ff9b:1::/48, the local-use NAT64 prefix (RFC 8215): never public
        assertThat(InternalAddresses.isInternal(ipv6(0, 0x64, 0xff, 0x9b, 0, 1, 0, 0, 0, 0, 0, 0, 8, 8, 8, 8))).isTrue();
        // a mapped public address stays public
        assertThat(InternalAddresses.isInternal(ipv6(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xff, 0xff, 8, 8, 8, 8))).isFalse();
    }

    @ParameterizedTest(name = "{0} is an ambiguous numeric host")
    @ValueSource(strings = {"0177.0.0.1", "017700000001", "2130706433", "0x7f.0.0.1", "0x7f000001", "127.1", "10.0.1",
            "1.2.3.04", "00.1.2.3"})
    void ambiguousNumericHosts(String host) {
        assertThat(InternalAddresses.isAmbiguousNumericHost(host)).isTrue();
    }

    @ParameterizedTest(name = "{0} is not an ambiguous numeric host")
    @ValueSource(strings = {"8.8.8.8", "10.0.0.1", "0.0.0.0", "255.255.255.255", "store.example", "fd00::1",
            "1x.example", "0x.example", "123.example"})
    void unambiguousHosts(String host) {
        assertThat(InternalAddresses.isAmbiguousNumericHost(host)).isFalse();
    }

    @Test
    @DisplayName("an address that could not be resolved counts as internal")
    void nullIsInternal() {
        assertThat(InternalAddresses.isInternal(null)).isTrue();
    }

    @ParameterizedTest(name = "\"{0}\" -> \"{1}\"")
    @CsvSource(value = {
            "' Store.Example.COM '|store.example.com",
            "fd00:ec2::254|fd00:ec2:0:0:0:0:0:254",
            "[::1]|0:0:0:0:0:0:0:1",
            "FE80::A|fe80:0:0:0:0:0:0:a",
            "10.0.0.1|10.0.0.1",
            "' '|''",
            "1.2.3|1.2.3",
            "999.1.1.1|999.1.1.1",
            "not:an:address:x|not:an:address:x"
    }, delimiter = '|', emptyValue = "")
    void canonicalize(String value, String expected) {
        assertThat(InternalAddresses.canonicalize(value)).isEqualTo(expected);
    }

    @Test
    @DisplayName("null canonicalizes to an empty string")
    void canonicalizeNull() {
        assertThat(InternalAddresses.canonicalize(null)).isEmpty();
    }
}
