# Olauncher — Architecture & Design Notes

A bird's-eye view of the codebase for contributors and fork maintainers. Covers what the
app is, how it's put together, why it's put together that way, and where to go to change
something. Written against upstream `master` at **v6.11.5** (versionCode 117), Dec 2026.

> Upstream has no design document of its own; this file reconstructs intent from the code,
> commit history (≈1,050 commits since July 2020, almost all by one author) and issue
> numbers referenced in comments. Where a reason is inferred rather than stated, it says so.

---

## 1. What Olauncher is

A text-only Android home-screen replacement. No icons, no widgets, no pages. One screen
with a clock/date line, up to eight named app shortcuts, and four edge-swipe gestures.
Swipe up opens a searchable, auto-launching app list; long-press opens settings. The
product thesis — "minimal AF, reduce screen time" — drives nearly every architectural
choice: there is very little state, almost no graphics, and no data model beyond a flat
list of installed apps.

**Facts at a glance**

| | |
|---|---|
| Size | ~6,100 lines of Kotlin in 31 files, single `app` module |
| UI | Classic Views + ViewBinding, Fragments + Navigation graph, `AppCompatActivity` |
| Pattern | Single-Activity, MVVM-lite (one `AndroidViewModel`, LiveData, no DI, no Repository layer) |
| Persistence | **One** `SharedPreferences` file (`app.olauncher`); no Room/SQLite of its own |
| Build | Groovy DSL + version catalog, AGP 8.9.1, Kotlin 2.1.20, Gradle 8.11.1, compileSdk 36, minSdk 24, Java 17 target |
| Tests | 2 JVM unit-test files (`ShortcutIdentityTest`, `AppSearchMatcherTest`); no instrumented tests |
| App id | `app.olauncher`; debug builds add `.debug` suffix so they install side-by-side with the store build |

---

## 2. Module map

```
app/src/main/java/app/olauncher/
├── MainActivity.kt            Activity shell: theme, night mode, nav host, lifecycle, nag messages
├── MainViewModel.kt           The one ViewModel: app list, slot writes, launching, private space, screen time
│
├── data/
│   ├── Prefs.kt               Typed wrapper over the single SharedPreferences file (646 lines, mostly 8× copy-paste)
│   ├── Constants.kt           Pref key strings, FLAG_* selectors, dialog enum, URLs, defaults
│   ├── AppModel.kt            sealed class: App | PinnedShortcut | PrivateSpaceHeader
│   ├── ShortcutIdentity.kt    Stable string id for a (package, shortcutId, user) triple
│   └── DrawerCharacterModel.kt Small UI helper for the drawer's alphabet scroller
│
├── ui/
│   ├── HomeFragment.kt        The home screen: 8 TextViews, clock/date, gestures
│   ├── AppDrawerFragment.kt   Searchable list; also the "pick an app" UI and "hidden apps" UI
│   ├── AppDrawerAdapter.kt    ListAdapter + Filter; auto-launch logic; per-row long-press menu
│   ├── SettingsFragment.kt    All settings as a flat list of rows with popup menus / dialogs
│   └── BaseFragment.kt        Zero-length animators on e-ink / "animations off"
│
├── helper/
│   ├── Utils.kt               Top-level functions: app enumeration, launching, wallpaper, intents (672 lines)
│   ├── Extensions.kt          Kotlin extension functions (keyboard, status bar, e-ink detection, time math)
│   ├── Dialogs.kt             OlDialog (custom in/out anim + blur), popup menu helper
│   ├── WindowBlur.kt          Cross-window blur behind dialogs on Android 12+
│   ├── WallpaperWorker.kt     WorkManager CoroutineWorker for the daily wallpaper
│   ├── MyAccessibilityService.kt  Double-tap-to-lock on Android 9+
│   ├── FakeHomeActivity.kt    Disabled-by-default HOME activity used to force the launcher chooser
│   ├── PinItemActivity.kt     Handles the system "pin shortcut" request
│   ├── AppSearchMatcher.kt    Diacritic- and separator-insensitive matching
│   ├── AppFilterHelper.kt     Tiny callback interface used by the adapter
│   ├── AppUsageStats.kt       DTOs for the screen-time feature
│   └── usageStats/            Screen-time computation ported from usageDirect (see §9)
│
└── listener/
    ├── OnSwipeTouchListener.kt    Whole-screen gesture detector (fling, long-press, double/triple tap)
    ├── ViewSwipeTouchListener.kt  Same, for individual app TextViews
    └── DeviceAdmin.kt             DeviceAdminReceiver; only policy is force-lock (Android <9)
```

