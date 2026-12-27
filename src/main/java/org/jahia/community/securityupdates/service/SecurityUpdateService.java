package org.jahia.community.securityupdates.service;

import org.jahia.bin.Jahia;
import org.jahia.community.securityupdates.feed.ForgeSettingsReader;
import org.jahia.community.securityupdates.feed.HttpFetcher;
import org.jahia.community.securityupdates.model.BannerDecision;
import org.jahia.community.securityupdates.model.EmailOutcome;
import org.jahia.community.securityupdates.model.Finding;
import org.jahia.community.securityupdates.model.ReportStatus;
import org.jahia.community.securityupdates.model.ReportView;
import org.jahia.community.securityupdates.model.SecurityReport;
import org.jahia.community.securityupdates.model.StoreError;
import org.jahia.community.securityupdates.model.StoreErrorDetail;
import org.jahia.community.securityupdates.model.StoreErrorKind;
import org.jahia.settings.SettingsBean;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.metatype.annotations.Designate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Checks the stores' security feeds against the components running on this Jahia node, on a schedule and on
 * demand, and keeps the resulting report (in memory, per node).
 *
 * <ul>
 *     <li>One daemon thread runs the checks: the first one about a minute after activation (or after a change of
 *     the check settings), then every {@code refreshIntervalHours}. A change of the banner settings only does not
 *     restart the schedule. Disabling the check stops the thread.</li>
 *     <li>One check at a time: an on-demand check ({@link #refresh()}) is started in the background and the call
 *     returns at once; it is not started while a check runs, nor within {@code onDemandMinIntervalSeconds} of the
 *     later of the start and the end of the previous check. A scheduled check due while another runs is skipped;
 *     one check runs as soon as the running one ends, unless the running one started after the skipped one was due
 *     (or had not started yet).</li>
 *     <li>A check whose stores, interval or enabled state changed while it ran publishes nothing (its report
 *     describes settings no longer in effect); one check runs as soon as it ends. A check that starts after such a
 *     change uses the new settings and needs no second check.</li>
 *     <li>A check running when the check is disabled is cancelled: its requests are aborted and it publishes nothing,
 *     even if the check is enabled again before it ends (one check then runs when it ends).</li>
 *     <li>The report, the settings and the schedule state change under one lock; the network is never read under
 *     it. Deactivation aborts the requests in flight and the check stops before the next store.</li>
 *     <li>A report whose last check is older than twice the refresh interval is "stale": its status is at best
 *     {@link ReportStatus#PARTIAL} and it carries a {@link StoreErrorKind#STALE} error.</li>
 *     <li>Each new finding is logged once at WARN level (again if it disappears and comes back).</li>
 *     <li>After a check whose report is published, the security email is sent when it is due ({@link EmailNotifier}),
 *     outside the lock, on the check thread, before the check ends: the report is visible, and the check still in
 *     progress, while the email goes out.</li>
 * </ul>
 */
@Component(service = SecurityUpdateService.class, configurationPid = SecurityUpdateService.PID, immediate = true)
@Designate(ocd = SecurityUpdatesConfig.class)
public class SecurityUpdateService {

    /** Configuration PID, also the name of the shipped default {@code .cfg} file. */
    public static final String PID = "org.jahia.community.securityupdates";

    /** Delay between activation (or a change of the check settings) and the first check. */
    static final long INITIAL_DELAY_SECONDS = 60;
    /** A report is stale when its last check is older than this many refresh intervals. */
    static final int STALE_INTERVALS = 2;

    private static final Logger logger = LoggerFactory.getLogger(SecurityUpdateService.class);
    private static final long SECONDS_PER_HOUR = 3600;
    private static final long SHUTDOWN_WAIT_SECONDS = 5;

    private final Clock clock;
    private final Supplier<String> jahiaVersion;
    private final Supplier<ScheduledExecutorService> executorFactory;
    private final ReportAssembler assembler;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    /** Where a configuration value not used as is gets reported; the WARN log, or a test's list. */
    private Consumer<String> configWarnings = logger::warn;
    private final Object lock = new Object();

    // ------------------------------------------------ guarded by lock
    private Settings settings = Settings.defaults();
    private SecurityReport report;
    private ScheduledExecutorService executor;
    private ScheduledFuture<?> scheduled;
    /** When the current schedule started: the staleness reference before the first check. */
    private Instant scheduledSince;
    private Instant nextCheckAt;
    private boolean running;
    /** When the running check read its settings; null while it is only queued, or when no check runs. */
    private Instant checkStartedAt;
    /** The running check was cancelled by disabling the check: it publishes nothing, even if re-enabled meanwhile. */
    private boolean checkCancelled;
    /**
     * A check is to run as soon as the running one ends: a scheduled check was skipped, or the schedule changed. A
     * check clears it when it reads its settings, as it then covers what the flag asked for.
     */
    private boolean rerunNeeded;
    private Instant lastStart;
    private Instant lastEnd;

    // ------------------------------------------------ static mandatory references, set before activation
    private HttpFetcher httpFetcher;
    private ForgeSettingsReader forgeSettingsReader;
    private InstalledComponentsProvider installedComponentsProvider;
    private MailSender mailSender;
    private EmailState emailState;
    private BooleanSupplier processingServer = SecurityUpdateService::isJahiaProcessingServer;
    private Supplier<String> serverName = SecurityUpdateService::localHostName;
    /** Built once both email references are set; null before. Guarded by this (the setters and emailNotifier()). */
    private EmailNotifier emailNotifier;

    /** Declarative Services constructor: the system clock, the running Jahia version and the WARN log. */
    public SecurityUpdateService() {
        this(Clock.systemUTC(), () -> Jahia.VERSION, SecurityUpdateService::newExecutor, SecurityUpdateService::logFinding);
    }

    /** Test constructor. */
    SecurityUpdateService(Clock clock, Supplier<String> jahiaVersion, Supplier<ScheduledExecutorService> executorFactory,
                          Consumer<Finding> warnSink) {
        this.clock = clock;
        this.jahiaVersion = jahiaVersion;
        this.executorFactory = executorFactory;
        this.assembler = new ReportAssembler(warnSink, clock);
    }

    /** Test hook: where the configuration warnings go. */
    void setConfigWarnings(Consumer<String> configWarnings) {
        this.configWarnings = configWarnings;
    }

    @Reference
    void setHttpFetcher(HttpFetcher httpFetcher) {
        this.httpFetcher = httpFetcher;
    }

    @Reference
    void setForgeSettingsReader(ForgeSettingsReader forgeSettingsReader) {
        this.forgeSettingsReader = forgeSettingsReader;
    }

    @Reference
    void setInstalledComponentsProvider(InstalledComponentsProvider installedComponentsProvider) {
        this.installedComponentsProvider = installedComponentsProvider;
    }

    @Reference
    synchronized void setMailSender(MailSender mailSender) {
        this.mailSender = mailSender;
        this.emailNotifier = null;
    }

    @Reference
    synchronized void setEmailState(EmailState emailState) {
        this.emailState = emailState;
        this.emailNotifier = null;
    }

    /** Test hook: whether this node is the processing server, and its name in the email. */
    synchronized void setEmailEnvironment(BooleanSupplier processingServer, Supplier<String> serverName) {
        this.processingServer = processingServer;
        this.serverName = serverName;
        this.emailNotifier = null;
    }

    /**
     * Reads the raw component properties, not the typed {@link SecurityUpdatesConfig} (which describes them for the
     * configuration UI): Declarative Services would convert a value that cannot be read ({@code enabled=ture}) to
     * false or 0 silently, or fail the activation; {@link Settings#fromProperties} takes the default instead, with
     * one WARN.
     */
    @Activate
    void activate(Map<String, Object> properties) {
        closed.set(false);
        apply(Settings.fromProperties(properties, configWarnings));
    }

    @Modified
    void modified(Map<String, Object> properties) {
        apply(Settings.fromProperties(properties, configWarnings));
    }

    /**
     * Applies settings. The schedule is restarted only when the check settings change (enabled, interval, stores).
     */
    void apply(Settings newSettings) {
        ScheduledExecutorService toStop = null;
        synchronized (lock) {
            Settings previous = settings;
            boolean scheduledBefore = scheduled != null;
            settings = newSettings;
            if (report == null || report.getStatus() == ReportStatus.DISABLED) {
                report = notCheckedReport();
            }
            if (!newSettings.isEnabled()) {
                cancelSchedule();
                // its requests are aborted: what it would publish is made of those failures
                checkCancelled = running;
                report = disabledReport();
                toStop = executor;
                executor = null;
                logger.info("Security updates check disabled by configuration");
            } else if (!scheduledBefore || !previous.sameSchedule(newSettings)) {
                schedule(newSettings);
                rerunNeeded = running;
            }
        }
        if (toStop != null) {
            stop(toStop, false);
        }
    }

    @Deactivate
    void deactivate() {
        ScheduledExecutorService toStop;
        synchronized (lock) {
            closed.set(true);
            cancelSchedule();
            toStop = executor;
            executor = null;
        }
        if (toStop != null) {
            stop(toStop, true);
        }
    }

    /**
     * @return the current report, with the staleness rule applied; never null
     */
    public SecurityReport getReport() {
        return getReportView().getReport();
    }

    /**
     * @return the current report, whether a check is running and when the next one is due
     */
    public ReportView getReportView() {
        synchronized (lock) {
            SecurityReport current = report != null ? report : SecurityReport.notChecked(jahiaVersion.get());
            boolean stale = isStale(current);
            // a check still running after the check was disabled publishes nothing: it is not shown as in progress
            return new ReportView(stale ? staleReport(current) : current, running && settings.isEnabled(), nextCheckAt, stale,
                    isRecent(assembler.getLastFeedAt()));
        }
    }

    /**
     * @return the settings in effect (after the configuration fallbacks)
     */
    public Settings getSettings() {
        synchronized (lock) {
            return settings;
        }
    }

    /**
     * @return whether the banner is shown, decided from the current report and the current settings (a configuration
     * change applies at once, without waiting for a check)
     */
    public BannerDecision getBanner() {
        SecurityReport current;
        BannerSettings banner;
        synchronized (lock) {
            // one snapshot: the report and the banner settings of the same moment
            current = getReportView().getReport();
            banner = settings.getBanner();
        }
        return BannerPolicy.decide(current, banner);
    }

    /**
     * Starts a check in the background, unless the check is disabled, a check is running, or the previous check
     * started or ended less than {@code onDemandMinIntervalSeconds} ago. Never blocks on the network.
     *
     * @return the current report; {@code inProgress} is true when a check runs
     */
    public ReportView refresh() {
        synchronized (lock) {
            if (executor != null && begin(true)) {
                startInBackground();
            }
        }
        return getReportView();
    }

    /**
     * @return whether the security email can be sent, to whom, from which node, and when the last one went out
     */
    public EmailStatus getEmailStatus() {
        EmailNotifier notifier = emailNotifier();
        return notifier == null ? new EmailStatus(false, null, false, false, null) : notifier.status();
    }

    /**
     * Sends a test email with the current report and settings, whatever the email settings (at most one a minute).
     *
     * @return what happened; FAILED when the mail sender is not available
     */
    public EmailOutcome sendTestEmail() {
        EmailNotifier notifier = emailNotifier();
        if (notifier == null) {
            return EmailOutcome.FAILED;
        }
        SecurityReport current;
        EmailSettings email;
        synchronized (lock) {
            current = getReportView().getReport();
            email = settings.getEmail();
        }
        return notifier.sendTest(current, email);
    }

    static ScheduledExecutorService newExecutor() {
        return Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "security-updates-check");
            thread.setDaemon(true);
            return thread;
        });
    }

    // ------------------------------------------------------------------------------------------ internals

    /** Lock held. */
    private void schedule(Settings newSettings) {
        cancelSchedule();
        if (executor == null) {
            executor = executorFactory.get();
        }
        long interval = newSettings.getRefreshIntervalHours() * SECONDS_PER_HOUR;
        scheduled = executor.scheduleWithFixedDelay(this::scheduledCheck, INITIAL_DELAY_SECONDS, interval, TimeUnit.SECONDS);
        Instant now = clock.instant();
        scheduledSince = now;
        nextCheckAt = now.plusSeconds(INITIAL_DELAY_SECONDS);
        logger.info("Security updates check scheduled every {} hour(s)", newSettings.getRefreshIntervalHours());
    }

    /** Lock held. */
    private void cancelSchedule() {
        if (scheduled != null) {
            scheduled.cancel(false);
            scheduled = null;
        }
        nextCheckAt = null;
        scheduledSince = null;
    }

    /**
     * Lock held, {@link #begin} returned true. Queues the check started by {@code begin} on the executor (a call
     * that does not block); the check is no longer running when the executor refuses it.
     */
    private void startInBackground() {
        try {
            executor.execute(() -> runSafely(false));
        } catch (RejectedExecutionException e) {
            logger.warn("The security updates check could not be started: {}", e.getMessage());
            running = false;
        }
    }

    /**
     * Aborts the requests in flight, then stops the thread; waits for it only on deactivation. A check queued but
     * not started never runs: it is then no longer running, so that a later check can start.
     */
    private void stop(ScheduledExecutorService toStop, boolean wait) {
        HttpFetcher fetcher = httpFetcher;
        if (fetcher != null) {
            fetcher.cancelAll();
        }
        if (droppedACheck(toStop.shutdownNow())) {
            synchronized (lock) {
                running = false;
            }
        }
        if (!wait) {
            return;
        }
        try {
            if (!toStop.awaitTermination(SHUTDOWN_WAIT_SECONDS, TimeUnit.SECONDS)) {
                logger.warn("The security updates check did not stop within {} seconds", SHUTDOWN_WAIT_SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** @return true when a task never run is not the cancelled periodic schedule, so a check queued on demand */
    private static boolean droppedACheck(List<Runnable> dropped) {
        for (Runnable task : dropped) {
            if (!(task instanceof Future) || !((Future<?>) task).isCancelled()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Lock held. Marks a check as started when one may start.
     *
     * @param onDemand true to apply the on-demand rate limit
     */
    private boolean begin(boolean onDemand) {
        if (closed.get() || !settings.isEnabled() || running) {
            return false;
        }
        Instant now = clock.instant();
        Instant previous = later(lastStart, lastEnd);
        if (onDemand && previous != null && previous.plus(settings.getOnDemandMinInterval()).isAfter(now)) {
            return false;
        }
        running = true;
        checkCancelled = false;
        lastStart = now;
        return true;
    }

    private static Instant later(Instant a, Instant b) {
        if (a == null || b == null) {
            return a == null ? b : a;
        }
        return a.isAfter(b) ? a : b;
    }

    private void scheduledCheck() {
        boolean started;
        synchronized (lock) {
            started = begin(false);
            if (!started && running && scheduled != null) {
                // skipped, and the next scheduled check is an interval away; one check runs when the running one
                // ends, unless the running one started after this check was due (or is still queued): it covers it
                rerunNeeded = rerunNeeded || startedBefore(nextCheckAt);
                nextCheckAt = clock.instant().plusSeconds(settings.getRefreshIntervalHours() * SECONDS_PER_HOUR);
            }
        }
        if (started) {
            runSafely(true);
        }
    }

    /** Lock held. Whether the running check read its settings before {@code due} (any time when unknown). */
    private boolean startedBefore(Instant due) {
        return checkStartedAt != null && (due == null || checkStartedAt.isBefore(due));
    }

    /** The task of the executor: nothing may escape it, or a scheduled task would never run again. */
    @SuppressWarnings("java:S1181") // catching Throwable keeps the schedule alive; the failure is logged and reported
    private void runSafely(boolean scheduledRun) {
        try {
            runCheck(scheduledRun);
        } catch (Throwable t) {
            logger.error("The security updates check failed", t);
        }
    }

    /** Runs one check started by {@link #begin}, then publishes its report and clears the running flag. */
    private void runCheck(boolean scheduledRun) {
        Settings current;
        SecurityReport previous;
        Instant start;
        synchronized (lock) {
            current = settings;
            previous = report != null ? report : SecurityReport.notChecked(jahiaVersion.get());
            start = clock.instant();
            checkStartedAt = start;
            // this check reads the settings in effect now: a rerun asked for before covers nothing more
            rerunNeeded = false;
        }
        SecurityReport next = null;
        boolean stopped = false;
        try {
            next = assembler.assemble(current, sources(), start, previous, this::mustStop);
            stopped = next == null;
        } catch (RuntimeException e) {
            logger.error("The security updates check failed unexpectedly", e);
        } finally {
            publish(next != null || stopped ? next : failedReport(previous, start), current, scheduledRun);
        }
    }

    /** True once the module stops or the check is disabled: a running check then stops before the next store. */
    private boolean mustStop() {
        synchronized (lock) {
            return closed.get() || !settings.isEnabled();
        }
    }

    private ReportAssembler.Sources sources() {
        return new ReportAssembler.Sources(httpFetcher, forgeSettingsReader, installedComponentsProvider, jahiaVersion.get());
    }

    /**
     * Ends a check: keeps its report unless the check was stopped or cancelled by disabling the check, or the check
     * settings changed while it ran (it describes settings no longer in effect), sends the security email when it is
     * due for a kept report, then ends the check ({@link #end}), even when the email fails.
     *
     * @param settingsUsed the settings the check ran with
     */
    private void publish(SecurityReport next, Settings settingsUsed, boolean scheduledRun) {
        SecurityReport published = null;
        EmailSettings email;
        boolean current;
        synchronized (lock) {
            current = settings.sameSchedule(settingsUsed) && !checkCancelled;
            if (next != null && current && !closed.get()) {
                report = next;
                published = next;
            }
            email = settings.getEmail();
        }
        try {
            // still running while the email goes out: no other check starts, and "Check now" ends after the email
            EmailNotifier notifier = emailNotifier();
            if (published != null && notifier != null) {
                notifier.afterCheck(published, email);
            }
        } finally {
            end(current, scheduledRun);
        }
    }

    /** Marks the check as ended, then starts the check asked for while it ran, if any. */
    private void end(boolean current, boolean scheduledRun) {
        synchronized (lock) {
            running = false;
            checkStartedAt = null;
            lastEnd = clock.instant();
            checkCancelled = false;
            if (scheduledRun && current && scheduled != null) {
                nextCheckAt = clock.instant().plusSeconds(settings.getRefreshIntervalHours() * SECONDS_PER_HOUR);
            }
            boolean rerun = rerunNeeded;
            rerunNeeded = false;
            if (rerun && executor != null && begin(false)) {
                startInBackground();
            }
        }
    }

    /** @return the email notifier, or null while a mail reference is missing; built once (UI and check thread) */
    private synchronized EmailNotifier emailNotifier() {
        EmailNotifier notifier = emailNotifier;
        if (notifier == null && mailSender != null && emailState != null) {
            notifier = new EmailNotifier(clock, mailSender, emailState, processingServer, serverName);
            emailNotifier = notifier;
        }
        return notifier;
    }

    private static boolean isJahiaProcessingServer() {
        SettingsBean settingsBean = SettingsBean.getInstance();
        return settingsBean != null && settingsBean.isProcessingServer();
    }

    private static String localHostName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException e) {
            return null;
        }
    }

    /** Lock held. */
    private boolean isStale(SecurityReport current) {
        if (!settings.isEnabled()) {
            return false;
        }
        Instant reference = current.getCheckedAt() != null ? current.getCheckedAt() : scheduledSince;
        if (reference == null) {
            return false;
        }
        return !isRecent(reference);
    }

    /** Lock held. */
    private boolean isRecent(Instant instant) {
        Duration limit = Duration.ofHours((long) STALE_INTERVALS * settings.getRefreshIntervalHours());
        return instant != null && !instant.plus(limit).isBefore(clock.instant());
    }

    private static SecurityReport staleReport(SecurityReport current) {
        List<StoreError> errors = new ArrayList<>(current.getErrors());
        errors.add(new StoreError(null, StoreErrorKind.STALE, "The last check is older than twice the refresh interval: "
                + "the scheduled check may have stopped; see the Jahia log"));
        ReportStatus status = current.getStatus() == ReportStatus.OK ? ReportStatus.PARTIAL : current.getStatus();
        return new SecurityReport(status, current.getCheckedAt(), current.getLastSuccess(), current.getJahiaVersion(), errors,
                current.getFindings());
    }

    /** Lock held. A report before any check of the current settings, keeping the time of the last success. */
    private SecurityReport notCheckedReport() {
        SecurityReport previous = report;
        return new SecurityReport(ReportStatus.NOT_CHECKED, null, previous == null ? null : previous.getLastSuccess(),
                jahiaVersion.get(), Collections.emptyList(), Collections.emptyList());
    }

    /** Lock held. */
    private SecurityReport disabledReport() {
        SecurityReport previous = report;
        return new SecurityReport(ReportStatus.DISABLED, null, previous == null ? null : previous.getLastSuccess(),
                jahiaVersion.get(), Collections.emptyList(), Collections.emptyList());
    }

    /** The report of a check that failed unexpectedly: never OK, the previous findings and last success kept. */
    static SecurityReport failedReport(SecurityReport previous, Instant now) {
        List<StoreError> errors = Collections.singletonList(new StoreError(null, StoreErrorKind.UNAVAILABLE,
                StoreErrorDetail.CHECK_FAILED, "The check failed unexpectedly; see the Jahia log. The previous findings are shown"));
        ReportStatus status = previous.getFindings().isEmpty() && previous.getStatus() != ReportStatus.OK
                ? ReportStatus.UNAVAILABLE : ReportStatus.PARTIAL;
        return new SecurityReport(status, now, previous.getLastSuccess(), previous.getJahiaVersion(), errors,
                previous.getFindings());
    }

    /** The default WARN line of a new finding: the number of references only, not their (remote) text. */
    static void logFinding(Finding finding) {
        if (logger.isWarnEnabled()) {
            logger.warn("Security update available for {} {}: install {} ({} severity, {}, compatibility {}, {} reference(s))",
                    finding.getComponent(), finding.getInstalledVersion(), finding.getRecommendedVersion(),
                    finding.getSeverity(), finding.getSource(), finding.getCompatibility(), finding.getAdvisories().size());
        }
    }
}
