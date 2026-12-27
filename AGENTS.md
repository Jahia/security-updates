# security-updates

Jahia 8.2.3.11+ OSGi module that lists the installed components (Jahia core and modules) having updates that
fix security issues, from the Jahia Store security feed. Admin UI at
`/jahia/administration/securityUpdates` (Server settings > System components). User documentation is in
`README.md`; this file holds the internals.

## Key Facts

- **groupId:artifactId**: `org.jahia.community:security-updates` | **version**: `1.3.1-SNAPSHOT`
- **Parent**: `org.jahia.modules:jahia-modules:8.2.3.11` (gives `Jahia-Required-Version: 8.2.3.11`), Java 11
  source level (no records, no pattern-matching `instanceof`), `jahia-module-type` system, no module signature
- **Java package**: `org.jahia.community.securityupdates` (`model`, `matching`, `feed`, `service`, `graphql`, and `api`,
  the only exported one)
- **jahia-depends**: `serverSettings,graphql-dxm-provider,app-shell=4.1`
- **Permissions**: `adminTemplates` reads (report, banner, settings, email, refresh) and gates the admin route;
  `admin` (server administrators) writes (`updateSettings`, `resetSettings`, `sendTestEmail`, `canEdit`) and sees
  the email recipient. In Jahia's tree
  `adminTemplates` is a child of `admin`; the web-designer role has `adminTemplates` only
  (`root-roles.xml` in jahia-private `war/src/main/webapp/WEB-INF/etc/repository/`). The permissions are
  constants in `graphql.Permissions`; there is no `src/main/import`.
- **Config PID**: `org.jahia.community.securityupdates` (default file in
  `src/main/resources/META-INF/configurations/`, first line `# default configuration - won't be overridden`)
- Compiled against the Jahia 8.2.3.11 API (the parent, and the minimum Jahia since 1.3.0). Until 1.2.0 the module
  compiled against 8.2.2.0 and detected the newer APIs at runtime by name, as `JahiaHttpFetcher.JAHIA_SCREENING_CLASS`
  and `StoreClient.JAHIA_SSRF_BLOCKED`; that code is still there, and on 8.2.3.11 it always finds them.
- Outbound HTTP: SSRF screening (`jahia.httpClient.blockInternalAddresses`, `false` when absent, and Jahia ships
  it `false`). From Jahia 8.2.3.6 (`SsrfProtectionDnsResolver` present) always `HttpClientService.getHttpClient(url)`,
  which screens at connect time. Before 8.2.3.6 with the screening off, the same. Before 8.2.3.6 with it on: a
  direct route goes through the module's own client (`ScreenedDnsResolver`, rules in `InternalAddresses`, keys in
  `ScreeningSettings`, refusal `OutboundRequestRefusedException`), and so does a route through the JVM proxy: never
  Jahia's client there, because Jahia 8.2.2.0 (fixed in 8.2.2.1, #4329) looks its proxy client up under a key that
  never matches on Java 14+ and then returns its direct client, unscreened and without the proxy. The own client has
  `SystemDefaultRoutePlanner(ProxySelector.getDefault())`, the proxy credentials of `http(s).proxyUser/proxyPassword`,
  the proxy hosts exempt from the resolver (`ScreenedDnsResolver.jvmProxyHosts`), idle connections closed after 30 s.
  A direct request to a proxy host (loopback proxy, `nonProxyHosts`) is screened in `selectClient` (`screenDirectProxyHost`,
  SECUPD-SEC-003), since the resolver cannot tell it from the connection to the proxy.
  Behind a proxy the target is pre-resolved and screened (fail-open with a WARN when it cannot resolve, unless
  `blockUnresolvableProxiedTargets`), and a numeric host other than a plain dotted quad is refused
  (`InternalAddresses.isAmbiguousNumericHost`). The default `ProxySelector` never proxies loopback
  (`http.nonProxyHosts`). Never use `getHttpClientForConfiguredTarget` (8.2.3.6+, unscreened): the URLs can be set by
  GraphQL users.

## Architecture

