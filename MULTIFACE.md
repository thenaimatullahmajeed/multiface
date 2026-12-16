# MultiFace by Naimat

MultiFace is Donut Browser with a layer of its own on top. This file lists
what that layer adds, where its code lives, and how to build it on Windows.

## What MultiFace adds (phase 1)

| Feature | Where you see it | What it does |
|---|---|---|
| Make unique | Profile → MultiFace | Asks Wayfern for a new real device. Draws again (at most 3 times) if the GPU maker is not one this PC has, or if the canvas matches another profile. Then puts the GPS in a home area 3–15 km from the proxy's city, with 6 decimals and 500–2000 m accuracy. |
| Validity checker | Profile → MultiFace | 25+ rules with a 0–100 score: OS / platform / Windows version, Chrome version vs client hints, `deviceMemory` (never above 8), CPU threads, screen size and Windows scaling, **Windows 11 taskbar (48 px, so 1080p → availHeight 1032)**, ANGLE / Direct3D 11, GPU maker vs this PC, timezone / language / GPS vs proxy exit IP, rounded or city-centre GPS, UDP through HTTP proxies, canvas seed, `webdriver`. |
| Duplicate checker | Profile → MultiFace | Finds profiles with the same canvas, the same full device, or the same GPS point. |
| Upload folder | Profile → MultiFace | Each profile gets its own folder. Right before the profile opens, MultiFace sets Chromium's `selectfile.last_directory`, so Facebook's and YouTube Studio's file picker opens straight in it. |
| Named start links | Profile → MultiFace | Links with names ("FB upload", "YT Studio") that open as tabs when the profile starts (stored as Donut's `start_urls`). |
| Test pages | Profile → MultiFace | CreepJS, BrowserLeaks WebRTC/DNS and Pixelscan open inside the profile, through its proxy. |
| Proxy paste | Proxies → New proxy, paste in any field | If Donut's parser cannot read a line, MultiFace's does: `host:port:user:pass`, `user:pass:host:port`, `user:pass@host:port`, `host:port@user:pass`, URLs with `%`-encoded passwords, passwords holding `:`, numeric usernames, space- or tab-separated, `[IPv6]`. |
| Branding | Window, tray, English texts | "MultiFace by Naimat". Own app id (`com.naimat.multiface`) and data folder (`%LOCALAPPDATA%\MultiFace`), so it never mixes with a Donut install. |
| Look | Whole app | "MultiFace Midnight" theme (navy with an electric-blue accent) is the default, new app icon and logo. Other themes stay in Settings. |
| No Donut self-update | — | A Donut release would replace MultiFace, so the app never updates itself from Donut's releases. The browsers inside it still update. |

Not changed on purpose: Donut's and Wayfern's paid limits. Editing single
fingerprint fields by hand and some automation stay behind Donut's plan, as
upstream. Make unique uses only Wayfern's free new-device generation and the
location, so it works without a plan.

Coming next: Google login and logout, Google Drive light sync, automation / MCP.

## Where the code is

```
multiface-core/          The rules, plain Rust, 60 tests (cargo test)
  src/proxy.rs           Proxy paste parser
  src/validity.rs        Validity checker and score
  src/unique.rs          Make unique plan (redraw rules, residential GPS)
  src/duplicates.rs      Duplicate checker
  src/host.rs            This PC's GPU makers (Windows) and ANGLE strings
  src/upload_folder.rs   Chromium Preferences writer
  src/store.rs           multiface.json, MultiFace's own per-profile settings
  src/geo.rs, rng.rs     Map maths, seeded random numbers
src-tauri/src/multiface.rs        Tauri commands and the launch hook
src/lib/multiface.ts              Frontend calls
src/components/multiface/         The MultiFace profile panel
```

Upstream files touched, each with a small change: `src-tauri/Cargo.toml`
(dependency), `src-tauri/src/lib.rs` (module, commands, window title),
`browser_runner.rs` (one hook line), `profile/manager.rs` (`generate_device`
made `pub(crate)`), `app_auto_updater.rs`, `app_dirs.rs`, `tray.rs`,
`tauri.conf.json`, `profile-info-dialog.tsx` (one section),
`proxy-form-dialog.tsx` (paste fallback), `en.json` (name).

## Installer

`.github/workflows/multiface-windows.yml` builds `MultiFace_<version>_x64-setup.exe`
on GitHub's Windows machines. Push a tag such as `v1.0.1` (or press "Run
workflow" in the Actions tab) and the installer appears as a build artifact.
With the `RELEASES_TOKEN` secret set, a tag also publishes it to the public
`multiface-releases` repository, which gives a direct download link.

The installer needs nothing else on the PC: it sets up Microsoft WebView2 by
itself where it is missing. The Wayfern browser engine is downloaded once on
first start, after its terms are accepted.

## Build on Windows by hand

Once: install Visual Studio Build Tools with "Desktop development with C++",
Rust from rustup.rs, Node.js 26, then restart.

```
corepack enable
pnpm install
pnpm tauri dev        :: run while developing
pnpm tauri build      :: installer in src-tauri\target\release\bundle\
```

Tests:

```
cd multiface-core && cargo test
```

## Benchmark mode + Autopilot Test Feed (v1.1)

- Test feed (public): https://thenaimatullahmajeed.github.io/multiface-releases/feed/ — YouTube-style, Facebook-style or mixed; seed = same steps in every browser; synthetic ffmpeg clips only.
- Profile → MultiFace tab → **Benchmark**: open the feed in the profile, copy the same link for ixBrowser, Start measuring (this profile and/or any app by process name), live CPU/RAM graph, Stop → summary, "profiles that fit", Copy report / CSV. Runs are saved under `<app data>/benchmarks/`.
- Code: `multiface-core/src/bench.rs` (math, tested), `src-tauri/src/multiface_bench.rs` (sampler), `src/components/multiface/benchmark-panel.tsx` (UI).

## Google Drive sync (v1.2)

Account → **Google Drive** tab: connect Google (your own OAuth "Desktop app" client, `drive.appfolder` scope), set a backup password (same on every PC), turn sync on. Donut's own sync engine then syncs every profile — logins, cookies, bookmarks, history, proxies, groups, extensions, settings — through a sync server that runs inside the app (`donut-sync` library on 127.0.0.1) and stores encrypted objects with `rclone serve s3` (rclone crypt) in the app-only Drive folder. rclone is downloaded from rclone.org on first use and checked against SHA256SUMS. A profile runs on one PC at a time (Donut's lease).

