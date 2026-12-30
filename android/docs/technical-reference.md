> [Project README](en/README.md) · [简体中文 README](../README.md) · [中文技术参考](zh/technical-reference.md)

# calibox technical reference

`calibox-core` does the proxying; `caliboxd` manages its whole lifecycle and keeps the notification service alive with a periodic check. The calibox APK has two parts: a native management UI (it replaces the web panel and can deploy the core and daemon with one tap using root), and the notification service, which runs in a separate `:service` process started by `caliboxd`. With root, the app itself never runs calibox-core; devices without root can use [VPN mode](#vpn-mode-no-root), where the app runs the bundled core through Android's VPN.

## Layout and deployment

| Path | Purpose |
| --- | --- |
| `daemon/` | C++ daemon, CMake and the native build script |
| `android/` | Gradle project and build script for the APK |
| `build.sh` | Builds the daemon, then the APK |
| `dist/` | What gets deployed to `/data/adb/calibox` |

`dist/` layout:

```text
dist/
├── caliboxd
├── profile-helper       # the same profile compiler as the bundled core; survives root core upgrades
├── calibox-vpn-exec
├── calibox.apk
├── config.json
├── clash_profile.yaml    # local copy, not deployed (see "Profile")
├── start.sh
├── stop.sh
└── work-dir/
    ├── calibox-core
    ├── GeoIP.dat
    └── GeoSite.dat
```

`.enabled` lives at `/data/adb/calibox/.enabled`. The start and stop scripts manage it, so it is not shipped in `dist/`. `dist/clash_profile.yaml` is only a local copy of the profile and contains personal proxy and controller credentials; neither it nor the runtime file `dist/work-dir/cache.db` is committed to Git or packed into the APK.

A first deployment only needs the APK and the notification permission:

```sh
adb install -r dist/calibox.apk
adb shell pm grant dev.calibox.tsu android.permission.POST_NOTIFICATIONS
```

Then open the app, grant root under Settings → Service and tap "Install / update core and daemon". Import a profile or download one from a subscription under Dashboard → Profile, and finally start the service on Overview. Copying `dist/` to `/data/adb/calibox` by hand still works too.

## App

Navigation is a labelled bar at the bottom, like the web dashboard on a phone. It slides away while you scroll on through a page and comes back as soon as you scroll back or reach the top; every scrolling view registers with `MainActivity.floatAbove` so its last item can scroll clear of the bar. Pages fade in and rise when switching, and the selected button shows a Material 3 pill indicator:

| Button | Contents |
| --- | --- |
| Overview | Service state, a round start/stop button floating above the navigation (play while stopped, stop while running; long press restarts), live up/down chart, total traffic, connections, memory, TUN switch and outbound mode; the globe button at the top right opens the web panel |
| Dashboard | A row of scrolling tabs at the top switches between nine parts (the last choice is remembered, and the title bar shows the current part's name and tool buttons): **Proxies**, **Profile**, **Dialers**, **Rules**, **Connections**, **Traffic**, **Capture**, **Users** and **Logs**, see below |
| Settings | Three categories at the top (the last choice is remembered): **Service** (run mode, deployment, start on boot, per-app proxy), **Core** (core settings, GEO data source, core actions, controller) and **Interface** (proxy display, testing and switching, appearance, language). Every card folds by tapping its title, and each card remembers whether it is open; deployment, per-app proxy, core settings, proxy display and appearance start open |

Dashboard parts:

| Part | Contents |
| --- | --- |
| Proxies | Proxy groups (in GLOBAL order; groups named `xxx[abc]` go into drawer abc), tap to switch node, long-press a node to test it, long-press a group to test the whole group (with a test animation; there is no automatic testing), brand icons for groups whose names contain brand keywords (OpenAI, Anthropic, Claude, Gemini, Google, Meta, Microsoft, Apple, Grok, DeepSeek, Perplexity, Mistral and generic AI), search, sorting, hiding unavailable nodes. Landing nodes show only their relay entries by default (names ending in an explicit non-empty `{tag}`, such as `<landing>{vhk1u}` or `<landing>{vjp1t}`; the landing node itself appears only when "Allow direct landing nodes" is on in Settings). Proxy providers show update time, traffic and expiry |
| Profile | Several saved profiles, each with its own name, subscription URL or local file, request headers and download proxy; tap one to use it, refresh to update a subscription, edit or delete (see "Profile" below); profile compatibility |
| Dialers | The hop each outbound dials through (`/dialers`); view all, chained or overridden ones, tap to change the hop, reset one or all. Entries the core locks are read-only |
| Rules | Add, edit, disable and delete the dynamic rules in `route.db` (`/route/rules`; applied at once, the profile is untouched), with the reason when one is not applied; then the profile's own rules and rule providers, read-only. Older cores without this API show only the latter |
| Users | Sessions, traffic and quota of inbound users (`/users`), refreshed every 3 seconds |
| Connections | Active connections refreshed every second, live speed, filter and sort, details, close one or all |
| Logs | Live logs by level, filter, pause, clear |

The app shares its layout, corner sizes, component styles and default warm calibox palette with the web panel in `calibox-core/client-dashboard`, implemented with this project's native Kotlin views (`Ui.kt`). Motion still follows [FlClash](https://github.com/chen08209/FlClash) and [LibChecker](https://github.com/LibChecker/LibChecker):

- Section cards have 14dp corners, list cards 12dp and nodes 8dp, all with a 1px outline and no shadow; titles start with a 40dp tonal icon tile.
- Proxy groups show what happens to open connections when they switch node (`reset-conn`, `keep-conn`, `trans-conn`; long press explains it). When the core disables or replaces a feature for lack of a permission, the Core card shows a warning count; tap it for details (`/warnings`).
- Overview: while running, the status dot sends out a pulsing ring; speeds are large tabular figures with small units, marked by coloured ↓/↑ arrows instead of words; the chart is a smooth Bézier curve with a gradient fill, new samples slide in from the right and the scale eases when it changes; total traffic, connections and memory are separate tiles, and tapping "Connections" opens the Dashboard's Connections part.
- Motion: buttons, cards and nodes sink slightly when pressed and spring back; the highlight of segmented controls slides with a little overshoot; pages and parts slide in from the direction of travel and their cards rise one after another; the title text slides when it changes; navigation icons bounce and the indicator grows out; settings cards open and close by animating their height; the header lifts and takes the surface colour once the content scrolls.
- The selected node is marked with a tonal background and a primary outline.
- State is shown by icons rather than sentences (`Ui.StatusLine`): the header subtitle has a green tick with the kernel version or a red mark when the controller is unreachable; the Core card shows the kernel state (tick, waiting, error) and the controller address behind a link icon, and adds an error line only when it says more than "can't connect"; the deploy summary in Settings has a tick, warning or error. Proxy groups that choose a node by themselves get a small type icon (URLTest, Fallback, LoadBalance, Relay; the name shows on long press), while ordinary Selector groups carry no badge.

Swipe left or right to move between Home, Dashboard and Settings. The floating bottom navigation pill and icon colours follow the same fractional page position, including cancelled drags, flings and interrupted tap animations. Vertical scrolling and child controls retain their touch handling; previewing a neighbour does not start its background polling. Dashboard's inner tabs still use their segment bar.

The UI is available in English and Simplified Chinese. It follows the system language by default and can be switched in the list under Settings → Interface → Language (each language is shown in its own name). On Android 13 and later the system's per-app language setting is used (the two stay in sync), and the notification and Quick Settings tile switch with it. Strings live in `android/app/src/main/res/values/strings.xml` (English, the default) and `values-zh/strings.xml`. To add a language, add `values-xx/strings.xml` and add it to `Lang.TAGS` and the name list in `SettingsPage.buildLanguage`; the locale list the system settings need is generated by the build.

Appearance is under Settings → Interface → Appearance. The theme mode can follow the system or be forced light, dark or black. The default calibox palette uses the launcher artwork’s orange, ink blue, and pale blue. You can also choose wallpaper colours on Android 12 and later or one of eight presets. Presets are generated by `Palette.kt` the Material 3 way: the seed's hue is taken and the primary, container, background, surface and other roles are produced at fixed CIE L\* tones, so changing the colour never changes contrast (`tests/run.sh` checks the contrast of every preset in light and dark). `Theme.kt` overrides the light/dark mode and replaces the `app_*` colours; pages must read colours through `Ui.color`, since a direct `getColor` does not follow the accent. Status colours (running, warning, error) and the download/upload colours do not follow the accent.

Settings → Interface → Proxy display has separate switches for folding proxy groups by their `[tag]` suffix, folding relay node variants, and allowing direct landing nodes. With group folding off, names like `Video[media]` show in full as separate groups; with variant folding off, variants show as separate nodes, and landing nodes are still governed by the direct-landing switch. The defaults keep the original behaviour, and the switches never change the profile or the current node selection; saved group expansion is kept.

The node layout can be adaptive (2–4 columns depending on screen width), list (1 column) or grid (2 columns). The lightning button on the right of a group tests it directly; long-pressing the group name still works. Searching temporarily expands matching groups and proxy providers, and search results can be collapsed by hand; clearing the search restores the previous expansion, and a hint is shown when nothing matches. The layout choice and the explicit test buttons follow [FlClash's proxies view](https://github.com/chen08209/FlClash/tree/be84736605527034689c95bf27828ff27d912c5e/lib/views/proxies), implemented in this project's native Kotlin UI.

Settings → Core → GEO data source picks where calibox-core downloads GeoIP, GeoSite, MMDB and ASN data: **From the profile** (no override, the default), **MetaCubeX (GitHub)**, **MetaCubeX (jsDelivr CDN)**, **Loyalsoldier** (GeoIP/GeoSite from `v2ray-rules-dat`, MMDB from `Loyalsoldier/geoip`; ASN stays as the profile has it) or **Custom URLs** (http/https; an empty field keeps the profile's URL). The choice is stored in `profile-options.json` (`geo-provider`, `geox-url`) and applied by the profile compiler as `geox-url` entries in the runtime copy, in both run modes (root mode through caliboxd and `profile-helper`); the subscription itself is never changed. Saving restarts an active core. Files already in the work directory stay in use until they are refreshed, so tap "Update GEO data" in the same card afterwards.

The controller address is read by default from `files/panel.json`, written by the daemon (or by VPN mode). If neither has ever run, the top-level `external-controller` and `secret` of the profile are read through root (directly in VPN mode). Switching the run mode deletes the old `panel.json`. The address can also be set by hand under Settings → Core → Controller.

At build time the `stagePayload` task packs the deployment from `dist/` into the APK's `assets/payload/`, with a sha256 manifest. The core is the exception: it is packed as `lib/arm64-v8a/libcalibox.so`, because Android only lets an app execute files in its native library directory; root deployment copies that same file from there, so the APK does not carry two copies. `caliboxd`, `start.sh`, `stop.sh` and the core are replaced on every install (skipped when the content is identical); `config.json` and the GEO data are written only when missing on the device; `clash_profile.yaml` and `cache.db` are never packed. Files are written as `.new` and then renamed, so replacing a running binary is safe; if the daemon or the core is replaced while the service runs, it is restarted in the background. When the deployment matches the bundled version, the management page shows a single summary line, and details and the install button appear only when it is expanded. Start on boot writes `/data/adb/service.d/caliboxd.sh` (works with Magisk, KernelSU and APatch), which runs `start.sh` after boot only if `.enabled` exists.

Stop and restart run detached from the app process through `setsid`; the app then polls `caliboxd --status` until the state settles.

## Profile

Both run modes share one source profile: `/data/user_de/0/dev.calibox.tsu/files/clash_profile.yaml`, in the app's device-protected storage. The app can read and write it without root; caliboxd reads it directly as root, and the `profile` entry of `config.json` points here by default. The normal private directory `/data/user/0/…` is not used because it is only accessible after the first unlock following boot, while start on boot and always-on VPN may need the profile before that. The file is encrypted with the device key but not protected by the lock screen credential, the same as `/data/adb`. Uninstalling the app deletes it too.

Android treats `dev.calibox.tsu` as a separate app from `dev.calibox.android`. Deploying root mode from calibox imports the old shared profile if calibox has none and updates the old default profile path in `config.json`. Android permissions and app preferences belong to the new installation.

Root-mode subscription updates send the generated runtime YAML as an inline controller API payload. This allows hot reload when app-private storage is outside the kernel home directory, while retaining calibox-core's safe-path checks for file-based API requests.

Dashboard → Profile → Compatibility → "Fill in missing settings with compatible defaults" is on by default. It fills in missing DNS, controller, ports, TUN, a node selection group and a fallback rule in the runtime copy, and enables DNS if it was turned off; existing resolvers, rules and groups take precedence. With it off, root mode runs the profile as is; VPN mode still has to adapt the TUN that Android takes over and the privileged listening ports it cannot use, and reports a clear error when required DNS is missing. The original subscription is always kept, and the runtime copy is regenerated on start, import and reload: `.runtime.yaml` next to the original for root, `files/vpn/config.yaml` for VPN. This processing follows [CMFA's profile processing](https://github.com/MetaCubeX/ClashMetaForAndroid/blob/main/core/src/main/golang/native/config/process.go).

The Profile part keeps any number of profiles. Each row shows the source (cloud for a subscription, document for a local file), the name and when it last changed; the one in use is tinted and ticked. Tapping another row puts it in use, the refresh button downloads that profile's subscription again, and the pencil (or a long press) edits its name, URL, request headers and download proxy, or deletes it. The profile in use can't be deleted; switch first, so the core always has one.

Profiles are stored in `files/profiles/` in the same device-protected storage: `profiles.json` holds the list (it can contain header tokens and stays in the app's private storage), and each profile has its own `<id>.yaml` plus a `.bak` of the previous version. The profile in use is copied to the shared `clash_profile.yaml`, so the daemon, `config.json` and VPN mode run it exactly as before. On first start after upgrading, an existing `clash_profile.yaml` is adopted as the first profile together with the old subscription URL, headers and proxy settings; in root mode the URL in a hand-written update.sh is still picked up once if the profile has none.

New content (an imported file, a new subscription, an update) is checked with the bundled kernel before it is saved; content that fails stays out of the list and the log gives the kernel's reason. A new subscription is listed only once its first download worked, and on failure the editor comes back with what was typed. The first profile is put in use straight away; later ones are added alongside, and a tap puts them in use. Switching to a saved profile skips the full kernel check (it was checked when saved) and only adapts it for the current mode, so a switch takes a few seconds; updating the profile in use reloads the running core as before.

Saving content: the profile is first checked with the bundled core's `calibox-core -t` (VPN mode checks the version with the rewritten tun section), the previous version of that profile is kept as its `.bak`, and if it is the profile in use it also replaces `clash_profile.yaml` (backed up as `clash_profile.yaml.bak`) and a running service reloads right away. The progress panel goes through connecting/reading, downloaded bytes (a determinate bar when the server sends a length), the core check and the reload; it fades out after success, and on failure it stays and the log gives the reason.

Download settings belong to each profile and are set in its editor:

- **Extra request headers**: one `Name: value` per line; lines starting with `#` are ignored, and for repeated names (case-insensitive) the last line wins. Invalid names or values are flagged in place and the download is refused. The default is `User-Agent: clash.meta`, which can be overridden here.
- **Download through**: direct (no proxy; in VPN mode the app's own traffic still goes through the VPN), calibox-core (reads the running core's mixed port through the controller's `/configs`, falling back to the HTTP and then SOCKS port; needs the service to be running), or a custom proxy (`http://host:port`, `socks5://host:port` or `host:port`).

Headers may contain tokens, so logs record only header names.

When upgrading from an old version in root mode, the app migrates once: if it has no profile yet, it copies `/data/adb/calibox/clash_profile.yaml`; if `config.json` still points to the old path, it is changed to the new path, and caliboxd is restarted once if it is running. The old file is left in place and can be deleted by hand once everything checks out.

## VPN mode (no root)

Switch the run mode to "VPN (no root)" under Settings → Service to use the app on a device without root. If `su` is not found the first time the app opens, VPN mode is selected automatically. Stop the service of the current mode before switching (both use the same ports).

- The shared profile above is used. The `files/vpn/` below is also in device-protected storage (`/data/user_de/0/dev.calibox.tsu/files/vpn/`). GEO data is copied from the APK to `files/vpn/work-dir/` on first use.
- On start, `VpnCoreService` (in the `:service` process) generates the runtime copy with the bundled core's profile compiler, replacing the TUN with one that receives fd 3 and turning off the core's auto-route and process lookup. Without root, Settings → Core → Core settings → TUN stack offers **System / gVisor / Mixed**; switching restarts the core.
- **Per-app proxy**: Settings → Service → Per-app proxy offers "All apps / Only selected / Bypass selected", picked from an app list (searchable, can show system apps, lists only apps that request network access). Without root the core cannot map package names to uids, so filtering is done with `VpnService.Builder`'s `addAllowedApplication` / `addDisallowedApplication` rather than `tun.include-package` / `exclude-package` in the profile (those work only in root mode). With "Only selected" this app always stays inside the VPN, otherwise replies on the system/mixed stack could not get back to the TUN. Uninstalled package names stay in the selection and are skipped when building the VPN; if "Only selected" has no installed selected apps, all apps are proxied, so the VPN never shows connected while proxying nothing. Settings are stored in `files/profile-options.json` (`vpn-apps-mode`, `vpn-apps`); changing them while the VPN runs rebuilds the VPN interface and restarts the core. Listing all apps needs the `QUERY_ALL_PACKAGES` permission.
- `VpnService` establishes the VPN (`172.19.0.1/30`, `fdfe:dcba:9876::1/126`, full IPv4/IPv6 routes, DNS `172.19.0.2`, MTU 1500). The app itself also stays in the VPN, so TCP replies on the system/mixed stack can return to the TUN. Only the core's outbound sockets are passed to the service over a same-UID abstract Unix socket, and `VpnService.protect` is called on each one before it connects; transient `protect` failures retry briefly on a bounded worker pool without blocking the accept loop, and if protecting still fails the connection fails with no fallback to an unprotected dial.
- Physical network changes are tracked with separate all-physical and default-physical callbacks (using `registerBestMatchingNetworkCallback` on Android 12+. On older versions, when the default is hidden by the VPN, the app estimates it by preferring validated networks, then Ethernet, Wi-Fi and cellular in that order): `setUnderlyingNetworks` follows the active physical network and marks the VPN offline (`emptyArray()`) after a 2.5 s debounce once all physical networks disconnect. Standby network events do not trigger `/network/changed`; a genuine default physical network switch triggers it once. While the device is in Doze (`ACTION_DEVICE_IDLE_MODE_CHANGED`), `VpnCoreService` slows its supervisor log-rotation wait from 1 minute to 5 minutes and skips log rotation I/O, and on exiting Doze sends a debounced `POST /network/changed` so the core flushes stale DNS/UDP state.
- `VpnCoreService` and `App` respond to `onTrimMemory` / `onLowMemory`: `TRIM_MEMORY_UI_HIDDEN` evicts the UI app-icon `LruCache`, `TRIM_MEMORY_RUNNING_LOW` also clears `OwnerResolver`'s UID cache in `:service`, and `TRIM_MEMORY_BACKGROUND` / `TRIM_MEMORY_RUNNING_CRITICAL` clears icon, app metadata, and UID caches.
- `calibox-core -t` profile checks (`profile_check.stamp`), VPN launch-config compilation (`launch_config.stamp`), and `caliboxd` root profile preparation (`profile_prepare.stamp`) fingerprint the config, kernel binary, and GEO database `mtime:size` so unchanged configs skip redundant re-checks/prepares while any config, kernel, or GEO change (or prior failure) always forces fresh verification.
- `VpnCoreService` declares `android.net.VpnService.SUPPORTS_ALWAYS_ON=true`, persists whether the user wants VPN enabled in device-protected storage (`files/vpn/vpn-desired`), and returns `START_STICKY` while VPN is desired so the service recovers if reclaimed by the system. Manual stop, turning TUN off, VPN revocation (`onRevoke`), or the crash circuit-breaker all clear the flag so the service does not auto-restart. After a stop, turn VPN on manually to resume automatic recovery, including system Always-on starts. Opening the app in proxy-only standby preserves this choice.
- Non-root start on boot is controlled by Settings → Service → Start on boot (off by default, stored as `vpn-boot-start` in `files/profile-options.json`). A non-exported `VpnBootReceiver` handles `BOOT_COMPLETED` and `MY_PACKAGE_REPLACED` and starts VPN only when the switch is on, VPN was not manually stopped, and VPN consent is still granted.
- Android's `ProcessBuilder` closes every descriptor except stderr in the child, so `libvpnexec.so` (`daemon/src/vpn_exec.cpp`) relays: it listens on a randomly named abstract socket, accepts only same-uid connections, receives the TUN over `SCM_RIGHTS`, puts it at fd 3 and execs the core. It sets `PR_SET_PDEATHSIG`, so the core never outlives the service thread that started it.
- The foreground notification appears during startup. Overview reports the VPN as running once the core API confirms its TUN is enabled. In VPN mode, "Turn off TUN" in the notification or Quick Settings tile stops the VPN. Tapping the tile while stopped starts it again, opening the app for VPN permission if needed.
- If the core exits unexpectedly it is restarted on the same TUN after 1 second; after 5 crashes within 60 seconds it gives up and clears the desired-running flag. The reason for a failed start is written to `files/vpn/last_error` and shown on Overview and in the notification; the core's output is in `files/vpn/calibox.log`.

Stack changes, profile reloads and per-app proxy changes restart the core. The service rebuilds the VPN interface with the current per-app settings and hands over the new TUN descriptor. An automatic restart after an unexpected crash reuses the original TUN. VPN mode cannot replace the read-only core inside the APK while running, and process rules are unavailable. Start on boot works through the Settings toggle (or Android's system Always-on VPN). In root mode, online core upgrades leave the separately deployed `profile-helper` in place.

## How it works

`start.sh` writes `.enabled` and then starts `caliboxd` in the background. Running the script repeatedly is safe: only the daemon that manages to take the management socket continues starting up.

The daemon starts in this order:

1. Read `/data/adb/calibox/config.json`.
2. Create and enter its own cgroup, `/sys/fs/cgroup/caliboxd`.
3. Start calibox-core; calibox-core is tied to the daemon's lifetime with `PR_SET_PDEATHSIG`.
4. Read the panel port and secret from the top-level `external-controller` and `secret` of the Clash profile.
5. Write the panel information and notification interval to `files/panel.json` in the APK's private directory.
6. Start the notification app with `am start-foreground-service`.
7. Wait `app_start_grace_ms`, then check the app's alive socket periodically.

While running, the app's foreground service holds the abstract Unix datagram socket `dev.calibox.tsu.7f3c91.alive`. Every `watchdog_interval_ms`, `caliboxd` tries to bind the same socket: `EADDRINUSE` means the app is still there; a successful bind means the app has died, so the daemon releases the probe socket immediately and starts the app again. Other socket errors never trigger a restart.

The notification service reads `files/panel.json` when it is created or receives a start command, and does not poll the file while running. When the screen is off or the device is in Doze, the monitor thread parks on its lock (0 wakeups and 0 HTTP requests) and wakes immediately on screen-on or Doze exit. While the screen is on, it skips `/traffic` and `/connections` in standby (`tun == false`) or when notifications are disabled (syncing `/configs` every 30 s to keep the Quick Settings tile fresh); when TUN is active with visible notifications, it polls `/traffic` every `notification_refresh_interval_ms` (backing off to 6 s after consecutive idle ticks), `/connections` every 10 s (30 s when idle), and `/configs` every 30 s (plus immediately on toggle, reload, screen-on, or Doze exit), calling `NotificationManager.notify()` only when the rendered notification key actually changes. The notification has compact and expanded custom layouts showing how long TUN has been on this time, live up/down speed, connection count and traffic for this session, in light and dark themes. The duration uses Android's Chronometer, updating every second without extra API requests or file I/O. Tapping a notification button shows switching progress immediately, and the final state as soon as the core accepts the switch; turning TUN off resets the timer, which starts again the next time it is on, and periodic refreshes never overwrite the switch result with stale state. There is no `/version` request or ready handshake.

Add **calibox switch** from the Android launcher’s widget picker or Settings → Interface if the launcher supports pinning. The 2 × 1 widget shows the service state and starts or stops the currently selected run mode. VPN mode opens Android’s consent dialog if permission is needed. If HyperOS rejects pinning from Settings, allow Home screen shortcuts in calibox’s app permissions.

The APK also provides a `Calibox TUN` Quick Settings tile (`ACTIVE_TILE=true`). Once added from the system's Quick Settings editor, it turns TUN on and off directly and shows enabled, disabled, switching and service-not-running states. Discrete state changes proactively request a tile refresh via `TileService.requestListeningState()` (without refreshing on traffic or uptime ticks), and tapping the tile while the screen is locked prompts to unlock first (`unlockAndRun`).

If calibox-core exits unexpectedly while `.enabled` exists, the daemon restarts it after `core_restart_delay_ms`.

`stop.sh` first sends a shutdown command over the management socket, then deletes `.enabled` and waits a fixed 5 seconds. Whether the daemon receives the socket command, notices `.enabled` is gone or gets a termination signal, it stops calibox-core, stops the notification service with `am stopservice` (sending `SIGKILL` to the `dev.calibox.tsu:service` process if it has not released the alive socket within 2 seconds), then exits and tries to clean up its cgroup. The management UI runs in another process and is not affected. If `caliboxd`, `calibox-core` or `dev.calibox.tsu:service` still has processes after 5 seconds, the script sends them `SIGKILL`.

The management socket accepts only root clients:

```sh
/data/adb/calibox/caliboxd --status
/data/adb/calibox/caliboxd --stop
```

Normal shutdowns should use `stop.sh`, so that `.enabled` is deleted as well and the check after 5 seconds runs.

## Configuration

`config.json` supports these fields:

| Field | Default | Purpose |
| --- | ---: | --- |
| `workdir` | `/data/adb/calibox/work-dir` | calibox-core working directory |
| `binary` | `/data/adb/calibox/work-dir/calibox-core` | calibox-core executable |
| `profile` | `/data/user_de/0/dev.calibox.tsu/files/clash_profile.yaml` | Source profile, shared with the app |
| `profile_helper` | `/data/adb/calibox/profile-helper` | Bundled compiler that produces the runtime copy from the source profile |
| `dashboard_url` | `https://metacubex.github.io/metacubexd` | Panel opened from the notification |
| `watchdog_interval_ms` | `1000` | Interval of the APK socket check |
| `core_restart_delay_ms` | `1000` | Wait before restarting calibox-core after an unexpected exit |
| `app_start_grace_ms` | `3000` | Wait before the first socket check after starting the APK |
| `notification_refresh_interval_ms` | `2000` | How often the APK updates the notification |

All time fields are in milliseconds, with a maximum of 60000. The notification interval has a minimum of 500 and the others a minimum of 200; out-of-range values fall back to the default.

`external-controller` can be written as `:9090` or `127.0.0.1:9090`; if no valid port can be parsed, 9090 is used. Tapping the notification or its "Open panel" button opens the native app. The web panel opens from the globe button at the top right of Overview, from the Settings page, or from the "Web panel" shortcut when long-pressing the launcher icon. It loads `dashboard_url/?hostname=…&port=…&secret=…` in an embedded WebView, which needs the calibox-core profile to allow CORS and private network access from the `dashboard_url` origin.

## Building

Requires Python 3.12+, Go 1.27.3, CMake, Ninja, JDK 21, Android SDK Platform 35, Build Tools 36.0.0 and NDK 30.0.16248370. The first build needs network access to download dependencies. Android 8.0+ on arm64-v8a is supported. To build everything:

```sh
./build.sh
```

`build.sh` first runs `tools/prepare_payload.py`: it copies missing public templates from `payload/`, downloads and verifies the pinned source per `tools/build_core.py`, and through `tools/build_core.py` compiles in the profile compiler and the VPN socket protection Android integration. A compatible existing core and local profile are kept; an old standalone core without the Android integration is rejected. To use your own fork, run `python3 tools/build_core.py --source /path/to/calibox-core` first; the build works on a separate copy of the source and never changes the original repository. The source URL and binary digest are recorded in the APK's payload manifest; publish the matching source when releasing a custom core. GEO data is optional: it is packed when present, and otherwise the core downloads it as the profile says. A missing daemon, VPN launcher, core or template fails the packaging.

Set `ANDROID_NDK_HOME` or `ANDROID_NDK_ROOT` to use another NDK path. `daemon/build.sh` always produces `dist/caliboxd` and `dist/calibox-vpn-exec` for Android `arm64-v8a`, API 26, with the static C++ runtime, and checks the ELF architecture and Android linker. `android/build.sh` produces `dist/calibox.apk` and packs the daemon, VPN launcher, core, scripts and GEO data currently in `dist/` into it (about 35 MB), so build the native programs before the APK.

To build only the APK or run Android Lint:

```sh
./android/gradlew -p android :app:assembleDebug --no-daemon
./android/gradlew -p android :app:lintDebug --no-daemon
```

calibox-core itself still writes runtime files such as `work-dir/cache.db`. Apart from reading the initial configuration once at start, the APK only does what the notification and the calibox-core API need.

Proxy group icons are all in `res/drawable/ic_brand_*.xml`. AI brands come from [lobe-icons](https://github.com/lobehub/lobe-icons) (MIT), converted by `android/tools/svg2vd.py`. The other brands ([Simple Icons](https://simpleicons.org), CC0), general icons ([Material Design Icons](https://pictogrammers.com/library/mdi/)) and flags ([country-flag-icons](https://gitlab.com/catamphetamine/country-flag-icons), MIT) are generated by `android/tools/gen_icons.py` from pinned npm versions. To add an icon, add an entry to its `ICONS` and the keywords to `Brands.BRANDS`.

Release builds use `./build.sh release`. Signing is read only from the environment variables `CALIBOX_KEYSTORE`, `CALIBOX_STORE_PASSWORD`, `CALIBOX_KEY_ALIAS` and `CALIBOX_KEY_PASSWORD`; if any is missing the build fails, with no fallback to debug signing. The default version name comes from the repository `VERSION` file and the version code is 3; later releases set increasing versions with the Gradle properties `appVersionName` and `appVersionCode` (or the matching `ORG_GRADLE_PROJECT_*` environment variables). Existing personal installs can keep using the retained debug build; deal with signature compatibility of the existing install before switching signing identity.

`bash tests/run.sh` runs the host regression tests, covering concurrent file writes, recovery from failed profile replacement, continuous and paused logs, latency result parsing, rapid node switching, subscription request headers, download proxy parsing, download progress counting and the contrast of the accent palettes. `tools/verify_apk.py` checks the APK's required payload, architecture and digests, and rejects personal profiles, the subscription update script and cache databases. GitHub Actions builds in a clean environment, runs the regression tests and Lint, checks that a missing payload fails, and outputs the APK checksum; when triggered manually it can build a signed release with the repository secrets. Third-party licences and attributions are in `android/app/src/main/assets/licenses/` and ship with the APK.

Before building, `tools/build_core.py` runs the regression tests for profile merging and SCM_RIGHTS socket protection, covering the three TUN stacks, the switch turned off, precedence of existing rules and resolvers, protection of the original file, rejection of invalid YAML, and successful and failed descriptor passing.

Update the [Chinese technical reference](zh/technical-reference.md) when changing this document.
