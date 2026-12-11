# TV Light

A lightweight Android TV launcher for Amazon Fire TV, built with Kotlin and native Android views. Current version: **0.6.6** (versionCode 26), with the companion **Rede por cabo 0.5.0** (versionCode 6).

TV Light provides favorites, app ordering, hidden apps, remote-control navigation, an accessibility-based Home redirect and, beside the clock, the weather, a sleep timer, the remote's battery level and the current connection (cable, Wi-Fi signal or no internet). The sleep timer (15 to 120 minutes, set on the home screen or with the remote's live-TV button) warns 5 minutes and 1 minute before it puts the Fire TV to sleep; the TV set turns off too when HDMI-CEC allows it. Weather location comes from the public IP address (see SECURITY.md). TV Light includes a screensaver with landscape and wildlife photos (10 public-domain photos; credits in [docs/WALLPAPERS.md](docs/WALLPAPERS.md)), the clock, the date and the weather. It does not replace Fire OS or install root.

## Support and limitations

Device-tested on Fire TV `sheldon` / `AFTSS`, Fire OS 7.7.1.7 (`PS7717.5741N`, incremental `0036408028548`), Android 9. Other devices and firmware versions are not validated.

- Home redirection uses an optional accessibility service. The Amazon Home may briefly appear; this is not a native Home replacement.
- Fire TV Settings open through Amazon's settings entry point. Home and Settings windows are distinguished so Settings are not redirected.
- Automatic memory cleanup is disabled by default. Non-root cleanup requests do not guarantee that an app exits or that memory/performance improves.
- Automatic Prime Video force-stop and privileged Home configuration are not implemented.
- No `su` probing, kernel exploit or privileged backend is included. TV Light uses the network only for the daily update check described below.
- Security review is limited: this project is not a certified secure product. Read [SECURITY.md](SECURITY.md) and [known issues](docs/KNOWN-ISSUES.md).

## Wired Ethernet without root ("Rede por cabo")

`ethernet/` is a companion app (`com.firetvoslight.ethernet`, no home-screen icon) that makes a USB Ethernet adapter work on Fire TV without root. Fire OS 7 on `sheldon` does not bring the adapter up: its kernel driver switches Realtek RTL8153B adapters (0bda:8153) away from the standard CDC-ECM mode and then does not support the chip. The app talks to the adapter directly through the Android USB host API and connects it to Android through a local VPN interface:

- `usb/Rtl8153Device.kt`: userspace RTL8153B driver (vendor mode). Register logic derived from the BSD-licensed FreeBSD/OpenBSD `ure(4)` driver; its copyright notice is kept in the source files. Other adapters use the generic CDC-ECM driver (`usb/EcmDevice.kt`).
- `net/`: userspace ARP, DHCPv4 (with lease reuse), IPv6 SLAAC/RDNSS and 1:1 address translation so the LAN address is not owned by the Wi-Fi interface.
- Plug and play: starts on boot and on adapter attach; falls back to Wi-Fi automatically when the cable is unplugged. Status appears in TV Light Settings → "Rede por cabo".
- Internet speed test (download, upload, latency) on that status screen, run only on request against Cloudflare's public speed test; the result says whether it was measured over the cable or Wi-Fi. Reference device over the cable: 130 Mbps down, 90 Mbps up.

One-time setup with ADB (pre-authorizes the VPN and the USB adapter so no dialog is needed afterwards): `DEVICE=ip:port APK=/path/rede-por-cabo.apk ./scripts/ethernet-setup.sh`. Undo with `--uninstall`.

Measured on the reference device (RTL8153B, gigabit link, 50 MB HTTP download): about 150 Mbps over the cable versus about 24 Mbps over the same device's Wi-Fi. The ceiling is the stick's USB 2.0 port and the userspace path.

## Automatic updates