Code: `multiface-core/src/drive.rs`, `src-tauri/src/multiface_drive.rs`, `src/components/multiface/drive-sync-panel.tsx`.

## Repost core (v1.2, panel comes next)

`multiface-core/src/repost.rs`: day's pick rules (Recent default, Recent hits, All-time, Hidden gems, Mix, fallback), caption → title/file name, per-account folders, metadata cleaner arguments and the upload checker.

## v1.3

- Repost: per-profile settings, Groq keys (+ with rotation), fetch from Instagram/TikTok with the profile's own login and proxy, download, metadata cleaner + checker (ffmpeg from gyan.dev, checksum-verified), queue with drag-out, YT/FB ticks, copy buttons. Code: `src-tauri/src/multiface_repost.rs`, `src/components/multiface/repost-panel.tsx`.
- Side panel window beside the browser on YouTube Studio / Meta Business Suite (window title), plus "Open side panel" by hand. Code: `src-tauri/src/multiface_windows.rs`, `src/components/multiface/repost-side-panel.tsx`.
- Taskbar: each profile its own taskbar group, initials icon, name in the title. Code: `multiface-core/src/icon.rs`, `src-tauri/src/multiface_win.rs`.
- Auto-scroll for any page (mouse wheel, Esc stops) and the test feed served by the app on 127.0.0.1. Code: `src-tauri/src/multiface_feed.rs`.

## v2.0

- **Sign in with Google** (Account → Google backup): one click, built-in OAuth client from the GitHub secrets `MULTIFACE_GOOGLE_CLIENT_ID` / `MULTIFACE_GOOGLE_CLIENT_SECRET` (scopes: openid, email, drive.appfolder — all non-sensitive). Each user's data goes to their own Drive; the encryption key is created once and kept in the user's app-only Drive folder, so no backup password.
- **MultiFace extension** per profile (`src-tauri/src/multiface_ext.rs`, `src-tauri/assets/ext/`): Repost panel inside YouTube Studio / Facebook reel composer — the next ready video is inserted by itself with title and description (YouTube: "not made for kids", Public preselected); the person clicks Publish. Toolbar button: Auto-scroll for any page. No web-accessible resources; closed shadow root; own copy and token per profile.
- Videos for all Repost profiles are prepared in the background when the app starts and each new day.
- Removed: the separate side-panel window, the drag plugin and the window-title rewriting that could freeze browser windows. Taskbar: initials icon + own group, set once per window with time-limited calls (Wayfern already shows the profile name in the title).