| Class | Role |
|-------|------|
| `matching.SecurityMatcher` | Pure matching rules (advisory per line, owner flags, grouping, compatibility, caps: 50 refs per finding, 2,000 per report, 500 fixed versions per component, owner id 200 chars). Heavily unit tested |
| `matching.Versions` | Well-formedness, line (module major / core `major.minor.sp`), comparison via Jahia `VersionComparator` |
| `feed.SecurityFeedParser` / `feed.ModuleCatalogParser` | org.json parsers; unknown `schemaVersion` fails closed; text cleaned and bounded (tab/CR/LF -> space, control and format characters removed); versions are validated before any cut (more than 64 characters = malformed); optional `fixes[].introducedVersion` (malformed = ignored, fix kept, counted as skipped); caps (10,000 advisories and flagged versions; 100 fixes per advisory, fixed versions per fix, CVEs per advisory, references per flagged version) mark the feed truncated: `NOT_UNDERSTOOD` / `ENTRIES_SKIPPED`, message `StoreClient.TRUNCATED_FEED`; each malformed fixed version dropped from a kept fix is counted as skipped (never `OK`), a fix with only malformed versions is dropped and counted once; an unexpected `RuntimeException` is `INVALID_JSON` with `unexpected parser failure (<ExceptionType>)` and a WARN |
| `feed.JsonNesting` | Cheap depth pre-scan (rejects nesting above 64 outside strings). A quote opens a string only at the start of the document or after `{ [ , : ; =`, whitespace ignored, so a quote inside an unquoted token cannot hide the depth. Both parsers also catch `StackOverflowError` as a backstop: `INVALID_JSON`, "The security feed is nested too deeply" / "The module list is nested too deeply" |
| `feed.UntrustedText`, `feed.Json`, `feed.BoundedReader` | Text cleaning, typed JSON access, size and deadline bounded body reads |
| `feed.StoreClient` | Reads feed + catalogue of one store, maps every failure to a `StoreError` with a `StoreErrorDetail` (404 = `NOT_PUBLISHED`, catalogue skipped then); the catalogue is also skipped after a transport failure of the feed (`TIMEOUT`, `CONNECTION`, `SSRF_BLOCKED`), with no catalogue error; `TOO_LARGE`, HTTP status and parse errors still read it; messages never echo remote text |
| `feed.JahiaHttpFetcher` (DS, own `deactivate()` = `cancelAll()` + stop the watchdog + close its own client) | GET through the client chosen above (own client: pool of 2 per route, 20 in all, idle eviction, no cookies, no redirects, no retries, built on first use): 10 s connect, 30 s response, one 60 s limit for the whole request, enforced by the daemon watchdog thread `security-updates-http-deadline`; no redirects; size limits (feed 2 MB, catalogue 4 MB); an error or oversized body is not read further and the connection is closed; keeps the current request so it can be aborted. Timeout: detail `TIMEOUT`, message `Security feed: timed out (SocketTimeoutException)` (`Module list: ` for the catalogue) |
| `feed.ModuleManagerForgeSettingsReader` (DS, `ForgeSettingsReader`) | Module manager stores: OSGi factory configs `org.jahia.modules.modulemanager.forge.configuration` (module manager >= 2.14), else `JcrForgeSettingsReader`; throws `ForgeSettingsException` when unreadable (no silent fallback) |
| `feed.JcrForgeSettingsReader` (plain class) | `/settings/forgesSettings` `jnt:forgeServerSettings` nodes (module manager <= 2.12), system session |
| `feed.StoreUrls` | Absolute https only, ASCII, host, no user info / query / fragment; `isPlainHttp` for the `NOT_HTTPS` detail; `isJahiaStore` |
| `service.SecurityUpdateService` (DS, OCD) | One lock guards report, settings and schedule state, never held on the network. Daemon thread `security-updates-check`; non-blocking `refresh` (one coalesced task); `onDemandMinIntervalSeconds` from the later of last start/end; staleness (2 x interval) and `nextCheckAt`; `publish` keeps the report, then sends the security email (`EmailNotifier.afterCheck`) outside the lock while the check still runs, then `end` (in a `finally`) clears `running`, so Check now ends after the email (banner and email changes neither cancel nor restart); reads the raw properties (an unreadable value takes its default with a WARN, the component still activates); reschedules only when `Settings.sameSchedule` is false; when the schedule inputs (stores, interval, enabled) change during a check, that check publishes nothing and a rerun flag starts one new check at its end (banner-only changes do not cancel); a check that starts after a settings change clears any pending rerun; a scheduled tick skipped while one runs sets the rerun flag only if that check read its settings before the tick was due, and `nextCheckAt` = skip time + interval; a check running when the checks are disabled publishes nothing, even if they are enabled again before it ends, and one rerun follows; re-enabling shows `NOT_CHECKED` but keeps `lastSuccess`; `getBanner()` reads the report and the settings in one snapshot; the task catches `Throwable`; `deactivate` cancels in-flight HTTP |
| `service.EmailNotifier` (plain, built by the service once `MailSender` and `EmailState` are bound) | The security email. `afterCheck(report, emailSettings)`: DISABLED, then NOT_PROCESSING_SERVER (`SettingsBean.isProcessingServer()`), then NOT_DUE (previous email newer than the frequency less `DUE_MARGIN` = 1 h), then NOTHING_TO_REPORT (no finding at least `emailMinimumSeverity`, UNKNOWN never counts), then MAIL_SERVER_NOT_CONFIGURED / NO_RECIPIENT / FAILED / SENT; only SENT records the time. `sendTest`: any node, any settings, one per `TEST_MIN_INTERVAL` (60 s; a refused attempt is not counted). One WARN per blocking outcome until it changes. Never throws |
| `service.EmailComposer` (pure) | English subject, text and HTML bodies (`EmailMessage`). Findings sorted by severity then component, at most 100 listed. Feed text HTML-escaped, advisory URL shown and linked only when https, no feed text in the subject, server name reduced to printable characters (100 max) |
| `service.JahiaMailSender` (DS, `MailSender`) | Legacy `MailService` from `ServicesRegistry` (exists from 8.2.3.7 to 8.2.4, deprecated in 8.2.4): `isEnabled()`, `defaultRecipient()` (8.2.3.7: Server settings > Mail server "to"; with the mail-service module: null, the module sends to `default.recipient`), `sendMessage(from, to, null, null, subject, text, html)` (void: "sent" = accepted), run on the daemon thread `security-updates-mail` and awaited at most `SEND_TIMEOUT` (60 s; the mail-service module may send over SMTP before it returns): a send still running is FAILED, the check goes on; `deactivate()` stops that thread. Legacy mode is detected by a non-empty `getSettings().getUri()`; then an empty recipient is `recipientMissing` and nothing is sent |
| `service.FileEmailState` (DS, `EmailState`) | `lastSentAt` in `email-state.properties` of the bundle data area (temp file written with a `FileOutputStream`, which an interrupt never closes, + `ATOMIC_MOVE`), cached in memory; a time in the future is ignored by `EmailNotifier`; unreadable = none, write failure = memory only with a WARN |
| `service.ReportAssembler` | Builds one report: stores, last-good data per store, matching, status. Not thread-safe (one check at a time). `CHECK_DEADLINE` is 5 minutes from the start of the check (through `mustStop`): no new store starts after it, the store being read finishes within its own limits, and each store not reached gets `UNAVAILABLE` / `TIMEOUT` "Not checked: the check ran out of time" (plus the kept-data suffix), WARN `Security source {} not checked: the check ran out of time (5 minutes)`. Each store is isolated: a `Throwable` other than `OutOfMemoryError` and `ThreadDeath` gives that store `UNAVAILABLE` / `CHECK_FAILED` ("The check of this store failed unexpectedly; see the Jahia log", ERROR log `The check of the security source {} failed unexpectedly`), the other stores are still read and its last good data is kept |
| `service.StoreTargets` | Store order (module manager or default, then extra feeds, Jahia Store first), max 20 targets. The default store is added only when no module manager store was read and `defaultStoreUrl` is not empty, so `useForgeSettings=false` + empty `defaultStoreUrl` reads only the extra feeds. A 404 store (`NOT_PUBLISHED`) next to a working feed keeps the report `PARTIAL` |
| `service.JahiaInstalledComponentsProvider` (DS) | Started modules from `JahiaTemplateManagerService.getTemplatePackageRegistry().getRegisteredModules()` |
| `service.BannerPolicy` / `service.BannerSettings` | Pure banner decision: distinct components, `dismissalKeys` (`<component>\|<advisory id>`); lenient settings: invalid severity -> HIGH, colours -> default pair, policy -> NEVER (the default), each with one WARN |
| `service.Settings` / `service.SettingsKeys` | Lenient reading of the properties (defaults, WARN once per change; a number outside the int range is clamped, for example `refreshIntervalHours 4294967297 is out of range (1 to 720): using 720`; a multi-valued property is joined with ", "); hidden `onDemandMinIntervalSeconds` is not in `SettingsKeys.ALL` |
| `service.Colors`, `service.ContrastSuggestions` | WCAG contrast (7:1); suggestion by HSL lightness, same algorithm as `Settings/contrastSuggestions.js`, both pinned by `src/test/resources/contrast-suggestions.json` |
| `service.SettingsValidator` | Strict validation of a full settings set (UI): per-field errors (`NOT_HTTPS`, `TOO_MANY`, ...), nothing written on error |
| `service.SettingsStore` (DS) | `synchronized`; creates a new `.cfg` through a hard link (`Files.createLink`), so an existing file is never replaced; without hard links it checks that the file does not exist, then moves without `REPLACE_EXISTING`; refuses to write when the `.cfg` exists but is not loaded yet (`WRITE_FAILED` in the UI, ERROR `Could not save the security updates settings` in the log, file never overwritten); writes every key through `ConfigurationAdmin.getConfiguration(PID, "?").update(...)` with `MapDictionary` (`FrameworkUtil.asDictionary` is not available on R7), keeping `felix.fileinstall.filename` and the hidden key; audit INFO log, which never shows the `user:password@` part of a URL (nor does the `settings` query); `load()` serves the `settings` query |
| `api.SecurityUpdates` / `service.ExportedSecurityUpdates` (DS) | The Java API for the other modules (user: `module-management-community`). Exported package, version in the `export-package` property of the pom, semantic versioning: raise it with each change, a breaking one raises the major. `module-management-community` calls it by reflection, so no build fails on a rename: keep the names. JDK types only, no `model` type leaks. `isUsable()` is true for `OK` and `PARTIAL` when a feed was read in the last two refresh intervals (`ReportView.isFeedRecent()`: a check that fails keeps old feeds, so `checkedAt` does not tell); an unusable report lists no update; `jahia-core` is left out |
| `graphql.*` | One namespace: `Query.securityUpdates { report banner settings }`, `Mutation.securityUpdates { refresh updateSettings(input) resetSettings }`; `SecurityUpdatesAdvisory.storeHost: String!` is the lower-case host of the store that published the advisory or owner report; `lastSuccess` is the last check whose status was `OK`; input type `InputSecurityUpdatesSettingsValues`; `SecurityUpdatesGraphQLExtensionsProvider` (DS) holds the services, `ServiceLocator` reads them |

