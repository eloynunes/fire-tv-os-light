# Security policy and current risk assessment

## Scope

This is a limited source review and device validation, not a full independent security audit. No claim is made that TV Light is free of vulnerabilities. Version 0.4.0 does not obtain root, probe su, change SELinux, block OTA or expose a shell server. SELinux remained Enforcing during the device checks.

Network use: TV Light has the INTERNET permission only for the daily update check against this repository's GitHub releases (HTTPS only). Rede por cabo has it to carry the cable connection and for the speed test, which contacts Cloudflare's public speed test (speed.cloudflare.com) only when the user starts it. TV Light also reads the remote's battery level from the system Bluetooth service (BLUETOOTH permission) and the Wi-Fi signal level (ACCESS_WIFI_STATE) to show them on the home screen; neither is sent anywhere.

## Known risks

1. **Accessibility and overlays:** the opt-in service receives window-state events and can draw a full-screen accessibility overlay and launch apps. The manifest protects the service with BIND_ACCESSIBILITY_SERVICE and does not request window-content retrieval. Bugs can still obscure UI or redirect focus incorrectly. Disable the service in system accessibility settings if this occurs.
2. **Timing and lifecycle:** asynchronous events and already-delivered alarms cannot be rolled back atomically. Pending requests are cancelled on observed transitions, timeout and interruption, but this does not prove all possible event orderings safe.
3. **Signing and updates:** releases since 0.3.0 are signed with the project certificate published in the README, using a v3 rotation proof from the earlier debug certificate. The updater installs only an APK whose SHA-256 matches the manifest, whose version is newer and whose certificate equals the project certificate. Anyone holding the private signing key could publish a trusted update; the key stays outside the repository. Do not trust arbitrary APKs with the same package name.
4. **Legacy ADB utilities:** shell-authorized ADB has broad privileges. Foreground-only checks cannot establish absence of playback. Legacy memory/agent tools can interrupt playback, create persistent macOS LaunchAgents and compete with launcher navigation. They are disabled by default and are not part of the recommended app workflow.
5. **Other mutating scripts:** home-lock.sh now preserves unrelated service entries; it disables global accessibility only when no entries remain. Its read/modify/write sequence is not atomic against another settings writer, and an ADB failure can leave a partial change requiring inspection. Debloat, drift, speed, sleep and restore scripts modify settings/packages. The restore wrapper now only removes TV Light redirection. Other restoration is partial and depends on saved state; uninstall is not a full rollback. Inspect each script before use.
6. **Memory cleanup:** optional non-root requests may disrupt background applications, add cold-start cost or provide no benefit. Do not infer playback safety from foreground state or infer RAM savings from a successful API call.
7. **Historical root research:** GhostLock failed in the recorded trial. It is not supported, bundled or recommended. The examined third-party method attempts permissive SELinux, unauthenticated local shells and OTA changes. There is no validated unbrick procedure for this unit. Ignore historical claims that it automatically installs Magisk or guarantees Home replacement.
8. **Diagnostics and history:** logs/screenshots can expose identifiers, app usage and media/account information. Ignoring a file does not remove previously committed copies. Before changing visibility, review the entire Git history; this pass is not a forensic history scan or secret-scanner certification.

## Reporting

Do not post exploit details or sensitive device data in public issues. Contact the repository owner privately through an available GitHub contact route. If GitHub private vulnerability reporting is enabled, prefer it; availability is not assumed here. No response SLA is promised.
