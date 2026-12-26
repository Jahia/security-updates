package org.jahia.community.securityupdates.model;

import java.time.Instant;
import java.util.Objects;

/**
 * The report as shown at one moment: the last report (with the staleness rule applied), whether a check is running
 * and when the next scheduled check is due.
 */
public final class ReportView {

    private final SecurityReport report;
    private final boolean inProgress;
    private final Instant nextCheckAt;
    private final boolean stale;
    private final boolean feedRecent;

    /**
     * @param report      the report, with the staleness rule already applied
     * @param inProgress  true while a check runs
     * @param nextCheckAt when the next scheduled check is due; null when none is scheduled
     * @param stale       true when the last check is older than twice the refresh interval
     * @param feedRecent  true when a feed was read in that time: a check that fails to read any keeps the last feeds
     */
    public ReportView(SecurityReport report, boolean inProgress, Instant nextCheckAt, boolean stale, boolean feedRecent) {
        this.report = Objects.requireNonNull(report, "report");
        this.inProgress = inProgress;
        this.nextCheckAt = nextCheckAt;
        this.stale = stale;
        this.feedRecent = feedRecent;
    }

    public SecurityReport getReport() {
        return report;
    }

    public boolean isInProgress() {
        return inProgress;
    }

    public Instant getNextCheckAt() {
        return nextCheckAt;
    }

    public boolean isStale() {
        return stale;
    }

    public boolean isFeedRecent() {
        return feedRecent;
    }
}