DS packages are listed one by one in `_dsannotations` (class patterns, `<package>.*`): add a new
package there if it gets a `@Component`, or no `OSGI-INF/*.xml` is generated for it. `Import-Package` lists
`org.json` with a wide range on purpose, then `*`.

## Settings persistence (how it survives restarts and a cluster)

From the Jahia sources (`jahia-private`):

- Felix FileInstall (`org.apache.felix.fileinstall` 3.7.4-jahia1, `ConfigInstaller.doConfigurationEvent`)
  writes a ConfigurationAdmin update back to the file named by `felix.fileinstall.filename`, through its
  `TypedProperties`, which keeps the comments and the first line of the existing file.
- The module extender (`jahiamodule-extender` `Activator.checkConfigurations`) copies the module's
  `META-INF/configurations/*.cfg` to `karaf/etc` only when the file does not exist there, or when the module's
  file has no line starting with `# default configuration`. The shipped file has that marker.
- The config manager (`config-manager` `ConfigServiceImpl`) classifies such a file as `MODULE_DEFAULT`,
  and stores `karaf/etc` in the JCR on each configuration event when its auto-save is on. This is how
  `karaf/etc` changes reach the other cluster nodes.
- When no configuration exists yet, `SettingsStore` writes the `.cfg` itself to a temp file, with the marker,
  then links it to its final name (hard link, never replacing a file), removes it again if the update fails,
  and points FileInstall at it.