Resources worth knowing: `res/navigation/nav_graph.xml` (3 destinations),
`res/values/styles.xml` + `res/values-night/styles.xml` (light/dark palettes via custom
attrs), `res/layout-land/` (tablet/landscape variants), `res/xml/policies.xml`
(`<force-lock/>` only), `res/xml/accessibility_service_config.xml`.

---

## 3. Runtime architecture

### 3.1 One Activity, three Fragments, one ViewModel

```
                 ┌──────────────────────────────────────────────┐
                 │ MainActivity (singleTask, HOME, not in recents)│
                 │  • applies prefs.appTheme via AppCompatDelegate│
                 │  • NavHostFragment ────────────────┐          │
                 │  • LauncherApps.Callback → refresh  │          │
                 │  • nag-message state machine (§7)   │          │
                 └───────────────┬──────────────────────┼──────────┘
                                 │ owns                 │ navigates
                 ┌───────────────▼──────────────┐  ┌────▼─────────────────────────┐
                 │ MainViewModel (activity-scoped)│  │ nav_graph.xml                │
                 │  appList / hiddenApps  LiveData│  │  mainFragment (Home)         │
                 │  privateSpace*         LiveData│  │   ├─► appListFragment (Drawer)│
                 │  refreshHome, showDialog, …    │  │   ├─► settingsFragment       │
                 │  selectedApp(app, FLAG)        │  │  appListFragment ─► settings │
                 └───────────┬───────────────────┘  └──────────────────────────────┘
                             │ reads/writes
                 ┌───────────▼───────────────┐
                 │ Prefs  ──► SharedPreferences("app.olauncher")
                 └───────────────────────────┘
```

Every screen gets the same activity-scoped `MainViewModel` (`ViewModelProvider(this)` in
Home/MainActivity, `by activityViewModels()` in the drawer). There is exactly one source of
truth for "what's installed" (`appList`) and for "what's in each slot" (the prefs file).
Fragments observe LiveData and re-read `Prefs` directly — `Prefs(context)` is cheap because
`SharedPreferences` is cached per file by the framework, so it is instantiated freely
(MainActivity, ViewModel, each Fragment, Utils, the accessibility service, the worker).

Manifest details that matter for a launcher (`AndroidManifest.xml`):
- `launchMode="singleTask"`, `taskAffinity=""`, `excludeFromRecents="true"` — the launcher
  must never appear as a task and must survive having other apps launched from it.
- `configChanges="uiMode"` — night-mode flips are handled in `onConfigurationChanged`
  rather than by recreation, so the daily-wallpaper logic can run first.
- `windowSoftInputMode="stateAlwaysHidden"` — the keyboard is a drawer-only thing.
- `QUERY_ALL_PACKAGES` — needed to enumerate every launchable activity (Play Store policy
  exemption for launchers). `PACKAGE_USAGE_STATS` for screen time, `ACCESS_HIDDEN_PROFILES`
  for Private Space, `EXPAND_STATUS_BAR` for swipe-down, `SET_WALLPAPER` + `INTERNET` for
  the daily wallpaper.

### 3.2 Cold start → home screen

1. `MainActivity.onCreate`: construct `Prefs`, force light theme on e-ink, apply
   `prefs.appTheme` with `AppCompatDelegate.setDefaultNightMode`, apply overlays
   (`BoldFontOverlay`, `NoAnimationOverlay`), inflate `ActivityMainBinding`, set up the
   `NavController` and the ViewModel.
2. Font scaling is done the hard way in `attachBaseContext`: a `Configuration` override
   with `fontScale = prefs.textSizeScale` so the whole UI (not just Olauncher's own text
   styles) scales. `textSizeScale` is the only pref with **no setter** — it's written via
   `prefs.edit` inside `SettingsFragment.applyTextSizeScale()`.
3. First run (`prefs.firstOpen`): record `firstOpenTime`, pick a default clock app, and
   fire `resetLauncherLiveData` → prompt the user to make Olauncher the default home.
4. `viewModel.getAppList()` enumerates apps on `Dispatchers.IO` and posts `appList`.
5. `HomeFragment.onResume` → `populateHomeScreen(false)`: fill clock/date/battery, the
   screen-time line (if permission granted), then slots 1..`homeAppsNum`.

### 3.3 Back, Home, and leaving the app

The launcher's "back" never exits: `OnBackPressedCallback` pops the nav stack unless
already at `mainFragment`. `MainActivity.onStop`, `onUserLeaveHint` and `onNewIntent` all
call `backToHomeScreen()` which dismisses any dialog and pops to `mainFragment`, so
returning to the launcher (via Home, recents, or a notification) always lands on the home
screen, never mid-drawer. The Private Space lock/unlock flow is exempted via
`viewModel.isPrivateSpaceToggling` because the auth sheet would otherwise be dismissed.

