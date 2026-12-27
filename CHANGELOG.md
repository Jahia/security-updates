# Changelog

All notable changes to this module are documented in this file.
The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the module follows
[Semantic Versioning](https://semver.org/).

## [Unreleased]

## [1.3.0] - 2026-12-27

It requires Jahia 8.2.3.11 or later (1.2.0 required 8.2.2.0), and app-shell 4.1.

### Added

- Other modules can read the security updates of the installed modules through a Java API: the OSGi service
  `org.jahia.community.securityupdates.api.SecurityUpdates`.

### Changed

- The administration page is built with Vite for app-shell 4.1, which is why this version needs a later Jahia.

### Fixed

- The menu entry of the module in the administration has an icon.

## [1.2.0] - 2026-12-17

It requires Jahia 8.2.2.0 or later (1.1.0 required 8.2.3.7).

### Changed

- The module runs on Jahia 8.2.2.0 and later. On Jahia 8.2.2.0 to 8.2.3.5, which do not screen outbound requests,
  the module screens its store requests itself when `jahia.httpClient.blockInternalAddresses` is `true`, with
  the rules and the keys of Jahia's own screening (`allowedInternalHosts`, `blockUnresolvableProxiedTargets`).
  From Jahia 8.2.3.6, Jahia's HTTP client does it, as before. A store on the host of the JVM proxy that is reached
  directly (a loopback proxy, or a proxy host in `http.nonProxyHosts`) is screened too, and a store host that the
  server cannot resolve behind a proxy is logged at WARN.

### Fixed

- The documentation said that Jahia screens outbound requests from 8.2.3.7 and by default. Jahia screens from
  8.2.3.6, and only when `jahia.httpClient.blockInternalAddresses` is `true`; Jahia ships it `false`.

## [1.1.0] - 2026-12-16

It requires Jahia 8.2.3.7 or later, like 1.0.0.

### Changed

- Settings tab: the option "Use the stores of Manage modules" is now "Use the stores configured at the
  environment level". While it is on, the default store address is disabled, with a note that says how to
  change it. The value is still saved, and still read when no store is configured at the environment level.
- The banner cannot be hidden by default: `bannerDismissPolicy` defaults to `NEVER` ("Cannot be hidden"), also
  for an empty or unknown value. An existing `karaf/etc` configuration keeps its value.
- The banner message starts with a warning icon (Moonstone's warning sign, in the banner text colour).

### Fixed

- The banner covered the Save button of the content editor in advanced mode (full screen), which jContent shows
  under the other dialogs (z-index 1031). The banner now sits under it, and it is hidden while a dialog is open.

## [1.0.0] - 2026-11-18

First release (1.0.0). It requires Jahia 8.2.3.7 or later.

### Added

- Security email (off by default): after a check, the processing server emails the components that need a
  security update to the address that receives Jahia's notifications, through Jahia's mail service, at most
  once per `emailFrequency` (`DAILY`, `WEEKLY`, `MONTHLY`) and only when a finding reaches
  `emailMinimumSeverity`. The Settings tab shows where the email goes and when the last one went out, and a
  **Send a test email** button (server administrators, one a minute). GraphQL: `securityUpdates.email` and
  `securityUpdates.sendTestEmail`.
  Only advisories of the Jahia Store are labelled "Jahia advisory" in the email; an advisory from another store
  names that store and the host of its link (pre-release audit finding SECUPD-SEC-001).
- The browser stores the banner dismissals as opaque tokens computed by the server (HMAC-SHA256 under a secret of
  the server), never as a plain hash of the component and advisory, nor of the user name, which a list of
  candidates could invert (pre-release audit finding SECUPD-SEC-002). The banner query gains `dismissalTokens` and
  `userToken`.
- Security check of the installed Jahia core and modules against the store security feed
  (`modules-repository.securityUpdates.json`, schema version 1), on a schedule and on demand. On a standard
  Jahia, the module reads the store of the module manager.
- Optional `fixes[].introducedVersion` in the feed: an installed version below it is not affected. A malformed
  value is ignored, the fix is kept, and the value is counted as skipped. A malformed fixed version is
  dropped and counted too, so the report is `PARTIAL`, never `OK`.
- Compatibility of each recommended module version, from the store module catalogue
  (`modules-repository.moduleList.json`).
- Owner-flagged versions, reported separately from Jahia advisories. A reference that looks like a CVE or
  JSA id goes to the CVE list, the first https reference is the link, and the id of the report is the
  references joined with commas (cut to 197 characters and `...`).
- The stores of the module manager are read from its OSGi factory configurations (module manager 2.14 and
  later) or from the JCR (2.12 and earlier). The official store wins for an advisory id found in several feeds.
- Report status `OK`, `PARTIAL`, `UNAVAILABLE`, `NOT_CHECKED`, `DISABLED`, error kinds with a `detail`, a
  staleness rule (older than twice the refresh interval) and `nextCheckAt`.
- **Check now** runs in the background and never blocks. The page polls the report. A hidden key
  `onDemandMinIntervalSeconds` (default 30) sets the rate limit, counted from the later of the start and the end
  of the previous check.
- GraphQL API under `Query.securityUpdates` (`report`, `banner`, `settings`) and `Mutation.securityUpdates`
  (`refresh`, `updateSettings`, `resetSettings`).
- Admin page **Server settings > System components > Security updates** (English, French), built from
  Moonstone, WCAG 2.2 AAA contrast, with two tabs: **Check results** and **Settings** (`?tab=settings` in the
  address opens the second).
- Banner for `adminTemplates` users in the Jahia UI, decided server-side: counts distinct components at or
  above a configurable severity, with dismissal policies `SESSION` (browser tab), `HOURS`, `UNTIL_CHANGE`,
  `NEVER`, keyed on component and advisory. Colours are `#RRGGBB` with a contrast of at least 7:1, with
  suggestions.
- Settings tab on the page, with full server-side validation, a confirmation before reset, and a
  read-only view for users who cannot change them. Settings are saved through ConfigurationAdmin into
  `karaf/etc`, which Jahia propagates across the cluster.
- OSGi configuration `org.jahia.community.securityupdates` (`enabled`, `refreshIntervalHours`,
  `useForgeSettings`, `extraFeedUrls`, `defaultStoreUrl`, `bannerEnabled`, `bannerMinimumSeverity`,
  `bannerIncludeOwnerReports`, `bannerBackgroundColor`, `bannerTextColor`, `bannerDismissPolicy`,
  `bannerDismissHours`, `bannerPosition`, and the hidden `onDemandMinIntervalSeconds`).
- Each advisory shows the host of the store that published it (`storeHost`), as "(from <host>)" when it is
  not `store.jahia.com`.
- The banner is a full-width bar at the top of the window by default, and the Jahia UI is made shorter so
  that the bar covers none of it. `bannerPosition` puts it at the bottom instead, or in a small box in the
  top right or bottom right corner. Jahia's dialogs open over it. It has a compact layout in a small window.
- The banner message is itself the link to the Security updates page, and the banner is closed with the usual
  cross (×), named "Hide this banner".
- A check has 5 minutes in all. An unexpected failure of one store does not stop the others, and the module
  list is not requested after a transport failure of the feed. Lists longer than 100 items are cut and
  reported.
- Audit log line at INFO for every settings change, with the user and the keys changed.

### Security

- Only https stores and feeds are accepted (`defaultStoreUrl`, `extraFeedUrls`, module manager stores).
- Changing the settings requires the `admin` permission (server administrators). Reading requires
  `adminTemplates`.
- Outbound requests go through Jahia's screened HTTP client (Jahia 8.2.3.7), checked at connect time.
- Error messages never repeat text received from a store. Responses are size and time bounded, JSON nesting is
  limited, each request has a 60 s limit for the whole request, and `extraFeedUrls` is capped at 10.
- The banner stores hashes of the user name and of the advisory keys, not the clear text. Production source maps are not referenced by the bundles and are not in the jar.

[Unreleased]: https://github.com/Jahia/security-updates/compare/1_2_0...HEAD
[1.2.0]: https://github.com/Jahia/security-updates/compare/1_1_0...1_2_0
[1.1.0]: https://github.com/Jahia/security-updates/compare/1_0_0...1_1_0
[1.0.0]: https://github.com/Jahia/security-updates/releases/tag/1_0_0
