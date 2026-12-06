# Privacy and repository preparation

The public-facing history is sanitized to remove private LAN addresses and personal author/committer email and workstation names. Historical Python bytecode is removed because generated binaries may preserve local paths. Shared model/build/kernel properties are retained for reproducibility; a firmware fingerprint identifies a software build, not a unique physical device.

No device serial number, Wi-Fi SSID/password, MAC address, account token, private signing key or ADB private key is required to build or use the app. Avoid full dumpsys/logcat captures in public reports. Keep build credentials, local.properties, keys, logs, screenshots and raw diagnostics outside Git. Ignored files are not a security boundary.

History rewriting changes commit IDs. Existing clones must not merge the old history back: preserve any personal work privately and make a fresh clone. Any previously downloaded copy, external fork, cached page or hosting-provider internal object may retain old content. Rewriting the branch does not recall those copies. Ask the hosting provider to remove cached sensitive data if necessary; rotate actual leaked credentials if any are discovered.

This was a targeted review of reachable Git objects and metadata, not a forensic certification or guarantee that every secret format was detected. A private local recovery bundle was kept outside this repository and must never be uploaded.

## Automatic privacy gate

`scripts/privacy-check.py` blocks personal data before it reaches this public repository: e-mail addresses, user home paths, LAN IPv4, global IPv6 outside `2001:db8::/32`, factory MAC addresses, Fire TV serial numbers, private keys and key/log file types. It checks files, commit messages and author/committer e-mails. Examples and tests must use documentation values: `192.0.2.0/24`, `198.51.100.0/24`, `203.0.113.0/24`, `2001:db8::/32`, and locally administered MACs such as `02:00:00:00:00:01`.

- Local hooks (pre-commit, commit-msg, pre-push): run `git config core.hooksPath .githooks` once per clone.
- CI: `.github/workflows/privacy.yml` checks the current files and the whole history on every push and pull request.
- Owner-specific values (real addresses, serials, network name) are listed only in a private file outside Git, `~/Library/Application Support/TVLight/private-denylist.txt` or `$TVLIGHT_PRIVATE_DENYLIST`; findings are reported without printing the value. Never commit that file.

## Network use

TV Light downloads `update.json` and release APKs from this repository's GitHub Releases once a day. It sends no identifiers beyond what any HTTPS request carries (IP address, user agent). Rede por cabo contacts a server only when the user presses "Testar velocidade da internet" on its status screen: it then downloads and uploads test data to Cloudflare's public speed test (`speed.cloudflare.com`) for about 20 seconds. Otherwise it only carries the device's own traffic over the cable.
