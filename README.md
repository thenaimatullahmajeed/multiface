# MultiFace

One Android app for an office team and its clients. Every office has one closed
browser profile with its own sign-ins, proxy, clock and language. A new video of
the office's own Instagram or TikTok is fetched once, cleaned of its metadata and
posted to Facebook, YouTube and TikTok, one after the other. Several offices work
at the same time, also with the screen off.

- `src/` the app. `Web`, `Rooms`, `Worker` and `Browse` run in the process `:web`
  around GeckoView; `Rounds` and `Day` decide what is posted when.
- `assets/web/` the engine's part: `parent.js` gives each office its own way out,
  `fb.js`, `yt.js` and `tt.js` fill in the sites' upload pages.
- `gradle assembleArmRelease -Pgecko=<GeckoView version>` builds it.
- `test/core.sh` links, captions, day plan, metadata cleaner.
- `test/rooms.py` two proxies at once, nothing gets out beside them.
- `test/inside.py` the whole way with three offices, a kill, a restart, a backup.
- `test/phone.py` downloads, and offices that still post through apps of their own.
