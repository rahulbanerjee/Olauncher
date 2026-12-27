# Customization: home-screen "thumb-arc" fan layout

Upstream stacks the home-screen shortcuts in a vertical `LinearLayout`. This fork lays
them out as a **fan of spokes around a pivot near the lower-right corner**, so a right
thumb can sweep one arc and reach every item at the same extension. Design context:
`ARCHITECTURE.md` §6.1; the 9th slot it builds on is in `adding-slot-9.md`.

## The idea

- The thumb's base is a pivot. With the thumb at a fixed extension its tip sweeps an arc;
  anything **on that arc** is equally easy to hit, no reaching.
- Items are placed in the **second quadrant** of a circle around the pivot (standard trig
  convention): the shortest label at 180° (horizontal, along the bottom), the longest at
  90° (vertical, up the right edge), evenly spaced in between.
- Each label lies **along its ray** and reads *toward* the pivot — horizontal at the
  bottom, top-to-bottom at the top. (Reading outward would mirror the bottom items.)
- The label's **thumb-side end** sits on the arc; text extends outward. Sorting labels
  by rendered width, longest → 90°, makes them pack without overlapping: the longest
  reaches highest, exactly where there is the most room.

Horizontal text was ruled out by geometry: near 90° the arc is flat, so horizontal rows
need ≥ ~120 px of vertical separation that the arc can't provide. Mocks that show this
(and the variants considered) were rendered with PIL at 1080×2400 before any code.

## What changed

| File | Change |
|---|---|
| `ui/view/FanLayout.kt` (new) | `LinearLayout` subclass. After the normal layout pass it sorts visible children by width and, for each, sets `pivotX/Y`, `rotation = 180 − θ` and `translationX/Y` so the child's right-end midpoint lands on the arc. `clipChildren=false`. |
| `res/layout/fragment_home.xml`, `res/layout-land/fragment_home.xml` | `homeAppsLayout` is now `app.olauncher.ui.view.FanLayout` with the same id. Both configs must use the same class or ViewBinding collapses the field to `View`. |
| `res/values/dimens.xml` | `fan_radius` 228 dp, `fan_pivot_inset_right` 80 dp, `fan_pivot_inset_bottom` 228 dp |
| `res/values/integers.xml` | `fan_start_angle` 180, `fan_end_angle` 90 |

Nothing in `HomeFragment` changed: the nine `TextView`s keep their ids, tags, click /
long-click / swipe listeners and `populateHomeScreen()`; the fan only moves them. Touch
hit-testing on rotated+translated views is handled by the framework (verified: tapping
the vertical and the horizontal label both launch the right app).

## Knobs (all in `values/dimens.xml` / `values/integers.xml`)

Tuned on a Pixel 8a (1080×2400, 420 dpi) by handling it; 1 dp = 2.625 px there.

| Knob | Value | px | Meaning |
|---|---|---|---|
| `fan_radius` | 228 dp | 600 | distance from the pivot to the thumb-side end of every label. Must be ≥ ~575 px so that 9 spokes 11.25° apart clear the ~80 px text height. |
| `fan_pivot_inset_right` | 80 dp | 210 | pivot x from the right edge. 30 px of screen inset + the 180 px left-shift chosen from the mocks. |
| `fan_pivot_inset_bottom` | 228 dp | 598 | pivot y from the bottom edge. Raised in 180/32/128/128 px steps from 130 px while trying it on the device. One more 128 px step and the 90° label touches the clock. |
| `fan_start_angle` / `fan_end_angle` | 180 / 90 | — | the span. Narrower spans (135→90, 180→135, 160→120) need r ≥ 1150 px to avoid overlaps, which pushes the fan off-screen or into a forearm sweep; see the mocks. |

## Short labels ("HA" for Home Assistant)

No code. Use the existing per-slot rename: long-press the slot → type the new name in
the drawer's search box → **RENAME**. It writes only `APP_NAME_n` (package unchanged),
and the fan re-sorts by the new width, so a short name drops to the bottom spoke by
itself. Two-step (assign app, then rename) but zero special cases.

## Consequences to know about

- `HOME_ALIGNMENT` / `HOME_BOTTOM_ALIGNMENT` no longer affect the shortcut block (the
  container's gravity is irrelevant once children are translated). They still apply to
  the clock/date. The Settings rows for them are unchanged and now only move the clock.
- Landscape: the fan fits easily width-wise; on a 1080-px-tall screen the 90° label's
  top may clip by ~15 px. Not yet screenshotted.
- The empty placeholder ("App") is a visible child too, so it participates in the sort
  and the angle spacing; with fewer than `homeAppsNum` slots assigned the fan is spread
  over one more spoke than there are real labels.
- Text shadow (dark theme) and the daily wallpaper are unaffected.

## Verification (Dec 2026)

- `assembleDebug` + `testDebugUnitTest` pass (11/11). No new unit tests: the geometry
  lives in `onLayout` and was validated with the PIL mocks and on-device.
- Emulator: 9 labels render as in the mock; tap on the 90° and 180° labels launches the
  right app; long-press → drawer → assign and rename flows unchanged.
- Pixel 8a: tuned the three knobs by feel over five installs.

## Reverting

`git revert` the commit that added this file restores the vertical stack; no prefs or
ids changed, so nothing else moves.

## Mocks

Rendered before implementation, served from the fork maintainer's screenshot server
(`NN_mock_*.png`): A–E strategy comparison, span comparison, pivot-shift comparison.
The generator is throwaway PIL code, not checked in; the table above records the
numbers that matter.
