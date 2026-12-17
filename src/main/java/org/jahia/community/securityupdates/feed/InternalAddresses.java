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
    /** No IPv4 address wrapped. */
    private static final byte[] NONE = new byte[0];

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
            if (isLocalUseNat64(bytes)) {
                return true;
            }
            byte[] embedded = embeddedIPv4(bytes);
            if (embedded.length == 4) {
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
     * the client address inverted) and the NAT64 well-known prefix {@code 64:ff9b::/96}; also IPv4-mapped
     * ({@code ::ffff:a.b.c.d}, which Java usually turns into an Inet4Address, a native lookup may not) and
     * IPv4-translated ({@code ::ffff:0:a.b.c.d}). An empty array when it wraps none.
     */
    private static byte[] embeddedIPv4(byte[] bytes) {
        if (isMapped(bytes) || isTranslated(bytes) || isCompatible(bytes) || isWellKnownNat64(bytes)) {
            return Arrays.copyOfRange(bytes, 12, 16);
        }
        if (bytes[0] == 0x20 && bytes[1] == 0x02) {
            // 6to4
            return Arrays.copyOfRange(bytes, 2, 6);
        }
        if (bytes[0] == 0x20 && bytes[1] == 0x01 && bytes[2] == 0 && bytes[3] == 0) {
            // Teredo: the client address, inverted
            byte[] client = Arrays.copyOfRange(bytes, 12, 16);
            for (int i = 0; i < client.length; i++) {
                client[i] = (byte) ~client[i];
            }
            return client;
        }
        return NONE;
    }

    private static boolean isMapped(byte[] bytes) {
        return isZero(bytes, 0, 10) && isFf(bytes, 10) && isFf(bytes, 11);
    }

    private static boolean isTranslated(byte[] bytes) {
        return isZero(bytes, 0, 8) && isFf(bytes, 8) && isFf(bytes, 9) && isZero(bytes, 10, 12);
    }

    /** {@code ::a.b.c.d}, except {@code ::} and {@code ::1}. */
    private static boolean isCompatible(byte[] bytes) {
        return isZero(bytes, 0, 12) && !(isZero(bytes, 12, 15) && (bytes[15] == 0 || bytes[15] == 1));
    }

    private static boolean isNat64Prefix(byte[] bytes) {
        return bytes[0] == 0 && (bytes[1] & 0xff) == 0x64 && isFf(bytes, 2) && (bytes[3] & 0xff) == 0x9b;
    }

    /** 64:ff9b::/96. */
    private static boolean isWellKnownNat64(byte[] bytes) {
        return isNat64Prefix(bytes) && isZero(bytes, 4, 12);
    }

    /** 64:ff9b:1::/48, local-use NAT64 (RFC 8215): never public. */
    private static boolean isLocalUseNat64(byte[] bytes) {
        return isNat64Prefix(bytes) && bytes[4] == 0 && bytes[5] == 1;
    }

    private static boolean isFf(byte[] bytes, int index) {
        return (bytes[index] & 0xff) == 0xff;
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
        if (host == null || IPV4_LITERAL.matcher(host).matches()) {
            return false;
        }
        String name = host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
        if (name.isEmpty()) {
            return false;
        }
        for (String part : name.split("\\.", -1)) {
            if (!isNumericPart(part)) {
                return false;
            }
        }
        return true;
    }

    /** Decimal digits, or {@code 0x} and hexadecimal digits. */
    private static boolean isNumericPart(String part) {
        if (part.length() >= 2 && part.charAt(0) == '0' && (part.charAt(1) == 'x' || part.charAt(1) == 'X')) {
            return part.substring(2).chars().allMatch(c -> Character.digit(c, 16) >= 0);
        }
        return !part.isEmpty() && part.chars().allMatch(c -> c >= '0' && c <= '9');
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
