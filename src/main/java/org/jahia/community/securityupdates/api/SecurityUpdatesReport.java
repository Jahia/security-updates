package org.jahia.community.securityupdates.api;

import java.util.List;
import java.util.Objects;

/**
 * The security updates of the installed modules, as the last check found them. Immutable.
 */
public final class SecurityUpdatesReport {

    private final String status;
    private final boolean usable;
    private final List<SecurityUpdate> updates;

    public SecurityUpdatesReport(String status, boolean usable, List<SecurityUpdate> updates) {
        this.status = Objects.requireNonNull(status, "status");
        this.usable = usable;
        this.updates = List.copyOf(updates);
    }

    /**
     * @return the state of the report, for a message or a log: {@code OK}, {@code PARTIAL}, {@code STALE},
     * {@code NOT_CHECKED}, {@code DISABLED} or {@code UNAVAILABLE}. Use {@link #isUsable()} for a decision.
     */
    public String getStatus() {
        return status;
    }

    /**
     * @return false when no recent security feed was read: an empty list then says nothing about the installed modules.
     * True does not mean that every store answered ({@code PARTIAL}): the updates of a store that stopped answering
     * come from the last feed read from it, however old.
     */
    public boolean isUsable() {
        return usable;
    }

    /**
     * @return the updates, empty when the report is not usable. A module has at most one update for the Jahia
     * advisories and one for the versions that its owner flagged.
     */
    public List<SecurityUpdate> getUpdates() {
        return updates;
    }
}
