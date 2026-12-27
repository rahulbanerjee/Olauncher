# Proposal: temperature on the home screen (built, reverted, how to bring it back)

A Home Assistant–backed temperature line was implemented on 27 Dec 2026 and reverted the
same day before commit (no credentials had been entered on the phone, so the line never
showed; the inline battery glyph that shipped alongside it wasn't liked). Nothing of it is
in the tree. This note records the decisions so it can be redone in an hour, smaller.

## Decisions already made

| Question | Answer |
|---|---|
| Source | Home Assistant REST API: `GET {url}/api/states/{entity}`, `Authorization: Bearer <long-lived token>`. No location permission, no third-party service, accurate for *your* home. Fallback idea (not built): Open-Meteo for when HA is unreachable. |
| Display | `7°C / 45°F` — whole degrees, both units, on its own small line under the date (`tvWeather`, `TextSmall`). Hidden until the first successful read. |
| Staleness | Value older than 2 h → `7°C / 45°F (2h+ ago)`. Last good value is kept on failure. |
| Cadence | 5 min while the home screen is visible (a `Handler` timer in `HomeFragment`, started in `onResume`, stopped in `onPause`). WorkManager's minimum period is 15 min, so a worker can't do 5 min — and the launcher is only *seen* in the foreground anyway. |
| Setup UI | Settings → Home screen → **Weather** row (value: temperature, "Set up Home Assistant", or "…"). Tap → `dialog_weather.xml` with three labelled fields: Server URL, Long-lived access token, Temperature entity. Save = write prefs, drop the cache, fetch immediately; failures toast `Could not read the sensor: HTTP 401`. |
| Battery % | Separate concern. Leave as "Sun, 27 Dec, 59%" unless a better glyph is wanted; the outline `ImageSpan` tried was not it. |

## What it touched (all discarded)

- `data/WeatherRepository.kt` — `suspend fun fetchTemperatureC(url, token, entity): Result<Float>` on `Dispatchers.IO` via `HttpURLConnection`, 10 s timeouts; `parseTemperatureC(json)` by regex (`"state"`, `"unit_of_measurement"`, °F→°C). Regex rather than `org.json` because `org.json` is an unmocked stub in JVM unit tests.
- `data/Prefs.kt` — `WEATHER_HA_URL`, `WEATHER_HA_TOKEN`, `WEATHER_ENTITY_ID`, `WEATHER_TEMP_C` (Float, `NaN` = never), `WEATHER_UPDATED_AT_MS`.
- `MainViewModel.kt` — `weather: MutableLiveData<WeatherUi?>`, `weatherError: SingleLiveEvent<String>`, `refreshWeather(force)` (serves cache if < 5 min old, else fetches), `invalidateWeather()`.
- `ui/HomeFragment.kt` — observer → `tvWeather.text/isVisible`; 5-min timer; `formatWeather()`.
- `ui/SettingsFragment.kt` — Weather row, dialog, `populateWeather()`.
- Resources — `tvWeather` in `layout/` and `layout-land/fragment_home.xml`; Weather row in both `fragment_settings.xml`; `dialog_weather.xml`; strings `weather_*`; `android:usesCleartextTraffic="true"` in the manifest (LAN HA is often plain http).
- Tests — `WeatherRepositoryTest` (4 cases: °C, no unit, °F conversion, unavailable/unknown).

## Gotchas learned the hard way

1. **Testing prefs on the launcher.** `am force-stop` on the *default* launcher makes the system restart it at once, so it re-reads the old prefs file before a pushed one lands — and its next `apply()` overwrites yours. Push the file **first**, then force-stop. Or configure through the Settings dialog.
2. **Cold-start latency.** A debug build cold-starting on the emulator takes ~5 s (JIT still busy in logcat). Screenshots at 4 s showed a stale frame and looked like a bug. Wait ≥ 6 s.
3. **Fake HA for tests.** 20 lines of `http.server` on poppy returning `{"state":"7.3","attributes":{"unit_of_measurement":"°C"}}` to the right bearer; the emulator reaches poppy at `http://10.0.2.2:8123`. Log every request — it is what exposed (1).
4. **ViewBinding across configs.** Any view that exists in both `layout/` and `layout-land/` must be added to both or the generated field type collapses to `View`.
5. **Dialog fields need labels**, not just hints — once filled, three unlabeled lines are indistinguishable.
6. **Shell hygiene over ssh.** A `#` comment inside a single-quoted `ssh '...'` string, or a heredoc whose body contains the pattern used in `pkill -f`, will bite. Put multi-step device scripts in a file and `scp` it.

## How to bring it back, smaller

1. Re-add `WeatherRepository.kt` + `Prefs` keys + the unit test (≈ 80 lines). This part was solid.
2. Add `tvWeather` to both home layouts and the observer/timer in `HomeFragment` (≈ 25 lines).
3. For setup, skip the custom dialog initially: three `EditText`s could reuse the existing drawer-search pattern, or just document `adb`/manual pref entry for a first pass. The dialog was ~60 lines and the labels were the fiddly bit.
4. Leave the battery line alone, or do it as its own change with a glyph chosen by eye (candidates: a filled battery `VectorDrawable` with level = %, or simply `⚡` / `batt` text).
5. Verify with the fake HA (gotcha 3), on the emulator first; push to the phone only after credentials are entered *through the UI*, since the phone has no test server.

Estimated: one sitting. The hard questions are answered above; the rest is typing.