TV Light checks `releases/latest/download/update.json` of this repository once a day, downloads silently, and installs only when the TV is idle (TV Light in front with no key pressed for 2 minutes and no audio playing, or screen off). Only TV Light and Rede por cabo, if already installed, are updated. An update is installed only if its SHA-256 matches the manifest, its version is newer, and its signing certificate equals the project certificate:

`SHA-256 cdf3fbfca79de9b92c6d4242bd90e0f44d34508da5341405706ef1af0f50f1a7`

The TV Light accessibility service confirms the system installer dialog only for an installation TV Light itself started, within a short time window. Releases are produced with `scripts/release.sh` (signing keys stay outside the repository; TV Light uses APK Signature Scheme v3 key rotation from the earlier debug certificate). Pre-grant the install permission once: `adb shell appops set com.firetvoslight.launcher REQUEST_INSTALL_PACKAGES allow` (done by `scripts/install.sh`).

## Help solve the remaining problems

**Still unresolved:** completely eliminating the Amazon Home flash and safely terminating idle Prime Video automatically. Neither is promised by the current version. See [open problems and acceptance criteria](docs/OPEN-PROBLEMS.md), [development history and results](docs/PROJECT-HISTORY.md), and [privacy guidance](docs/PRIVACY.md). Contributions should start with reproducible, sanitized evidence rather than root or system-component removal.

## Build

Requires JDK 17 and Android SDK 34. Set `sdk.dir` in your untracked `local.properties` or configure your Android SDK environment.

```sh
./gradlew testDebugUnitTest lintRelease assembleRelease
```

Release builds are unsigned by default. For owner-controlled signing, set all four environment variables: `TVLIGHT_KEYSTORE` (absolute path), `TVLIGHT_STORE_PASSWORD`, `TVLIGHT_KEY_ALIAS`, and `TVLIGHT_KEY_PASSWORD`. Never commit these values or a keystore. If configured incompletely, the build fails instead of choosing a fallback key.

Developer scripts now require an explicit `DEVICE` ADB serial or IP:port. `APK=/absolute/signed.apk DEVICE=serial ./scripts/install.sh` verifies the APK signature and package name, then requests an update without automatic uninstall or accessibility changes. Set `APKSIGNER`/`AAPT` if build-tools are not discovered. `home-lock.sh on|off` preserves unrelated accessibility services. `restore-original.sh` now only disables TV Light redirection; it does not reset unrelated settings or uninstall the app. Uninstall remains explicit and destroys app data.

Sign your APK with a key you own and keep it secure. Android updates require a compatible signing certificate. Do not uninstall to bypass a certificate mismatch if you need to preserve app data.

Earlier private builds used a local Android debug certificate. From 0.3.0 the project certificate above signs releases, with a v3 rotation proof so existing installs update without uninstalling. No private signing key is distributed here.

## Install and use

Install a signed APK using Android's package installer or authorized ADB on your own device. Keep ADB on a trusted network and disable debugging when finished. Enable the TV Light accessibility service manually in Fire TV accessibility settings if you want Home redirection; the launcher itself can run without it.

Remote controls: directional buttons navigate, OK opens an app, Menu or long-press OK opens options. In Move mode, directions reorder and OK confirms. Settings provides an explicit route to Amazon Home.

Screensaver: Fire OS has no menu to pick a third-party screensaver, so enable it over ADB:

```bash
adb shell settings put secure screensaver_components com.firetvoslight.launcher/.TvLightDream
adb shell settings put secure screensaver_enabled 1
adb shell settings put system screen_off_timeout 600000
```

The last line starts the screensaver after 10 minutes without use. To go back to Amazon's screensaver, run `adb shell settings delete secure screensaver_components`.

Your own photos: copy them to the app's folder on the device and they join the screensaver after the built-in photos (next time it starts). They stay only on the device; never add them to this repository.

```bash
adb push my-photo.jpg /sdcard/Android/data/com.firetvoslight.launcher/files/fotos/
```

