# AGENTS.md — Olauncher (fork: rahulbanerjee/Olauncher)

Agent instructions for this repo. Human contributors: see `CONTRIBUTING.md`.

## Bird's-eye view first

`ARCHITECTURE.md` (≈530 lines) is the design/architecture record for this codebase.
**Do not read it whole.** Grep the headings (`^## `) or use this index and read only the
section(s) a task touches, with `read --offset/--limit`:

| Task area | Read § |
|---|---|
| Prefs, keys, persistence, `AppModel`, migrations | 4 Data model & persistence |
| App drawer, search, auto-launch, "pick an app" flow | 5 The app drawer is four screens in one |
| Home screen slots, gestures, lock, system bars | 6 Home screen rendering & gestures |
| Colours, fonts, night mode, e-ink | 7 Theming (and `res/values/styles.xml` + `values-night/`) |
| Wallpaper / daily wallpaper | 8 Wallpaper & theme coupling |
| Screen time (UsageStats) | 9 Screen time |
| Default-launcher flow, Private Space, nags | 10–12 |
| Conventions, known tech debt, "where do I change X" | 13 Conventions, 14 Warts, 15 Where do I change X |

Layout facts (single Activity, 3 fragments, one `MainViewModel`, one `SharedPreferences`
file `app.olauncher`) are in §2–3; skim those once if you've never touched the repo.

## Build & test (poppy)

- Full loop (edit on top → rsync → build on poppy → emulator → screenshot server → ask for
  Pixel port → device): `docs/workflow.md`.
- `export JAVA_HOME=/opt/android-studio/jbr` — system `java` is 8 and will fail.
  `./run-build.sh` wraps `./gradlew --no-daemon assembleDebug` with that set (git-ignored).
- SDK at `~/Android/Sdk` (`local.properties`); compileSdk 36, build-tools 36.0.0 installed.
- `./gradlew testDebugUnitTest` — only 2 test files exist (`ShortcutIdentityTest`,
  `AppSearchMatcherTest`); add tests for pure logic you write.
- Debug app id is `app.olauncher.debug` (side-by-side with the Play build). APK:
  `app/build/outputs/apk/debug/app-debug.apk`.
- Kotlin 2.1 / AGP 8.9.1 / Gradle 8.11.1; Groovy DSL + `gradle/libs.versions.toml`.
  No detekt/ktlint config — match the surrounding style (4-space indent, `when` blocks,
  extension helpers in `helper/Extensions.kt`).

## Devices (from poppy, via `~/Android/Sdk/platform-tools/adb`)

- Pixel 8a (real): serial `adb-38031JEKB00718-bPkuwR._adb-tls-connect._tcp` (wireless
  debugging over Tailscale; mDNS name survives port changes). Debug build is installed and
  was default home at time of writing — check before changing the home role on it.
- Emulator: `Pixel_8a_API_36` (Android 16), serial `emulator-5554`. A stale
  `emulator-5562` shows `offline`; never use `adb -e`.
- Headless: inspect with `adb -s <serial> exec-out screencap -p > shot.png`. A throwaway
  `python3 -m http.server 6565` in `~/src/github/olauncher-shots/` may be running to
  serve screenshots.
- **Gotchas:** always pass `adb shell -n` (or `</dev/null`) inside ssh heredocs or it eats
  the rest of the script; `pkill -f <pattern>` inside an ssh one-liner kills the ssh shell
  itself — use a `[p]attern` bracket.

## Working with settings data

- All user state is one file: `shared_prefs/app.olauncher.xml`. On the debug build:
  `adb shell run-as app.olauncher.debug cat|sh -c 'cat >' shared_prefs/app.olauncher.xml`.
  Pull from the phone, edit, push to the emulator to reproduce a config.
- Backup of the phone's 6.4.2 config: `~/src/github/olauncher-phone-backup-2026-12-26/`
  (`app.olauncher.darktheme.xml` has `APP_THEME=2` applied).
- Stored ints are raw `AppCompatDelegate.MODE_NIGHT_*` (`1`=light, `2`=dark) — see §4.1
  on the ≤6.4 enum drift before trusting an old prefs file.

## Fork conventions

- `upstream` = tanujnotes/Olauncher, `origin` = this fork (fetch HTTPS, push SSH).
  Sync with `git fetch upstream && git merge upstream/master`; resolve, rebuild, test.
- Keep changes small and documented: if you change a design decision, update the matching
  section of `ARCHITECTURE.md` in the same commit.
