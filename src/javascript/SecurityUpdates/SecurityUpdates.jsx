import {useCallback, useEffect, useState} from 'react';
import PropTypes from 'prop-types';
import {useMutation, useQuery} from '@apollo/client';
import {useTranslation} from 'react-i18next';
import {Button, Chip, Header, LayoutContent, Loader, Typography} from '@jahia/moonstone';
import styles from './SecurityUpdates.module.scss';
import {GET_SECURITY_REPORT, REFRESH_SECURITY_REPORT} from './SecurityUpdates.gql';
import {SettingsForm} from '../Settings/SettingsForm';
import {NS, PAGE_EVENT, QUERY_FETCH_POLICY} from '../common/constants';
import {values} from '../common/i18n';
import {StatusMessage} from './StatusMessage';
import {StoreErrors} from './StoreErrors';
import {Findings} from './Findings';
import {ReportDates, ReportStatus} from './ReportOverview';
import {adminUrl, sortFindings} from './securityUpdatesUtils';
import {chipColor, viewStatus} from './reportView';
import {useCheck} from './useCheck';
import {PageTabs, TabPanel, usePageTab} from './PageTabs';

// Built from Moonstone (LayoutContent, Header, Tab, Table, Chip, RadioGroup, Typography, Button) like the other Jahia
// administration pages. Two tabs: the results of the last check, and the settings. Feed text is untrusted: it is only rendered as React text, and links only for https URLs.

const useDocumentTitle = title => {
    useEffect(() => {
        const previousTitle = document.title;
        document.title = title;
        return () => {
            document.title = previousTitle;
        };
    }, [title]);
};

// Tells the banner that the page is open (the banner is hidden here: the page says more).
const usePageEvents = () => {
    useEffect(() => {
        window.dispatchEvent(new CustomEvent(PAGE_EVENT, {detail: {isOpen: true}}));
        return () => window.dispatchEvent(new CustomEvent(PAGE_EVENT, {detail: {isOpen: false}}));
    }, []);
};

// Live regions announce changes, not the content they are created with: the status region starts empty and is filled
// once the page is in the document.
const useMounted = () => {
    const [isMounted, setMounted] = useState(false);
    useEffect(() => setMounted(true), []);
    return isMounted;
};

/**
 * The content of the status region, its one visible indicator: the loading, then the running check (with a loader),
 * then the last announcement (the outcome of the check, or why it did not run).
 */
const PageStatus = ({isLoading, check}) => {
    const {t} = useTranslation(NS);
    if (isLoading) {
        return t('page.loading');
    }

    if (check.isChecking) {
        return (
            <span className={styles.checking} data-testid="security-updates-checking">
                <span aria-hidden="true"><Loader size="small"/></span>
                <Typography component="span">
                    {t(check.isUserCheck ? 'page.refreshing' : 'page.running')}
                    {check.isAlreadyRunning && <> {t('page.alreadyRunning')}</>}
                </Typography>
            </span>
        );
    }

    return check.announcement ? <StatusMessage tone={check.hasFailed ? 'warning' : 'info'}>{check.announcement}</StatusMessage> : null;
};

PageStatus.propTypes = {
    isLoading: PropTypes.bool,
    check: PropTypes.shape({
        isChecking: PropTypes.bool.isRequired,
        isUserCheck: PropTypes.bool.isRequired,
        isAlreadyRunning: PropTypes.bool.isRequired,
        hasFailed: PropTypes.bool.isRequired,
        announcement: PropTypes.string.isRequired
    }).isRequired
};

export const SecurityUpdates = () => {
    const {t, i18n} = useTranslation(NS);
    const {data, previousData, loading, error, refetch} = useQuery(GET_SECURITY_REPORT, {fetchPolicy: QUERY_FETCH_POLICY});
    const [refreshReport] = useMutation(REFRESH_SECURITY_REPORT);
    // A refetch that fails (a poll during a check, a server restart) keeps the last report on the page, with the error
    // beside it: the findings and their filter stay as they were.
    const shown = data?.securityUpdates?.report ? data : previousData;
    const report = shown?.securityUpdates?.report;
    const check = useCheck({report, refetch, refreshReport, t, language: i18n?.language});
    const isMounted = useMounted();
    const [tab, selectTab] = usePageTab();
    useDocumentTitle(t('page.documentTitle', values({title: t('label')})));
    usePageEvents();
    // A saved or reset setting can change the whole report (checks turned off or on, the banner threshold): it is read
    // again. A failure shows as the query error, beside the report already shown.
    const onSettingsChanged = useCallback(() => {
        Promise.resolve().then(() => refetch()).catch(() => undefined);
    }, [refetch]);

    const findings = sortFindings(report?.findings);
    const isDisabled = report?.status === 'DISABLED';
    const status = report ? viewStatus(report) : null;

    const header = (
        <Header
            title={t('label')}
            mainActions={isDisabled ? null : (
                <Button
                    size="big"
                    color="accent"
                    className={styles.target}
                    label={check.isChecking ? t('page.checking') : t('page.refresh')}
                    aria-busy={check.isChecking ? 'true' : undefined}
                    onClick={check.onRefresh}
                />
            )}
            status={status ? <Chip color={chipColor(status)} label={t(`page.statusLabel.${status}`)}/> : null}
        />
    );

    const content = (
        <div className={styles.page}>
            {/* The tabs and the status line, with no space between them: an empty status line takes no room. */}
            <div className={styles.tabsHeader}>
                <PageTabs selected={tab} onSelect={selectTab}/>
                {/* Always in the page, so that screen readers follow it from the start; empty until the page is mounted.
                    Outside the tab panels: Check now (in the header) is announced whichever tab is open. */}
                <div role="status" aria-live="polite" aria-atomic="true" className={styles.announcement} data-testid="security-updates-status">
                    {isMounted && <PageStatus isLoading={Boolean(loading)} check={check}/>}
                </div>
            </div>

            <TabPanel tab="results" selected={tab}>
                {loading && !report && <div className={styles.loader} aria-hidden="true"><Loader size="big"/></div>}

                {error && (
                    <StatusMessage tone="warning" role="alert" data-testid="security-updates-error">
                        {t(report ? 'page.updateError' : 'page.error')}
                    </StatusMessage>
                )}

                {report && (
                    <>
                        <ReportDates report={report}/>
                        <Typography component="a" className={styles.link} href={adminUrl('manageModules')}>{t('page.manageModules')}</Typography>
                        <ReportStatus report={{...report, findings}}/>
                        <StoreErrors errors={report.errors}/>
                        {findings.length > 0 && !isDisabled && <Findings findings={findings} banner={shown?.securityUpdates?.banner}/>}
                    </>
                )}
            </TabPanel>

            <TabPanel tab="settings" selected={tab}>
                <SettingsForm onSettingsChanged={onSettingsChanged}/>
            </TabPanel>
        </div>
    );

    // The loader is rendered in the content rather than through LayoutContent's isLoading, which would also hide the
    // status region that announces the loading.
    return <LayoutContent hasPadding header={header} content={content}/>;
};

export default SecurityUpdates;
