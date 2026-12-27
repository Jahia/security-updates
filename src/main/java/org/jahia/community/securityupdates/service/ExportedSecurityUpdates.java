package org.jahia.community.securityupdates.service;

import org.jahia.community.securityupdates.api.SecurityUpdate;
import org.jahia.community.securityupdates.api.SecurityUpdates;
import org.jahia.community.securityupdates.api.SecurityUpdatesReport;
import org.jahia.community.securityupdates.model.AdvisoryRef;
import org.jahia.community.securityupdates.model.Finding;
import org.jahia.community.securityupdates.model.FindingSource;
import org.jahia.community.securityupdates.model.InstalledComponent;
import org.jahia.community.securityupdates.model.ReportStatus;
import org.jahia.community.securityupdates.model.ReportView;
import org.jahia.community.securityupdates.model.SecurityReport;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Gives the current report to the other modules, through the exported {@code api} package.
 */
@Component(service = SecurityUpdates.class)
public class ExportedSecurityUpdates implements SecurityUpdates {

    private static final String STALE = "STALE";

    private final SecurityUpdateService service;

    @Activate
    public ExportedSecurityUpdates(@Reference SecurityUpdateService service) {
        this.service = service;
    }

    @Override
    public SecurityUpdatesReport getReport() {
        ReportView view = service.getReportView();
        SecurityReport report = view.getReport();
        ReportStatus status = report.getStatus();
        boolean hasFeed = status == ReportStatus.OK || status == ReportStatus.PARTIAL;
        if (!hasFeed) {
            return new SecurityUpdatesReport(status.name(), false, List.of());
        }
        // Checks that keep failing show the last feeds they read, however old: another module must not act on those
        if (view.isStale() || !view.isFeedRecent()) {
            return new SecurityUpdatesReport(STALE, false, List.of());
        }
        return new SecurityUpdatesReport(status.name(), true, report.getFindings().stream()
                .filter(finding -> !InstalledComponent.JAHIA_CORE.equals(finding.getComponent()))
                .map(ExportedSecurityUpdates::toUpdate)
                .collect(Collectors.toList()));
    }

    private static SecurityUpdate toUpdate(Finding finding) {
        return new SecurityUpdate(finding.getComponent(), finding.getGroupId(), finding.getInstalledVersion(),
                finding.getRecommendedVersion(), finding.getSource() == FindingSource.ADVISORY,
                finding.getAdvisories().stream().map(AdvisoryRef::getId).collect(Collectors.toList()));
    }
}
