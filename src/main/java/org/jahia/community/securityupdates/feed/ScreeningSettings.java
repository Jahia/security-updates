package org.jahia.community.securityupdates.feed;

import org.jahia.settings.SettingsBean;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * The settings of the outbound request screening, read from the {@code jahia.properties} keys of Jahia's own
 * screening (Jahia 8.2.3.6 and later), so that the module screens the same way on a Jahia that does not have it.
 * A key that is not set is false or empty: the screening is off, as Jahia 8.2.3.x ships it.
 */
final class ScreeningSettings {

    static final String BLOCK_INTERNAL_ADDRESSES = "jahia.httpClient.blockInternalAddresses";
    static final String ALLOWED_INTERNAL_HOSTS = "jahia.httpClient.allowedInternalHosts";
    static final String BLOCK_UNRESOLVABLE_PROXIED_TARGETS = "jahia.httpClient.blockUnresolvableProxiedTargets";

    private static final ScreeningSettings OFF = new ScreeningSettings(false, Collections.emptySet(), false);

    private final boolean blocking;
    private final Set<String> allowedHosts;
    private final boolean blockingUnresolvableProxiedTargets;

    private ScreeningSettings(boolean blocking, Set<String> allowedHosts, boolean blockingUnresolvableProxiedTargets) {
        this.blocking = blocking;
        this.allowedHosts = allowedHosts;
        this.blockingUnresolvableProxiedTargets = blockingUnresolvableProxiedTargets;
    }

    /** The settings of this Jahia; off while the Jahia settings are not available. */
    static ScreeningSettings fromJahia() {
        SettingsBean settings = SettingsBean.getInstance();
        return settings == null ? OFF : read(key -> settings.getString(key, null));
    }

    /** @param properties the value of a key, or null when it is not set */
    static ScreeningSettings read(UnaryOperator<String> properties) {
        Set<String> allowed = new HashSet<>();
        String raw = properties.apply(ALLOWED_INTERNAL_HOSTS);
        if (raw != null) {
            for (String entry : raw.split(",")) {
                String host = InternalAddresses.canonicalize(entry);
                if (!host.isEmpty()) {
                    allowed.add(host);
                }
            }
        }
        return new ScreeningSettings(isTrue(properties.apply(BLOCK_INTERNAL_ADDRESSES)),
                Collections.unmodifiableSet(allowed), isTrue(properties.apply(BLOCK_UNRESOLVABLE_PROXIED_TARGETS)));
    }

    private static boolean isTrue(String value) {
        return value != null && Boolean.parseBoolean(value.trim());
    }

    boolean isBlocking() {
        return blocking;
    }

    /** Host names and IP addresses, canonical, that stay reachable although they are internal. */
    Set<String> getAllowedHosts() {
        return allowedHosts;
    }

    /** Behind a proxy, refuse a target this server cannot resolve (otherwise the proxy decides). */
    boolean isBlockingUnresolvableProxiedTargets() {
        return blockingUnresolvableProxiedTargets;
    }
}
