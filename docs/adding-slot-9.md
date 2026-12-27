# Customization: a 9th home-screen slot

Upstream Olauncher hard-codes **eight** home-screen shortcuts. This fork adds a **ninth**,
done mechanically (a copy of every "8" block) rather than by refactoring. This note records
what was touched, why it was done this way, how it was verified, and what a 10th slot or a
revert would involve. Design context: `ARCHITECTURE.md` §6.1, §14 wart #1, §15.

## Why the count is hard-coded

Slots are not a list. Each slot `n` is:

- one `TextView` (`homeAppN`) in **two** layouts — `res/layout/fragment_home.xml` *and*
  `res/layout-land/fragment_home.xml` (landscape has its own copy of the home screen);
- a `tag_N` string in `res/values/strings.xml` (the view's `android:tag`, used by the
  tap-to-launch path: `view.tag` → `prefs.getAppName(n)`);
- six prefs keys in `Prefs.kt` (`APP_NAME_n`, `APP_PACKAGE_n`, `APP_ACTIVITY_CLASS_NAME_n`,
  `APP_USER_n`, `IS_SHORTCUT_n`, `SHORTCUT_ID_n`) plus named properties and six
  `when (location)` accessors;
- a `FLAG_SET_HOME_APP_n` constant that the drawer uses to know which slot it is filling;
- a `when` branch in every place that iterates slots by hand (`HomeFragment`, 
  `MainViewModel.saveHomeApp`, `AppDrawerFragment` rename).

A slot is *empty* iff `APP_NAME_n == ""`, so a new slot needs **no prefs migration**: old
installs simply have an empty, hidden 9th slot until the user picks an app for it.

## What changed (10 files, ≈ +100 lines)

| File | Change |
|---|---|
| `res/layout/fragment_home.xml` | new `homeApp9` `TextView` after `homeApp8` (same `TextLarge` style, `tag_9`, `visibility=gone`) |
| `res/layout-land/fragment_home.xml` | same, for landscape |
| `res/values/strings.xml` | `tag_9` (`translatable="false"`) |
| `data/Constants.kt` | `FLAG_SET_HOME_APP_9 = 9` — safe: the next flags are 11/12 (swipe) and 13–15 (clock/calendar/screen-time), so `9` (and `10`) were unused |
| `data/Prefs.kt` | six keys, six properties, six accessor branches |
| `MainViewModel.kt` | `selectedApp` branch → `saveHomeApp(app, 9)`; `saveHomeApp` `when (position)` branches for both `AppModel.App` and `AppModel.PinnedShortcut` |
| `ui/HomeFragment.kt` | `onLongClick` dispatch, `initSwipeTouchListener`, `initClickListeners` (click + long-click), `setHomeAlignment`, `populateHomeScreen` (visibility + `setHomeAppText` self-clean), `hideHomeApps` |
| `ui/AppDrawerFragment.kt` | rename `when` branch |
| `ui/SettingsFragment.kt` | "number of home apps" popup menu: `for (num in 0..8)` → `0..9` |
| `ARCHITECTURE.md` | §4 table, §5 row, §6.1, §15 row |

Nothing in the drawer, the adapter or the `flag` plumbing needed changing — everything
funnels through `FLAG_SET_HOME_APP_n` → `viewModel.selectedApp(app, flag)`.

## Layout considerations

- Portrait is fine on a 1080×2400 @420 dpi device (`values-xxhdpi`: 30sp text, 10dp
  vertical padding → ≈156 px per row). Eight rows ≈ 1250 px, nine ≈ 1400 px, centred in
  ≈ 1900 px of usable height (`homeAppsLayout` is `match_parent`, `paddingTop 112dp`,
  `paddingBottom 48dp`), so roughly 250 px clear top and bottom.
- **Landscape already overflowed with eight rows** on a 1080-px-tall device (≈ 760 px
  available); nine makes it slightly worse. `homeAppsLayout` is a plain `LinearLayout`, so
  the overflow clips rather than scrolls. Not fixed here — the obvious fix is wrapping it
  in a `ScrollView`, which also helps users with large system fonts. Upstream behaviour
  is the same.
- A 10th slot would still fit portrait on current Pixel-class phones (≈ 1550 px) but is
  getting close on anything shorter or with a large font scale.

## Known quirks nearby (pre-existing, left as-is)

- `Prefs.shortcutId8`'s setter omits `.apply()` while slots 1–7 have it (the `edit {}`
  extension commits anyway). Slot 9 follows the majority (`apply()`).
- `populateHomeScreen()` is an early-`return` chain, so a user with `HOME_APPS_NUM ≤ 8`
  sees no difference at all after this change.

## Verification done (Dec 2026, emulator `Pixel_8a_API_36` + Pixel 8a)

1. `./gradlew assembleDebug testDebugUnitTest` — clean; the two existing test classes
   (11 tests) pass. No new tests: the change is wiring, not logic.
2. Set `HOME_APPS_NUM=9` and slots 8/9 via `shared_prefs/app.olauncher.xml` → nine rows
   rendered, correctly aligned.
3. Tap slot 9 → the right app resumed (`dumpsys activity`), proving the `view.tag` →
   `getAppName(9)` path.
4. Long-press slot 9 → drawer opened for `FLAG_SET_HOME_APP_9`; choosing **Camera** wrote
   all six slot-9 keys (`APP_NAME_9`, `APP_PACKAGE_9`, `APP_ACTIVITY_CLASS_NAME_9`,
   `APP_USER_9`, `IS_SHORTCUT_9=false`) and the home screen refreshed.
5. Installed on the Pixel 8a (real device, debug id, default home): the 8 existing
   slots unchanged, 9th shows the empty "App" placeholder.

Not exercised on-device: the rename dialog for slot 9 (one-line `when` branch) and a
*pinned shortcut* (as opposed to an app) in slot 9.

## Adding a 10th slot

Same recipe with `9 → 10`. Grep for `homeApp9`, `_9\b`, `FLAG_SET_HOME_APP_9` to find
every block; `FLAG_SET_HOME_APP_10` is also unused, so no renumbering needed. Consider
the `ScrollView` first (see above).

## Reverting to eight slots

`git revert` the commit that added this file, or reverse the table above. The prefs keys
`*_9` can stay in a user's prefs file harmlessly (nothing reads them once the slot is
gone); `HOME_APPS_NUM = 9` would fall through to the `populateHomeScreen` early returns
and show eight.

## The better fix

§14 wart #1: a `Slot` data class, a `List<TextView>` built once, and `Prefs` accessors
keyed by index (keeping the on-disk key names) would delete ≈ 600 lines and make "add a
slot" a one-line change. Worth doing before a 10th slot, not along with it — mixing a
refactor with a behaviour change makes both harder to verify.