---

## 4. Data model & persistence

### 4.1 One flat preferences file

`Prefs.kt` wraps `getSharedPreferences("app.olauncher", 0)`. There is no database, no
entities, no serialization layer — every value is a Boolean/Int/Long/Float/String or a
`Set<String>` under a `CONSTANT_CASE` key. This is deliberate and fits the product: the
entire user state is ~60 keys, it is trivially backed up by Android auto-backup
(`allowBackup="true"`, backup rules are the untouched template — nothing is excluded),
and it can be inspected/edited with `adb` on a debuggable build (`run-as app.olauncher.debug`).

Key families:

| Family | Keys | Notes |
|---|---|---|
| Home slots ×9 | `APP_NAME_n`, `APP_PACKAGE_n`, `APP_ACTIVITY_CLASS_NAME_n`, `APP_USER_n`, `IS_SHORTCUT_n`, `SHORTCUT_ID_n` | `n` ∈ 1..9. A slot is *empty* iff `APP_NAME_n == ""`. |
| Swipes | same six, with `_SWIPE_LEFT` / `_SWIPE_RIGHT` suffix | `SWIPE_LEFT_ENABLED`, `SWIPE_RIGHT_ENABLED` toggles |
| Click targets | `CLOCK_APP_*`, `CALENDAR_APP_*`, `SCREEN_TIME_APP_*` (package, user, class) | blank ⇒ built-in fallback (alarm app / calendar intent / Digital Wellbeing) |
| Appearance | `APP_THEME`, `HOME_ALIGNMENT`, `HOME_BOTTOM_ALIGNMENT`, `APP_LABEL_ALIGNMENT`, `STATUS_BAR`, `DATE_TIME_VISIBILITY`, `TEXT_SIZE_SCALE`, `BOLD_FONT`, `HOME_APPS_NUM` | |
| Wallpaper | `DAILY_WALLPAPER`, `DAILY_WALLPAPER_URL` (last applied, used as a cache key) | |
| Hidden apps | `HIDDEN_APPS: Set<String>` of `"<packageName>|<UserHandle>"`, `HIDDEN_APPS_UPDATED` (migration flag) | |
| Renames | key = package name for apps, `shortcutIdentity(...)` for shortcuts, value = label | See `getAppRenameLabel` |
| Lock | `LOCK_MODE` | Set true by the accessibility service on connect; by `SettingsFragment` when admin is granted |
| Nags | `USER_STATE`, `FIRST_OPEN*`, `*_CLICKED`, `*_SHOWN*`, `SHARE_SHOWN_TIME`, `SHOWN_ON_DAY_OF_YEAR` | §7 |
| Housekeeping | `LAUNCHER_RECREATE_TIMESTAMP`, `SCREEN_TIME_LAST_UPDATED`, `HIDE_SET_DEFAULT_LAUNCHER`, `PRO_MESSAGE_SHOWN` | |

**Design decision: `UserHandle` is persisted as `UserHandle.toString()`** (`"UserHandle{0}"`).
`getUserHandleFromString()` then walks `UserManager.userProfiles` and compares `toString()`
values, falling back to the current user. It is not a stable identifier across reboots in
general, but in practice the profile order is stable, and it's the only serialization
Android offers without reflection. This is what makes work-profile / clone-profile apps
work in slots and in hidden apps.

**Design decision: no migration framework, only forward-compatible reads.** Defaults are
baked into getters, so a key added in a newer version simply falls back. There is exactly
one explicit migration, `upgradeHiddenApps()` (pre-multi-user entries lacked the
`|UserHandle` suffix), guarded by `HIDDEN_APPS_UPDATED`. The flip side is that **enum
values are assumed stable**, and they haven't always been: `APP_THEME` stores raw
`AppCompatDelegate.MODE_NIGHT_*` ints, and versions ≤ 6.4.x wrote `1` where the user saw
"Dark", while `MODE_NIGHT_NO == 1` is *Light* today. Users upgrading from old builds land
in the wrong theme. (Open issue; a one-shot remap on first launch after upgrade would fix it.)

### 4.2 `AppModel`