## Report status

`OK` only when every configured store returned a schema-1 feed, every component was compared and the report is
not stale; `PARTIAL` when a feed is usable but the check is incomplete (any error kind except
`CATALOGUE_UNAVAILABLE`, or stale); `UNAVAILABLE` when no feed is available; `NOT_CHECKED` before the first
check; `DISABLED` by configuration. The UI shows "No known security update" only for `OK`, not stale, no
finding. The UI shows "Not available yet" when the status is `UNAVAILABLE` and every error is `NOT_PUBLISHED`.
Error kinds and details: `model.StoreErrorKind`, `model.StoreErrorDetail`; the README has the table. `UNAVAILABLE` also covers the per-store `CHECK_FAILED` and the out-of-time `TIMEOUT`; `NOT_UNDERSTOOD` / `ENTRIES_SKIPPED` also covers the caps of 100; `CATALOGUE_UNAVAILABLE` also covers a truncated catalogue; `MALFORMED_VERSION` also covers the Jahia version. The banner never depends on the report status: a `PARTIAL` or stale report still shows the banner for its findings.

## Frontend

- `src/javascript/init.js`: `jahiaApp-init:60` callback loads the `security-updates` i18n namespace,
  registers the admin route (`SecurityUpdates/register.js`) and starts the banner (`Banner/securityBanner.js`,
  plain DOM). One GraphQL request gets `jcr.nodeByPath("/").hasPermission("adminTemplates")` and
  `securityUpdates.banner`; the banner renders the server's decision and never filters findings itself.
  It refreshes every 15 min (`REFRESH_INTERVAL_MS`), on `visibilitychange` (skipped when the last fetch is less than 30 s old), and on the window event
  `security-updates:changed`; it hides while the page route is open. A failed request (network, 20 s timeout through `AbortController`, HTTP or GraphQL error, malformed answer) keeps the current banner and is retried after 60 s (`RETRY_INTERVAL_MS`). `<html data-security-updates-banner="pending|ready">` is the test hook: `pending` while a request runs, `ready` after each decision, removed when the banner stops (the e2e absence checks wait for `ready`). `init.js` isolates each step and logs a `console.warn` when one fails. Selectors: `#security-updates-banner`
  (`data-count`, `data-placement`, `data-layout`, `data-position`), `[data-sel-role="security-updates-banner-link"]` (the message itself, the only link, inside the `<p>`),
  `[data-sel-role="security-updates-banner-dismiss"]` (a cross: an inline SVG `aria-hidden`, named by `aria-label` and `title` from `banner.dismiss`; 44 by 44 pixels; inset outline on hover). Colours as CSS variables
  `--security-updates-banner-bg/-fg`.
  Placement (`bannerPosition`, `POSITIONS` in `securityBanner.js`; unknown = `TOP`): attributes `data-placement` (the setting), `data-layout` (`bar` or `box`), `data-position` (`top` or `bottom`). A bar (`TOP`, `BOTTOM`) is fixed across the window and covers nothing: `<html data-security-updates-banner-edge="top|bottom">` and the variable `--security-updates-banner-space` (its height, rounded up) give `<body>` a padding on that edge and shorten `.moonstone-layoutApp` (100vh in Moonstone; `<body>` is `overflow: hidden`) by as much; a top bar is the FIRST child of `<body>`, a bottom bar the last; a bar never moves and sets no scroll padding. A box (`TOP_RIGHT`, `BOTTOM_RIGHT`) is the LAST child of `<body>`, fixed in that corner. It moves to the other edge only when it would cover the focused element and that element is clear of the other edge, and it holds the new edge for 2 s (`FLIP_HOLD_MS`) for the same element (overlap check on focusin and again after a `requestAnimationFrame`, on scroll in capture mode and on resize, at
  most once per frame). While a box shows, `<html>` gets a scroll-padding at that side, written only when the value changes. A change of `bannerPosition` removes the banner and draws it again. `z-index` 1030: above the Jahia layout, below every Jahia overlay, including the full-screen content editor of jContent's advanced mode, which lowers its z-index to 1031 (`ContentEditorModal.scss`): above it, the banner hid the editor's Save button. While a Material UI modal is open, `ModalManager` sets `aria-hidden="true"` on every other child of `<body>`, the banner included, and the CSS then hides the banner (`visibility: hidden`), so no part of it stays visible next to the editor. At a width or height of at most 40rem it is a compact full-width strip on the edge, at most 40vh high, scrolling inside. The Hide button is created once and
  updated in place, so focus stays. The banner is announced only when the count or the dismissal keys change; the last
  announced state is in sessionStorage `security-updates-banner-announced`. After Hide, the polite status
  `#security-updates-banner-feedback` gives one text per policy. Focus goes to the last element outside the banner that had it, else to the element focused when the banner appeared, else it stays on body; Jahia's
  `<main>` is not touched.
