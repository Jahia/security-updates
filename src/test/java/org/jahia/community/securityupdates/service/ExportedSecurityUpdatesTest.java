package org.jahia.community.securityupdates.service;

import org.jahia.community.securityupdates.api.SecurityUpdate;
import org.jahia.community.securityupdates.api.SecurityUpdatesReport;
import org.jahia.community.securityupdates.model.AdvisoryRef;
import org.jahia.community.securityupdates.model.Compatibility;
import org.jahia.community.securityupdates.model.Finding;
import org.jahia.community.securityupdates.model.FindingSource;
import org.jahia.community.securityupdates.model.InstalledComponent;
import org.jahia.community.securityupdates.model.ReportStatus;
import org.jahia.community.securityupdates.model.ReportView;
import org.jahia.community.securityupdates.model.SecurityReport;
import org.jahia.community.securityupdates.model.Severity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("The report given to the other modules")
class ExportedSecurityUpdatesTest {

    private static final Instant CHECKED_AT = Instant.parse("2026-11-13T10:00:00Z");

    private final SecurityUpdateService service = mock(SecurityUpdateService.class);
    private final ExportedSecurityUpdates exported = new ExportedSecurityUpdates(service);

    @Test
    @DisplayName("lists the modules with the version that fixes every advisory, from both sources")
    void listsTheModules() {
        reportIs(ReportStatus.OK, false,
                finding("jcontent", FindingSource.ADVISORY, "3.5.0"), finding("calendar", FindingSource.OWNER_REPORTED, "3.4.1"));

        SecurityUpdatesReport report = exported.getReport();

        assertThat(report.isUsable()).isTrue();
        assertThat(report.getStatus()).isEqualTo("OK");
        assertThat(report.getUpdates()).extracting(SecurityUpdate::getModuleName).containsExactly("jcontent", "calendar");
        assertThat(report.getUpdates()).extracting(SecurityUpdate::isJahiaAdvisory).containsExactly(true, false);
        assertThat(report.getUpdates().get(0)).satisfies(update -> {
            assertThat(update.getGroupId()).isEqualTo("org.jahia.modules");
            assertThat(update.getInstalledVersion()).isEqualTo("3.4.0");
            assertThat(update.getFixedVersion()).isEqualTo("3.5.0");
            assertThat(update.getAdvisories()).containsExactly("JSA-2026-0020");
        });
    }

    @Test
    @DisplayName("leaves out Jahia itself, which is not a module")
    void leavesOutJahia() {
        reportIs(ReportStatus.OK, false, finding(InstalledComponent.JAHIA_CORE, FindingSource.ADVISORY, "8.2.4.0"));

        assertThat(exported.getReport().getUpdates()).isEmpty();
    }

    @Test
    @DisplayName("an incomplete check gives the updates it found")
    void partial() {
        reportIs(ReportStatus.PARTIAL, false, finding("jcontent", FindingSource.ADVISORY, "3.5.0"));

        assertThat(exported.getReport().isUsable()).isTrue();
        assertThat(exported.getReport().getUpdates()).hasSize(1);
    }

    @Test
    @DisplayName("a stale report is not usable, and says so")
    void stale() {
        reportIs(ReportStatus.PARTIAL, true, finding("jcontent", FindingSource.ADVISORY, "3.5.0"));

        assertThat(exported.getReport().isUsable()).isFalse();
        assertThat(exported.getReport().getStatus()).isEqualTo("STALE");
        assertThat(exported.getReport().getUpdates()).isEmpty();
    }

    @Test
    @DisplayName("checks that keep failing do not keep an old feed usable")
    void failingChecks() {
        ServiceFixture fixture = new ServiceFixture();
        SecurityUpdateService checked = fixture.service();
        ExportedSecurityUpdates exportedUpdates = new ExportedSecurityUpdates(checked);
        checked.activate(Map.of());
        fixture.storeServes(ServiceFixture.DEFAULT_STORE, ServiceFixture.FEED_WITH_FINDING);
        fixture.check(checked);
        assertThat(exportedUpdates.getReport().getUpdates()).hasSize(1);

        fixture.storeAnswers(ServiceFixture.DEFAULT_STORE, 500);
        fixture.clock.advance(Duration.ofHours(24));
        fixture.check(checked);
        assertThat(exportedUpdates.getReport().isUsable()).as("the feed read a day ago").isTrue();

        fixture.clock.advance(Duration.ofHours(25));
        assertThat(fixture.check(checked).getFindings()).as("the administration page still shows them").hasSize(1);
        assertThat(exportedUpdates.getReport().isUsable()).as("the feed read two days ago").isFalse();
        assertThat(exportedUpdates.getReport().getStatus()).isEqualTo("STALE");
        assertThat(exportedUpdates.getReport().getUpdates()).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = ReportStatus.class, names = {"NOT_CHECKED", "DISABLED", "UNAVAILABLE"})
    @DisplayName("a report with no usable feed is not usable, and gives no update")
    void unusable(ReportStatus status) {
        reportIs(status, false, finding("jcontent", FindingSource.ADVISORY, "3.5.0"));

        assertThat(exported.getReport().isUsable()).isFalse();
        assertThat(exported.getReport().getStatus()).isEqualTo(status.name());
        assertThat(exported.getReport().getUpdates()).isEmpty();
    }

    private void reportIs(ReportStatus status, boolean stale, Finding... findings) {
        SecurityReport report = new SecurityReport(status, CHECKED_AT, CHECKED_AT, "8.2.3.11", List.of(), List.of(findings));
        when(service.getReportView()).thenReturn(new ReportView(report, false, null, stale, !stale));
    }

    private static Finding finding(String component, FindingSource source, String fixedVersion) {
        return new Finding(component, "org.jahia.modules", "3.4.0", fixedVersion, Compatibility.COMPATIBLE, null, Severity.HIGH,
                source, List.of(new AdvisoryRef("JSA-2026-0020", "Other", null, List.of(), Severity.HIGH)));
    }
}