```kotlin
sealed class AppModel : Comparable<AppModel> {
    data class App(label, collationKey, package, activityClassName?, isNew, user)
    data class PinnedShortcut(label, collationKey, package, shortcutId, isNew, user) { identity }
    data class PrivateSpaceHeader(isLocked, user)
}
```
A sealed class rather than a nullable `shortcutId` on one data class, because the three
kinds behave differently *everywhere*: in the drawer (header row has its own view type),
in the adapter's `DiffUtil` (shortcuts compare by `identity`, apps by package+user), in
launch (`startShortcut` vs `startMainActivity`), in hide (shortcuts can't be hidden), and
in rename (shortcuts key on `identity`). `key: CollationKey?` is precomputed for locale-aware
sorting (`Collator`), falling back to case-insensitive label compare when null.

`shortcutIdentity()` builds a length-prefixed string (`"shortcut:12:com.foo3:bar14:UserHandle{0}"`)
so that (package, id, user) triples can't collide on delimiter characters.

---

## 5. The app drawer is four screens in one

`AppDrawerFragment` + `AppDrawerAdapter` serve every list-shaped task, selected by an
integer **`flag`** carried in the nav arguments (`Constants.Key.FLAG`, `Key.RENAME`):

| `flag` | Entered from | Click does | Row long-press menu |
|---|---|---|---|
| `FLAG_LAUNCH_APP` (100) | swipe up | launch app/shortcut, pop back to home | App info · Hide · Uninstall / delete shortcut · Rename · (Private Space: lock, settings) |
| `FLAG_HIDDEN_APPS` (101) | Settings → Hidden apps | launch; rows are the hidden set | App info · Unhide |
| `FLAG_SET_HOME_APP_1..9` (1–9), `FLAG_SET_SWIPE_*` (11, 12), `FLAG_SET_CLOCK/CALENDAR/SCREEN_TIME_APP` (13–15) | long-press a slot / Settings → swipe apps | `viewModel.selectedApp(app, flag)` writes the slot, `refreshHome`, close drawer | (rename UI shown only for home slots when `RENAME` arg is true) |

This is the central **"app picker round-trip"**:

```
HomeFragment.onLongClick(homeAppN)                     SettingsFragment.showAppListIfEnabled(flag)
  └─ showAppList(FLAG_SET_HOME_APP_N, rename = true)     └─ navigate(appListFragment, flag)
       navigate(appListFragment, bundle{FLAG, RENAME})
            │
            ▼
AppDrawerFragment  reads flag from arguments; sets hint "Please select an app"
AppDrawerAdapter   click → viewModel.selectedApp(appModel, flag)
            │
            ▼
MainViewModel.selectedApp → saveHomeApp(app, N)  writes the six keys → refreshHome(false)
AppDrawerFragment.appClickListener → closeDrawer()   // popBackStack(appListFragment, inclusive)
            │
            ▼
HomeFragment observes refreshHome → populateHomeScreen()
```

The same fragment is reused because the UI is identical (search box + list); only the
side-effect of a click differs. Cost: `flag` leaks into the adapter (`appHide.text`,
`appRename.isVisible` depend on it) and into the fragment (`initViews`, `initObservers`,
`initClickListeners` all branch on it).

### 5.1 Search behaviour (small, but carefully tuned)

- `SearchView.OnQueryTextListener` → `adapter.filter.filter(text)`.
- Matching: `appLabelMatches()` — plain case-insensitive substring, **or** match after
  NFD-normalising, stripping diacritics and separators (`"cafe"` → `"Café"`, `"googlemaps"`
  → `"Google Maps"`).
- **Auto-launch**: when exactly one result remains, it is launched immediately
  (`AppDrawerAdapter.autoLaunch`). Suppressed when: the query starts with a space
  (user wants to browse), the IME is composing CJK text (`isSearchComposing` + a cached
  `isCjkKeyboard()` check, so typing pinyin doesn't fire on the first Latin letter), the
  flag isn't `FLAG_LAUNCH_APP`, the only item is the Private Space header, or the same query
  already auto-launched (list refreshes re-run the filter; `autoLaunchedQuery` prevents a
  double fire).
- Submit: `"!query"` → DuckDuckGo (`URL_DUCK_SEARCH`); zero results → default web search;
  otherwise launch the first row.
- Keyboard: `autoShowKeyboard` pref (default on, one-time explanatory dialog). Scrolling
  hides it; returning to the top shows it again.
- Overscroll past the top closes the drawer (`LinearLayoutManager.scrollVerticallyBy`
  hook), and then runs `checkForMessages` (§7). `closeDrawer()` pops *only* the drawer
  (`popBackStack(R.id.appListFragment, true)`) because a late overscroll frame with a plain
  `popBackStack()` could pop the home screen too (#766).

---

## 6. Home screen rendering & gestures

### 6.1 Fixed nine slots

`fragment_home.xml` (and `layout-land/`) has exactly nine `TextView`s (`homeApp1..9`).
Upstream has eight; the fork added the ninth mechanically (same copy-paste pattern, wart #1) —
see `docs/adding-slot-9.md`. `populateHomeScreen()`
shows them one at a time with early `return`s at each `homeAppsNum` boundary. For each slot
`setHomeAppText()` validates that the target still exists — `isPackageInstalled()` for apps,
a `LauncherApps.getShortcuts(FLAG_MATCH_PINNED)` lookup for shortcuts — and **blanks the
slot's name and package in prefs if it doesn't**. Stale slots therefore self-clean on the
next home render rather than showing dead entries. (This is also why a slot whose app is
missing on a fresh emulator shows the empty placeholder "App".)

Alignment is applied by setting `gravity` on the container and on all eight labels, from
`HOME_ALIGNMENT` (horizontal) and `HOME_BOTTOM_ALIGNMENT` (vertical: center vs bottom).

**Fork change — thumb-arc fan.** `homeAppsLayout` is a `ui/view/FanLayout` (a
`LinearLayout` subclass) in both `layout/` and `layout-land/`. After the normal layout
pass it sorts the visible labels by rendered width (longest → 90°, shortest → 180°) and
translates/rotates each onto a ray from a pivot near the lower-right corner, so a right
thumb sweeps one arc to reach every item. Labels read *toward* the pivot; the thumb-side
end of each sits on the arc (`fan_radius`). Knobs are dimens/integers
(`fan_radius`, `fan_pivot_inset_right/bottom`, `fan_start/end_angle`). The container's
`gravity` is now irrelevant for the shortcuts (`HOME_ALIGNMENT` still moves the clock).
Everything else about the slots — ids, tags, listeners, `populateHomeScreen()` — is
unchanged. Rationale, numbers and the alternatives rejected by geometry:
[`docs/fan-layout.md`](docs/fan-layout.md).

### 6.2 Gestures

Two nearly identical touch listeners, one for the root layout (`OnSwipeTouchListener`) and
one per app label (`ViewSwipeTouchListener`, which forwards taps/long-presses back to the
`OnClickListener`s so d-pad/keyboard and touch both work). Fling thresholds are hard-coded
(100 px distance, 100 px/s velocity).

| Gesture | Home root | On an app label |
|---|---|---|
| Swipe up | open drawer (`FLAG_LAUNCH_APP`) | same |
| Swipe down | expand notification drawer (`EXPAND_STATUS_BAR`) | same |
| Swipe left | `SWIPE_LEFT` app, fallback **camera** | same |
| Swipe right | `SWIPE_RIGHT` app, fallback **dialer** | same |
| Long press | open Settings | assign this slot (`FLAG_SET_HOME_APP_n`, rename allowed) |
| Double tap | lock screen (if `LOCK_MODE`) | — |
| Single tap | `checkForMessages()` (nag engine tick) | launch app |
| Long press on clock / date / screen-time | reassign that click target (clears it first so the fallback applies until a new app is chosen) | |

### 6.3 Double-tap-to-lock — two mechanisms

- **Android 9+ (API 28)**: `MyAccessibilityService` listens only for `typeViewClicked`
  events whose source is a `FrameLayout` with `contentDescription == "lock_layout_description"`
  (an invisible full-screen view in the home layout), and calls
  `performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)`. It runs in a separate process
  (`android:process=":serviceProcess"`) and sets `prefs.lockModeOn = true` on connect.
  The service config restricts `packageNames` to Olauncher itself, so it receives no events
  from other apps — this is what keeps it within Play's accessibility-policy rules.
- **Android 8 and below**: `DeviceAdmin` with a single `<force-lock/>` policy;
  `DevicePolicyManager.lockNow()`.

### 6.4 Window & system bars

Edge-to-edge via `FLAG_LAYOUT_NO_LIMITS`, transparent status/navigation bars, cutout mode
`shortEdges`. `STATUS_BAR` pref toggles the status bar through `WindowInsetsController`
(R+) or `systemUiVisibility` (older). When the status bar is hidden the date line appends
the battery percentage (`"Sat, 26 Dec, 67%"`), because there's nowhere else to see it.

---

## 7. Theming

- **Palette via custom theme attributes**, not hard-coded colours: `?attr/primaryColor`,
  `primaryTextShadowColor`, `primaryColorTrans50/80`, `primaryColorInverse*`,
  `primaryShadeColor`, `dialogShadeColor`, `mainFontFamily`. `values/styles.xml` defines
  them for light (`primaryColor = black`), `values-night/styles.xml` for dark
  (`primaryColor = white`). Layouts reference only the attrs, so there is exactly one place
  to change each palette. Text styles (`TextDefault` → `TextLarge/Medium/Small/…`) set
  `textColor` to a selector (`drawable/text_colors_default.xml`) so pressed/selected states
  dim via `primaryColorTrans80`.
- **Night mode** is AppCompat's: `prefs.appTheme` ∈ `{MODE_NIGHT_YES=2, MODE_NIGHT_NO=1,
  MODE_NIGHT_FOLLOW_SYSTEM=-1}` (system option is offered only via a long-press menu).
  Applied in `onCreate`, `onConfigurationChanged`, and after settings changes (`recreate()`).
- **Overlays** applied with `theme.applyStyle`: `BoldFontOverlay` (swaps `mainFontFamily`
  to `sans-serif`), `NoAnimationOverlay` (no popup/dialog animations) when on an e-ink
  display or when the system's animator duration is 0. `BaseFragment` returns a zero-length
  animator in the same situations. E-ink detection (`Extensions.isEinkDisplay`) checks
  refresh rate, Onyx device names and a model list.
- **Self-healing theme**: on every `onStart`, `checkTheme()` waits 200 ms and compares
  `?attr/primaryColor` to the expected black/white; on mismatch (OEM ROMs occasionally
  override the theme after `recreate()`) it `recreate()`s again, rate-limited to once a
  minute to avoid loops (#734). Independently, the activity is recreated every 4 hours
  (`LAUNCHER_RECREATE_TIMESTAMP`) and `cacheDir` is wiped — a pragmatic "restart the
  launcher periodically" hack inherited from early versions.

---

## 8. Wallpaper & theme coupling

The wallpaper is the **system** wallpaper (`WallpaperManager.setBitmap(..., FLAG_SYSTEM)`
and `FLAG_LOCK`) — Olauncher has no wallpaper view of its own. Two modes:

- **Daily wallpaper off** (default): the launcher draws over whatever the user has. When the
  theme is changed, a dialog offers to set a plain black/white wallpaper to match, or keep
  the current one ("keep current" = apply theme, leave wallpaper). This exists because
  white text on a user-chosen white wallpaper is unreadable.
- **Daily wallpaper on**: `WallpaperWorker` (WorkManager, unique periodic work every 4 h,
  network-required, linear backoff) fetches a JSON index from a GitHub gist
  (`URL_WALLPAPERS`), keyed by `"<dayOfMonth>_<month>"` for the first ten days after install
  (a curated onboarding sequence) and `"<month>_<day>"` afterwards, picks the `light` or
  `dark` entry by theme, downloads it, centre-crops to screen size and sets it.
  `DAILY_WALLPAPER_URL` caches the last applied URL so the worker is idempotent. Failure
  falls back to a hard-coded Unsplash URL per type.

Coupling rules (spread across `MainActivity`, `HomeFragment`, `SettingsFragment`,
`WallpaperWorker`): switching theme with daily wallpaper on immediately sets a plain
  wallpaper of the new tone and re-enqueues the worker; `onConfigurationChanged` with
  follow-system does the same; and if Olauncher is **not** the default launcher, daily
  wallpaper is force-disabled in dark mode and `homeBottomAlignment` is reset — a guard so
  a launcher the user is merely trying out doesn't repaint their phone black.

---

## 9. Screen time (UsageStats)

`helper/usageStats/` is a port of the event-log wrapper from **usageDirect** (Fynn
Godau, Codeberg; see the wiki link in `UnmatchedCloseEventGuardian`). `EventLogWrapper`
turns the `UsageEvents` stream (MOVE_TO_FOREGROUND / MOVE_TO_BACKGROUND / ACTIVITY_*
events) into per-component foreground intervals, with explicit handling of the documented
edge cases: duplicate opens, unmatched closes (validated by `UnmatchedCloseEventGuardian`,
which scans back up to 24 h for the matching open), events still open at query end, and
overlapping intervals (`mergeOverlappingIntervals`). `MainViewModel.getTodaysScreenTime()`
runs this on `Dispatchers.IO` (a full day of events is slow), throttled to once a minute
by `SCREEN_TIME_LAST_UPDATED`, and publishes a human-readable string to `screenTimeValue`.
Tapping it opens Digital Wellbeing (Google or Samsung package), or a user-assigned app.

Only the "today total" path is used by the UI; the by-day / incremental APIs in the wrapper
are kept for completeness.

---

## 10. Becoming (and staying) the default launcher

- `isOlauncherDefault()` resolves `MAIN`+`HOME` and compares package names.
- **Android 10+**: `RoleManager.createRequestRoleIntent(ROLE_HOME)` via
  `showLauncherSelector()` (activity result in `MainActivity`).
- **Any version**: `resetDefaultLauncher()` temporarily enables `FakeHomeActivity` (a
  disabled-by-default, exported=false HOME activity), fires a `HOME` intent so the system
  shows the chooser, then disables it again. `resetLauncherViaFakeActivity()` additionally
  opens the Default Apps settings page if the resolved default is still a third-party
  package (i.e. the user dismissed the chooser).
- The home screen shows a "set as default launcher" row until `isOlauncherDefault` or the
  user long-presses it away (`HIDE_SET_DEFAULT_LAUNCHER`).

---

## 11. Private Space (Android 15+)

Profiles are enumerated via `UserManager.userProfiles`; `isPrivateSpaceProfile()` detects
the Private Space profile so it can be excluded from the normal enumeration. In the drawer
(`FLAG_LAUNCH_APP` only) a `PrivateSpaceHeader` row is appended: locked → tapping requests
quiet-mode off (`UserManager.requestQuietModeEnabled`), which triggers system auth;
unlocked → its apps follow the header. `MainActivity` registers for
`ACTION_PROFILE_AVAILABLE/UNAVAILABLE` (API 35+) and refreshes; `isPrivateSpaceToggling`
suppresses `backToHomeScreen()` meanwhile (§3.3). Header long-press opens
`android.settings.PRIVATE_SPACE_SETTINGS`.

---

##  12. The nag engine ("check for messages")

A small, persistent state machine whose job is to show, at most, one gentle prompt per
session, at the right moment in the user's lifetime: enable daily wallpaper → review →
rate → share → (Pro upsell). `USER_STATE` walks `START → WALLPAPER → REVIEW → RATE → SHARE`
with time gates (10 min, 1 h, 7 days, 14 days + 70-day repeat) and only when Olauncher is
the default launcher. It's ticked from innocuous moments (tap on home, closing the drawer,
`onResume`) via the `SingleLiveEvent checkForMessages`, and emits `showDialog` events that
`MainActivity.initObservers` renders with `showMessage(...)`. New-Year wishes keyed on day
of year live here too. All of it is skippable and nothing blocks on it.

---

## 13. Conventions & idioms

- **Events**: `SingleLiveEvent<T>` (the classic Google sample) for one-shot dialog/nav
  triggers so rotation doesn't replay them; plain `MutableLiveData` for state.
- **I/O off the main thread**: app enumeration, bitmap download/crop, and usage stats run
  under `withContext(Dispatchers.IO)` from `viewModelScope`; UI code posts results.
- **Launching apps always through `LauncherApps`** (`startMainActivity(component, user, …)`,
  `startShortcut`) rather than `Intent`/`PackageManager`, because that's the only API that
  can start activities in another profile and for shortcuts. `launchApp()` re-validates the
  stored activity class against `getActivityList()` and, if the app's launcher activity was
  renamed in an update, picks the last activity and **writes the fix back** through
  `Prefs.updateAppActivityClassName()` for every slot referencing that package.
- **Errors are swallowed with a toast** (`try/catch` → `showToast(R.string.unable_to_open_app)`);
  there is no logging/crash reporting. `printStackTrace()` is the diagnostic ceiling.
- **Per-row actions** in the drawer come from one `createDialog`/popup helper (`Dialogs.kt`)
  with custom enter/exit anims and, on Android 12+, `WindowBlur` cross-window blur.
- **Strings** for the accessibility service config and `settingsActivity` attribute are
  stale placeholders (`com.example.android…`) — harmless, never used.
- The accessibility config hard-codes `packageNames="app.olauncher.debug, app.olauncher"`
  so the debug and release builds share the same XML.

---

## 14. Known warts & tech debt (fork-maintainer's list)

1. **8× copy-paste** for slots in `Prefs.kt` (~350 lines), `MainViewModel.saveHomeApp()`
   (~130 lines), `HomeFragment` (alignment, visibility, listeners, long-press), and
   `SettingsFragment.initClickListeners` (rename). A `Slot` data class with a list accessor
   would remove roughly 600 lines. Nothing depends on the key *names* except the prefs file,
   so a refactor can keep the on-disk format.
2. **Enum drift in stored ints** (`APP_THEME`, §4.1). Consider storing names or adding a
   versioned migration.
3. **`flag`-driven drawer** couples fragment, adapter and view-holder to a magic int; a
   sealed `DrawerMode` would make illegal states unrepresentable.
4. **Deprecated `onActivityResult`** path for role/admin results; no Activity Result API.
5. **No tests** for anything but two pure functions; the gesture, filter, auto-launch, and
   `EventLogWrapper` logic are unit-testable but untested.
6. **Periodic 4-hourly `recreate()`** and `cacheDir` wipe is a blunt instrument.
7. `prefs` is instantiated in ~10 places and written from fragments, the ViewModel, the
   accessibility service and the worker; there's no single writer. Fine at this size, but
   it means "who changed this pref?" has many answers.
8. Daily-wallpaper source is a hard-coded gist; the JSON shape is implicit in code.
9. Two near-duplicate swipe listeners.

---

## 15. "Where do I change X?"

| I want to… | Go to |
|---|---|
| Add / change a home-screen gesture | `HomeFragment.getSwipeGestureListener()` / `getViewSwipeTouchListener()`; thresholds in `listener/*SwipeTouchListener.kt` |
| Change how many slots or add a 10th | `fragment_home.xml` + `layout-land/fragment_home.xml`, `HomeFragment` (every `homeApp9` block), `strings.xml` (`tag_n`), `Prefs.kt`, `MainViewModel.saveHomeApp`, `Constants.FLAG_SET_HOME_APP_*`, `SettingsFragment` rename branch — see wart #1 |
| Move/resize the shortcut fan | `FanLayout.kt` (geometry), `values/dimens.xml` (`fan_*`), `values/integers.xml` (`fan_*_angle`) — see `docs/fan-layout.md` |
| Change text colours / fonts / shadow | `values/styles.xml` + `values-night/styles.xml` (attrs → `colors.xml`), `TextDefault` family |
| Change search matching or auto-launch | `AppSearchMatcher.kt`, `AppDrawerAdapter.createAppFilter()` / `autoLaunch()`, `AppDrawerFragment.initSearch()` |
| Add a setting | `Prefs.kt` (key + property), `fragment_settings.xml` (row), `SettingsFragment` (`initClickListeners`, `onClick`, `populate*`), strings |
| Change the app-drawer row long-press menu | `AppDrawerAdapter.ViewHolder.bind()` and the listener lambdas in `AppDrawerFragment.initAdapter()` |
| Change wallpaper source / cadence | `Constants.URL_WALLPAPERS`, `Utils.getTodaysWallpaper()`, `MainViewModel.setWallpaperWorker()` |
| Change default-apps flow | `Extensions.kt` (`showLauncherSelector`, `resetDefaultLauncher`, `resetLauncherViaFakeActivity`), `MainActivity.initObservers` |
| Change lock behaviour | `MyAccessibilityService`, `res/xml/accessibility_service_config.xml`, `policies.xml`, `SettingsFragment.toggleLockMode` |
| Change what the clock/date/screen-time tap opens | `HomeFragment.openClockApp/openCalendarApp/openScreenTimeDigitalWellbeing`, `Constants.CLOCK_APP_PACKAGES` |
| Add a nag / change timing | `MainActivity.checkForMessages()`, `Constants.UserState`, `Constants.Dialog` |
| Change the on-disk prefs format | `Prefs.kt` — and add a migration guarded by a one-time flag like `HIDDEN_APPS_UPDATED` |
| Build/release | `app/build.gradle` (ids, versions, minify), `gradle/libs.versions.toml`, `fastlane/` metadata |

---

## 16. Building & running (short version)

```bash
export JAVA_HOME=<JDK 17+>           # system Java 8 won't do
./gradlew assembleDebug               # app/build/outputs/apk/debug/app-debug.apk  (app.olauncher.debug)
./gradlew testDebugUnitTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell cmd package set-home-activity app.olauncher.debug/.MainActivity
```

Debug installs side-by-side with a store build. To seed a debug install with settings
from another device, push its `shared_prefs/app.olauncher.xml` via
`adb shell run-as app.olauncher.debug sh -c 'cat > shared_prefs/app.olauncher.xml'`.
Release builds are `minifyEnabled true` with no signing config in the gradle file (signing
is done out of tree).

The full edit → sync → build → emulator → screenshot → Pixel loop, with the rsync
excludes, adb invocation and screenshot server, is in [`docs/workflow.md`](docs/workflow.md).

---

## 17. Customizations

Fork-specific changes beyond upstream, each with its own note under `docs/`. Keep this list
short — one line per customization, pointing at the detailed doc — and add to it in the
same commit as the change.

| Customization | Doc |
|---|---|
| 9th home-screen slot (upstream has 8), added mechanically — what was touched, layout headroom, how to add a 10th or revert | [`docs/adding-slot-9.md`](docs/adding-slot-9.md) |
| Home-screen shortcuts laid out as a thumb-arc fan (pivot lower-right, 180°→90°, labels sorted by width) instead of a vertical stack — knobs, why horizontal text and narrower spans don't work, short labels via the built-in rename | [`docs/fan-layout.md`](docs/fan-layout.md) |
| *(not applied)* Temperature line from a Home Assistant sensor — built and reverted 27 Dec 2026; decisions, pitfalls and a recipe to bring it back | [`docs/weather.md`](docs/weather.md) |

---

*Contributors: this document is a living overview — when you change a design decision in
§4–§13, update the matching section here in the same commit, and add a row to §17 if the
change is a fork-specific customization.*
