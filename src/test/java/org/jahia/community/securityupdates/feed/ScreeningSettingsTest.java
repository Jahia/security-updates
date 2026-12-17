package org.jahia.community.securityupdates.feed;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ScreeningSettingsTest {

    private final Map<String, String> properties = new HashMap<>();

    private ScreeningSettings read() {
        return ScreeningSettings.read(properties::get);
    }

    @Test
    @DisplayName("without the properties (Jahia before 8.2.3.6), the screening is off, as Jahia 8.2.3.x ships it")
    void offByDefault() {
        ScreeningSettings settings = read();

        assertThat(settings.isBlocking()).isFalse();
        assertThat(settings.getAllowedHosts()).isEmpty();
        assertThat(settings.isBlockingUnresolvableProxiedTargets()).isFalse();
    }

    @Test
    @DisplayName("the three jahia.properties keys of Jahia's own screening are read")
    void readsJahiaKeys() {
        properties.put("jahia.httpClient.blockInternalAddresses", " TRUE ");
        properties.put("jahia.httpClient.allowedInternalHosts", " Store.Intranet , fd00:ec2::254,,10.0.0.5 ");
        properties.put("jahia.httpClient.blockUnresolvableProxiedTargets", "true");

        ScreeningSettings settings = read();

        assertThat(settings.isBlocking()).isTrue();
        assertThat(settings.getAllowedHosts()).containsExactlyInAnyOrder("store.intranet", "fd00:ec2:0:0:0:0:0:254",
                "10.0.0.5");
        assertThat(settings.isBlockingUnresolvableProxiedTargets()).isTrue();
    }

    @Test
    @DisplayName("a value other than true leaves the screening off")
    void onlyTrueTurnsItOn() {
        properties.put("jahia.httpClient.blockInternalAddresses", "yes");

        assertThat(read().isBlocking()).isFalse();
    }
}