Updates preserve data when accepted by Android. Uninstalling does not undo external ADB settings, disabled packages or computer agents.

## Validation

0.6.6 / Rede por cabo 0.5.0: 126 JVM tests (app) and 152 JVM tests (ethernet) pass; release lint has zero errors. On the reference device the live-TV button (with the Amazon guide disabled) opened the sleep-timer pop-up over a playing video without pausing it, the sleep timer turned the TV off through the Alexa routine, and apps without a TV banner (and Settings) show large artwork across the whole tile. In 0.6.0 the screensaver started after the idle time, showed the photo, clock, date and weather, changed photo after 30 s and returned to TV Light on a key press. In 0.6.1 the screensaver runs in its own process, and the Settings tile art drew correctly in 5 of 5 fresh installs (it was cut in half in 4 of 5 before the fix). In 0.6.2 the sleep timer reads the TV's HDMI state before each Alexa call: with the TV on it made one call and the TV turned off with Alexa silent; with the TV already off it made no call. In 0.6.3, with the TV off, pressing the remote's microphone button made one call to the power-on routine and the Fire sent the HDMI-CEC power-on about 4 s after the press. In 0.6.6 the screensaver photos (still, 1:1 with the 1080p screen, near-lossless) were confirmed sharp on the reference TV by the owner.

Earlier: 0.4.0 / Rede por cabo 0.4.0: 68 JVM tests (app) and 148 JVM tests (ethernet) pass; release lint has zero errors. On the reference device the home showed the remote's battery and the cable connection, and the speed test over the cable measured 122 Mbps down, 104 Mbps up and 75 ms latency. The Wi-Fi, no-internet and low-battery displays are covered by JVM tests only.

Earlier checks (0.3.2 / Rede por cabo 0.2.1, 61 and 137 JVM tests). On the reference device (Fire TV `sheldon`, RTL8153B adapter, gigabit link) these were checked:

- adapter driven in vendor mode; link, DHCPv4, IPv6 SLAAC and DNS over the cable;
- six spaced 50 MB downloads entirely over the cable, 114 to 152 Mbps (Wi-Fi alone: about 24 Mbps);
- LAN router reachable over the cable, about 1.2 ms;
- simulated unplug: Wi-Fi keeps the internet up during the outage, and the cable is back about 2.6 s after replug;
- after a reboot, Fire OS asks for USB access again. The TV Light accessibility service answers it ("Permitir sempre") only when the system dialog names Rede por cabo and the companion reports that it requested access. The cable was up about 1 s after the confirmation;
- TV Light updated in place from the debug-signed 0.2.0 to the project-signed build through key rotation, keeping its data and accessibility service.

These tests do not establish universal compatibility, DRM certification, long-term stability or absence of security issues.

## Repository layout

- `app/`: Android app and JVM tests.
- `ethernet/`: Rede por cabo companion app (USB Ethernet without root) and JVM tests.
- `scripts/`: optional developer/device utilities; some legacy tools change device settings or create computer agents. Do not run them as a setup checklist.
- `docs/KNOWN-ISSUES.md`: current limitations and risks.
- `docs/OPEN-PROBLEMS.md`: the two unresolved goals and validation criteria.
- `docs/PROJECT-HISTORY.md`: implementation decisions, failed approaches and actual results.
- `docs/PRIVACY.md`: redaction and rewritten-history guidance.
- `.github/ISSUE_TEMPLATE/`: bug-report and research-proposal templates.
- Other Portuguese documents under `docs/`: historical development notes, not current installation instructions. Security-sensitive claims are superseded by this README and SECURITY.md.

## Contributing and licensing

Include device/build information and reproducible steps in reports; redact account information and media titles. Never attach signing keys, ADB keys, credentials or complete private device dumps. Files derived from BSD-licensed code keep their original notices. No license has been selected yet for the rest: public visibility alone does not grant an open-source license. Obtain permission before redistribution or reuse beyond applicable law.