- Dismissal (`Banner/bannerDismissal.js`, pure): identity is the `dismissalKeys` set; shown again when any
  current key is not in the stored set. The browser hashes nothing (SECUPD-SEC-002): it stores the server's opaque tokens as they are, `banner.dismissalTokens` (one per key, same order) and `banner.userToken`, which `service.FileDismissalTokens` (DS, `DismissalTokens`) computes as HMAC-SHA256 under a random 256-bit secret, cut to 32 hex characters; the secret is `dismissal-secret` in the bundle data area (owner-only, temp file + ATOMIC_MOVE, regenerated when not 32 bytes, in memory with a WARN when it cannot be written), one per cluster node. The banner query asks for the tokens only (not `dismissalKeys` nor `username`). Without valid tokens nothing is stored or compared (fail open). SESSION in sessionStorage `security-updates-banner-dismissed` (a JSON array of the tokens, per
  browser tab); HOURS and UNTIL_CHANGE in localStorage `security-updates-banner-dismissed:<user token>` as `{keys: [token per key], at}`; sessionStorage `security-updates-banner-announced` holds `<count>|<sorted tokens>`. Older records (keys in clear, plain hashes) never match, so the banner shows again (fail open). NEVER has no button; storage failures fail open.
- UI built from Moonstone (`@jahia/moonstone`, shared by module federation with `import: false`, so the Jahia
  UI's own copy runs): `LayoutContent` + `Header`, `Table`/`TableRow`, `Chip`, `RadioGroup`/`RadioItem`,
  `Switch`, `Input`, `Textarea`, `Button` (`color="accent"` for the main action; there is no `primary` variant),
  `Typography`, `Dialog` (reset confirmation), `Loader`. Controls use native `<label htmlFor>`; our own
  help/error Typography carry ids. Severity and dismiss policy are native selects (Moonstone's Dropdown names
  its listbox after the selected value). SCSS is layout only, on Moonstone CSS variables. The test double
  `__mocks__/jahiaMoonstone.jsx` mirrors the real markup and marks each component with `data-moonstone`.
  Residual: Moonstone accent and danger buttons (white text) may not reach 7:1.
  Moonstone's `TableHeadCell`/`TableBodyCell` wrap their content in a `Typography isNowrap` (ellipsis, overflow hidden):
  `SecurityUpdates.module.scss` overrides it in the findings table (`.table :is(td, th) [class*='moonstone-nowrap']`), so cell
  text wraps and the row grows; it also stops the cells scrolling (Moonstone's `overflow-y: auto`) and lets chips grow
  with their label (Moonstone's chips are 16px high). e2e `03` checks at 900px wide that no cell text is cut, no cell
  scrolls and every chip holds its label.
- `src/javascript/common/`: `constants.js` (shared constants, event names, the Jahia upgrade documentation URL,
  not verified), `i18n.js`.
- `src/javascript/SecurityUpdates/`: `PageTabs.jsx` (two tabs, `results` then `settings`: Moonstone `Tab`/`TabItem` with ids `security-updates-tab-<tab>`, `aria-controls` to the panels `security-updates-panel-<tab>` (`role="tabpanel"`, `hidden` when not selected, both always mounted so unsaved settings survive), roving `tabIndex`, ArrowLeft/ArrowRight/Home/End with automatic activation; the tab is in the address as `?tab=settings` through `history.replaceState`, so no history entry; the tabs are the first element of the page content (no intro text), the status line comes right after them, outside the panels; selectors `[data-sel-role="security-updates-tab-results|settings"]`), `SecurityUpdates.jsx` (page; it refetches the report after a settings save or reset, through the `onSettingsChanged` prop of `SettingsForm`; a failed refetch keeps the last good report and shows `page.updateError`), `useCheck.js` (Check now: calls `refresh`,
  then polls `report` every 2 s, at most 90 times, until `inProgress` is false; stops after 3 failed polls in a row and announces the failure; announces completion only once the new report is loaded; a click during a check adds "A check is already running."), `reportView.js` (pure status,
  filter and error-text decisions; when every error is `NOT_PUBLISHED` the page shows a neutral "Store details" heading `#security-updates-store-details-title`, and names the Jahia Store only for the host store.jahia.com), `ReportOverview`, `StatusMessage`, `StoreErrors` (the label "Technical details (in English):" is translated and only the server message carries `lang="en"`), `Findings`,
  `FindingsTable`, `AdvisoryList` (shows "(from <store>)" for a store other than store.jahia.com, and "(from <store>, link to <host>)" when the link goes to another host; external links get a visible new-tab icon), `propTypes.js`, `SecurityUpdates.gql.js`, `securityUpdatesUtils.js`.
- `src/javascript/Settings/EmailStatusPanel.jsx`: under the email settings, the `email` query (`no-cache`): a warning when the mail service is not ready or has no recipient, else where the email goes (the address only when the server gives it), a note when this node is not the processing server, the last email of this node; with `hasTestButton` (editable form only) a "Send a test email" button (`data-sel-role="security-updates-send-test-email"`, one request at a time) and the polite status `security-updates-email-test-status` with one text per outcome (`settings.email.outcome.*`; unknown = FAILED). The read-only summary shows the panel without the button.
- `src/javascript/Settings/`: `SettingsForm.jsx` (field ids `security-updates-setting-<key>`, errors `<id>-error`,
  help `<id>-help`), `fields.jsx`, `BannerPreview.jsx`, `ResetDialog.jsx`, `settingsResult.js` (field errors by a
  known-key map, never by arbitrary object keys), `settingsValues.js`, `colorUtils.js` (same formula as
  `Colors.java`), `contrastSuggestions.js`, `Settings.gql.js`. `canEdit=false` renders the values as text, in a `<dl>` per group, with no control.
- The report and settings queries use the Apollo fetch policy `no-cache`: both write to `ROOT_QUERY.securityUpdates` and the app shell defines no merge for it.
- Page extras: the `filteredEmpty` text announced when a filter leaves nothing.
- Settings form: after a colour suggestion focus moves to the changed field and the confirmation shows next to the preview; editing a field clears its error and the status message; during a save the text inputs are read-only and the fieldset has `aria-busy`; a refused save lists links to the failing fields ("Settings to correct:"); the disabled hours field shows a note; the default store address is disabled with a note while `useForgeSettings` is on, unless the server refused it (then it stays editable, so the alert link can focus it, until the next successful save or reset: an edit clears the error, not this); the saved message depends on whether a check setting changed (`saved` or `savedNow` in `en.json`). The reset dialog has Cancel first (focused when it opens) then the danger button "Reset to defaults", and `aria-describedby` on its body.
- Plurals use `Intl.PluralRules` with `.one/.other` keys, not i18next suffixes.
- Locales: `src/main/resources/javascript/locales/{en,fr}.json` (same keys and placeholders, checked by a test).
  French says "bandeau" for the banner and "bulletin" for an advisory.
- Feed text is untrusted: React text only, links only for `https://` URLs.
- Vite (`vite.config.ts`, `@jahia/vite-federation-plugin`) builds minified, with hidden source maps: the maps are not referenced by the bundles and `pom.xml` leaves them out of the jar; `yarn watch` builds unminified.

## Build

```bash
mvn -B clean install     # use a JDK 11 or 17 as JAVA_HOME
PATH="$PWD/node:$PATH" node/yarn/dist/bin/yarn lint     # runs the Yarn 4 of .yarn/releases
PATH="$PWD/node:$PATH" node/yarn/dist/bin/yarn test
```

Maven installs Node 22.20.0 and Yarn 1.22.22 under `node/` during `generate-resources`, then runs
`yarn build:production` (lint, vitest, vite build) in the same phase, before the Java compile and the Java tests: a
lint error fails the build. The bundled Yarn 1 hands over to the Yarn 4 release committed in `.yarn/releases`
(`yarnPath` in `.yarnrc.yml`, with `nodeLinker: node-modules`), and runs the `node` found on `PATH`, so put `./node`
first. `./node` exists after the first Maven build. Any other Yarn also runs the committed release.

Release: the SBOM of the bundle (`javascript/apps/bom/`, `.well-known/sbom`, made by `rollup-plugin-sbom` in a
production build) names the root component from `package.json`, and `release:prepare` changes only the pom. So the
pull request that dates the changelog also sets the `package.json` version to the release version (`X.Y.Z`), and
the first commit after the release sets it to the next SNAPSHOT (`yarn sync-pom`). `rollup-plugin-sbom`
detects the root component from `package.json`.

CI (`.github/workflows/on-merge.yml`, on each push to `main`): builds with `jahia/jahia-modules-action`, then merges
every `*.cdx.json` and `*bom.json` of the uploaded `target/` (the Maven BOM and the Vite BOM) and sends it to
Dependency-Track. The workflow grants no permission at workflow level (SonarQube `githubactions:S8264`), only
`contents: read` per job. Actions are pinned by commit SHA (Dependabot `github-actions` updates them), and
`cyclonedx/cyclonedx-cli` by digest (update the digest by hand with its tag). The sub-actions that
`jahia-modules-action` calls stay on its own `@v2`. A 429 from Maven Central fails the build: re-run the job.

## Tests

- Java unit tests: `src/test/java` (JUnit 5, AssertJ, Mockito 4); JaCoCo report in `target/site/jacoco`.
  `SecurityUpdatesSchemaTest` validates the UI GraphQL documents against the generated schema.
- Vitest: `src/javascript/**/__tests__` (including jest-axe), configured in `vite.config.ts`.
- `-Dtest=Class` skips `@Nested` classes with this Surefire version: use `-Dtest='Class*'`.
- Cypress (Docker): `tests/` (the `@jahia/cypress` layout), against the `storefixture` nginx service (files in
  `tests/storefixture/contents/`). The fixture store is served over https with a certificate that Jahia trusts
  (http stores are refused). Provisioning fixtures in `tests/cypress/fixtures/security-updates/` set the
  settings, point the module at the fixture store and set the hidden `onDemandMinIntervalSeconds=0` (3600 only in the rate-limit test), so no other spec
  waits for the rate limit. Specs use `cypress-axe`. `ci.startup.sh` must not print the super user password.
  Spec `09-securityUpdates-Email.cy.ts` covers the security email against the Mailpit service `smtp-server`
  (`axllent/mailpit`): `SMTP_SERVER_URL=smtp://smtp-server:1025` on the jahia service makes the `@jahia/cypress`
  (>= 8.5) provisioning script point Jahia's mail service at it (legacy `MailSettings` or the `org.jahia.modules.mail`
  PID, recipient `admin@smtp-server.localhost`); the cypress service reads it at `MAILPIT_URL=http://smtp-server:8025`
  (literals: a host value must never reach the container). The spec stops the module, deletes `email-state.properties`
  (`groovy/resetEmailState.groovy`), starts it again, then checks the test email, its rate limit, and one scheduled
  email per period (`email-daily.yml`).
  Spec `08-securityUpdates-StoreErrors.cy.ts` covers the store error pages: the `storefixture` nginx has a
  test-only njs switch on port 8081 that changes the answer of the fixture store. Jahia is bound to 127.0.0.1 in the tests.
  The compose turns the screening on (`jahia_cfg_jahia_httpClient_blockInternalAddresses=true`, with
  `allowedInternalHosts=storefixture`), so every store request of the suite is screened; spec 08 checks that a store on
  `smtp-server` (internal, not allowed) is `SSRF_BLOCKED`. To run the suite on another Jahia (for example the minimum
  version) without touching `.env`, which `@jahia/cypress` sources again: a compose override file that sets `image:` of
  the `jahia` and `storefixture-tls` services, and `COMPOSE_FILE=docker-compose.yml:<override> bash ci.startup.sh`.
  Run: build the jar (`ci.build.sh` first empties `tests/artifacts/` of jars, so only the new one is provisioned), create `tests/.env` from `tests/.env.example` (placeholders only, committed by the
  maintainer), then `cd tests && bash ci.build.sh && bash ci.startup.sh`. Never read or write a `.env` file
  with real values in an assistant session. `.env` stays in the Cypress image on purpose: `@jahia/cypress` builds with its own
  `env.Dockerfile` and its scripts source `.env` in the container. Remove the images after a run. The image contains `tests/.env`: never push `TESTS_IMAGE`.

## Gotchas

- `store.jahia.com` answers 404 for the security feed until it is deployed: the report is then
  `UNAVAILABLE` / `NOT_PUBLISHED`, by design.
- Store passwords come from the module manager (OSGi factory config or JCR) and must never be logged; transport
  errors are reported by exception type only; error messages never repeat remote text.
- The module manager stores are editable by `adminTemplates` holders: their own trust boundary. https applies,
  credentials go only to that host, no redirects.
- Metatype labels (`OSGI-INF/l10n/security-updates/config*.properties`) are read as ISO-8859-1: write accents as
  `\uXXXX` (a test checks it).
- The default `.cfg` must keep its first line `# default configuration - won't be overridden`: the module
  extender then leaves an existing `karaf/etc` file alone, and FileInstall writes UI changes back into it.
- Initial JCR content is not used. If `src/main/import` is ever added, bump the version when it changes: it is
  imported once per module version.
- A new configuration key needs: the OCD method, the `.cfg` line, en/fr labels, `SettingsKeys`,
  `Settings.fromProperties` + the constructor + `toValues`, and for a key that changes the checks
  `Settings.sameSchedule` and `SCHEDULE_FIELDS` in `Settings/settingsValues.js`, `SettingsValidator`,
  `GqlSettings`/`GqlSettingsInput`, the form fields (`FIELDS`, `GROUPS` of `SettingsSummary`), the en/fr locales, the
  README configuration table and the Cypress fixtures (every `security-updates/*.yml`, the three settings GraphQL
  documents, `Settings`/`SETTINGS_KEYS`/`FIXTURE_SETTINGS` of `cypress/utils/securityUpdates.ts`) (`DefaultConfigurationTest` and the locale tests catch most omissions). The hidden key
  `onDemandMinIntervalSeconds` is in `SecurityUpdatesConfig`, `Settings`, the `.cfg`, the metatype labels
  and the e2e fixtures; it is not in `SettingsKeys.ALL`.
- Metatype `defaultStoreUrl` is `required=false`. The dismiss labels of the metatype are the same texts as the UI.
- `HttpClientService` in Jahia core builds its pools with the default `Http1Config`: header size and count are not bounded, so the size limits cover bodies only. The module keeps Jahia's client whenever it can (proxy settings, and Jahia's screening from 8.2.3.6); its own client, used only before 8.2.3.6 with the screening on, has the same default.
- The security email goes only to the address of Jahia's mail service (never to an address from a setting). Before
  8.2.3.8 it is the legacy Server settings > Mail server "to"; from 8.2.3.8 and on 8.2.4 the mail-service module sends
  it to its `default.recipient`. The module compiles against 8.2.3.11; the legacy `MailService` API is the same there.
- Not done (known): `SecurityMatcher.toFinding` is long; no node id in the report; the report is not persisted;
  the `settings` query shows values after the lenient reading.
