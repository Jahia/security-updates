package org.jahia.community.securityupdates.feed;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The addresses an outbound request must not reach while the screening is on: the rules of Jahia's own
 * {@code SsrfProtectionDnsResolver} (Jahia 8.2.3.6 and later), for the Jahia versions that do not have it. Loopback,
 * link-local (cloud metadata 169.254.169.254 included), RFC 1918, IPv6 unique-local and site-local, shared address
 * space (100.64.0.0/10), 0.0.0.0/8, 240.0.0.0/4, wildcard and multicast addresses are internal. An IPv6 address that
 * wraps an IPv4 one (IPv4-mapped, IPv4-translated, IPv4-compatible, 6to4, Teredo, NAT64 64:ff9b::/96) is judged by
 * that IPv4 address; the local-use NAT64 prefix 64:ff9b:1::/48 is internal. The mapped, translated and local-use
 * forms go beyond Jahia's rules.
 */
final class InternalAddresses {

    private static final Pattern IPV4_LITERAL =
            Pattern.compile("(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}");
    /** Hexadecimal groups, colons and an optional embedded dotted IPv4: parsed without any DNS lookup. */
    private static final Pattern IPV6_LITERAL = Pattern.compile("[0-9A-Fa-f:.]*:[0-9A-Fa-f:.]*");
    /** Dot-separated decimal or 0x-hexadecimal parts only: a host that some resolvers read as an IPv4 address. */
    private static final Pattern NUMERIC_HOST =
            Pattern.compile("(0x[0-9a-f]*|[0-9]+)(\\.(0x[0-9a-f]*|[0-9]+))*\\.?", Pattern.CASE_INSENSITIVE);

    private InternalAddresses() {
    }

    /**
     * @param address an address, or null when a host could not be turned into one
     * @return whether the address is not publicly routable; null counts as internal
     */
    static boolean isInternal(InetAddress address) {
        if (address == null) {
            return true;
        }
        if (address instanceof Inet6Address) {
            byte[] bytes = address.getAddress();
            if ((bytes[0] & 0xfe) == 0xfc) {
                // fc00::/7 unique-local, not covered by isSiteLocalAddress()
                return true;
            }
            if (bytes[0] == 0 && (bytes[1] & 0xff) == 0x64 && (bytes[2] & 0xff) == 0xff && (bytes[3] & 0xff) == 0x9b
                    && bytes[4] == 0 && bytes[5] == 1) {
                // 64:ff9b:1::/48, local-use NAT64 (RFC 8215): never public
                return true;
            }
            byte[] embedded = embeddedIPv4(bytes);
            if (embedded != null) {
                return isInternalIPv4(embedded);
            }
        }
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return true;
        }
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            int first = bytes[0] & 0xff;
            int second = bytes[1] & 0xff;
            // 0.0.0.0/8, 240.0.0.0/4 (255.255.255.255 included), 100.64.0.0/10
            return first == 0 || first >= 240 || (first == 100 && second >= 64 && second <= 127);
        }
        return false;
    }

    /**
     * The IPv4 address an IPv6 address wraps, as Guava's {@code InetAddresses} and Jahia read it: IPv4-compatible
     * ({@code ::a.b.c.d}, except {@code ::} and {@code ::1}), 6to4 ({@code 2002::/16}), Teredo ({@code 2001::/32},
     * the client address inverted) and the NAT64 well-known prefix {@code 64:ff9b::/96}.
     */
    private static byte[] embeddedIPv4(byte[] bytes) {
        if (isZero(bytes, 0, 10) && (bytes[10] & 0xff) == 0xff && (bytes[11] & 0xff) == 0xff) {
            // ::ffff:a.b.c.d, IPv4-mapped (Java usually turns it into an Inet4Address, a native lookup may not)
            return Arrays.copyOfRange(bytes, 12, 16);
        }
        if (isZero(bytes, 0, 8) && (bytes[8] & 0xff) == 0xff && (bytes[9] & 0xff) == 0xff && bytes[10] == 0
                && bytes[11] == 0) {
            // ::ffff:0:a.b.c.d, IPv4-translated (SIIT)
            return Arrays.copyOfRange(bytes, 12, 16);
        }
        if (isZero(bytes, 0, 12) && !(isZero(bytes, 12, 15) && (bytes[15] == 0 || bytes[15] == 1))) {
            return Arrays.copyOfRange(bytes, 12, 16);
        }
        if (bytes[0] == 0x20 && bytes[1] == 0x02) {
            return Arrays.copyOfRange(bytes, 2, 6);
        }
        if (bytes[0] == 0x20 && bytes[1] == 0x01 && bytes[2] == 0 && bytes[3] == 0) {
            byte[] client = Arrays.copyOfRange(bytes, 12, 16);
            for (int i = 0; i < client.length; i++) {
                client[i] = (byte) ~client[i];
            }
            return client;
        }
        if (bytes[0] == 0 && (bytes[1] & 0xff) == 0x64 && (bytes[2] & 0xff) == 0xff && (bytes[3] & 0xff) == 0x9b
                && isZero(bytes, 4, 12)) {
            return Arrays.copyOfRange(bytes, 12, 16);
        }
        return null;
    }

    private static boolean isZero(byte[] bytes, int from, int to) {
        for (int i = from; i < to; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean isInternalIPv4(byte[] fourBytes) {
        try {
            return isInternal(InetAddress.getByAddress(fourBytes));
        } catch (UnknownHostException e) {
            // only for an array of the wrong length, which cannot happen: stay on the safe side
            return true;
        }
    }

    /**
     * Whether a host is made of numbers only, in a form other than a plain dotted quad ({@code 0177.0.0.1},
     * {@code 017700000001}, {@code 0x7f.1}, {@code 127.1}): Java and a proxy may read it as different addresses, so a
     * check made here would not hold for the proxy.
     */
    static boolean isAmbiguousNumericHost(String host) {
        return host != null && NUMERIC_HOST.matcher(host).matches() && !IPV4_LITERAL.matcher(host).matches();
    }

    /**
     * A host name or an IP literal in the form used to compare it with the allow-list: an IP literal (brackets
     * removed) in the form of {@link InetAddress#getHostAddress()}, so {@code fd00:ec2::254} matches the resolved
     * {@code fd00:ec2:0:0:0:0:0:254}; a host name in lower case. Never looks a name up.
     */
    static String canonicalize(String value) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            trimmed = trimmed.substring(1, trimmed.length() - 1);
        }
        if (IPV4_LITERAL.matcher(trimmed).matches() || IPV6_LITERAL.matcher(trimmed).matches()) {
            try {
                return InetAddress.getByName(trimmed).getHostAddress().toLowerCase(Locale.ROOT);
            } catch (UnknownHostException e) {
                // not a valid literal after all: compared as a name
            }
        }
        return trimmed.toLowerCase(Locale.ROOT);
    }
}
