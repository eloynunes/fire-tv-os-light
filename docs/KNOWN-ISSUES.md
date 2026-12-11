# Known issues — TV Light 0.6.5

- Live-TV button as sleep-timer key: Fire OS does not deliver remote keys to accessibility services, so TV Light reacts to the system's guide launch. For a clean pop-up over the video, the Amazon live-TV guide must be disabled over ADB (`pm disable-user --user 0 com.amazon.tv.livetv`; undo with `pm enable com.amazon.tv.livetv`). With the guide enabled, the guide opens first and TV Light has to close it, which can interrupt the video.
- Sleep timer TV power-off depends on Alexa: the Voice Monkey trigger must start an Alexa routine whose action is a custom spoken command (for example "turn off the TV"). A routine using the TV device's "Power: Off" action reached the Fire but never sent the HDMI-CEC power-off on the tested unit. Voice Monkey can answer 200 while Alexa never delivers the command to the Fire (seen on the reference device: first call lost and second one worked; on another night two calls 10 s apart were both lost). A call while the TV is already off makes Alexa speak out loud, so TV Light 0.6.2 reads the HDMI connection state before each call (the reference Sony drops off HDMI about 1 s after turning off) and calls again, at 10, 30 and 60 s, only while the TV is still connected. If the Fire reports no HDMI state, it calls once. Whether this is always enough is not yet known.
- Turning the TV on with the remote's microphone button also depends on Alexa (a second Voice Monkey trigger whose routine says "turn on the TV"). Fire OS gives apps no access to that button, so TV Light reads it from Amazon's key log (READ_LOGS) and cannot stop the Alexa voice screen from opening. It only calls when the HDMI state says the TV is off. TV volume cannot be changed by software on the reference setup: the Fire's HDMI volume is fixed, volume keys send no HDMI-CEC volume, and Alexa reports the TV as not compatible with volume.

- Screensaver: Fire OS has no setting to choose it, so it is enabled over ADB (see the README). The photo change every 30 s was checked briefly on the device; long-term memory use was not measured. Since 0.6.4 the photos are decoded in full color at 2074×1166 (about 10 MB each, at most two at a time, in the screensaver's own process). Since 0.6.5 personal photos copied to the app's `files/fotos` folder on the device join the rotation after the built-in ones; they are never packaged or committed (the privacy check blocks JPEG/HEIC anywhere and other images outside app resources), and uninstalling the app deletes them.

- Amazon Home can flash before accessibility redirection; native Home replacement is not implemented.
- Compatibility is tested only on the sheldon/AFTSS firmware listed in the README. Amazon firmware changes may alter accessibility events or Settings components.
- The Home allowlist recognizes known Amazon Home Activity names. Unrecognized windows are not force-redirected; firmware changes may require an update.
- App launches are asynchronous. Cancelling a pending request cannot undo an Activity launch already accepted by Android.
- No validated automatic Prime Video termination, playback-aware cleanup, privileged backend or root support.
- Release lint retains 26 warnings in TV Light and 8 in Rede por cabo (including newer Android API behavior, vector compatibility and Context/view patterns). Zero lint errors does not mean zero runtime bugs. Warnings were not suppressed to claim a clean audit.
- Remote battery: Fire OS reports the level only while the remote is connected; when it sleeps the home keeps showing the last level read, so the number can lag behind. The level comes from a hidden Android 9 Bluetooth method; if a firmware update removes it, the battery icon disappears.
- The home's Wi-Fi, no-internet and low-battery displays were checked by JVM tests only, not on the device.
- Short device checks do not validate all streaming services, DRM, physical remote timing, long-term memory behavior or every lifecycle sequence.
- APK rollback can be rejected by Android's downgrade/signature rules; backup APKs alone do not preserve private data.
- UI strings and historical developer notes are currently Portuguese. The public overview and security policy are English; full UI localization is not yet implemented.
- Build output is unsigned. Installation now requires a pre-signed TV Light APK, verifies signature integrity and package identity, and stops on errors. SDK discovery still defaults to a macOS Homebrew layout; set environment paths on other systems.

## Fixed in 0.2.0

Settings are no longer classified as Home merely because they share Amazon's package. The Settings button uses Amazon's actual main-settings entry point instead of the generic action routed to a CTS handler. Pending Home/app launches and delayed curtain callbacks are cancelled at lifecycle boundaries. Automatic privileged actions were removed and automatic cleanup now defaults to off.

## Repository hardening after 0.2.0

Accessibility updates preserve other services and include readback verification. Install no longer masks ADB failures or re-enables accessibility blindly; it rejects unsigned APKs and other package names. Device selection is explicit. Restore no longer uninstalls or resets unrelated settings. Release signing supports owner-provided environment credentials without embedding keys. These tooling/build changes do not replace the installed app certificate or claim to eliminate the Home flash.
