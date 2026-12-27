# Workflow: edit on `top`, build on `poppy`, verify on devices

How this fork is developed day to day. Two hosts, three targets:

| Role | Host | Has |
|---|---|---|
| Edit | **top** (`~/src/github/Olauncher`) | the repo, agent/editor tooling, network access to poppy |
| Build | **poppy** (`~/src/github/Olauncher`) | Android Studio JBR (`/opt/android-studio/jbr`), SDK (`~/Android/Sdk`), Gradle, `adb`, both devices |
| Verify | Emulator `Pixel_8a_API_36` (`emulator-5554`) | fast, resettable, default home is the debug build |
| Verify | Pixel 8a (real, wireless adb over Tailscale) | the "does it feel right" check; debug build is default home |

top's checkout and poppy's checkout are **two separate clones**, not a shared mount.
Nothing run on top reaches poppy unless it is rsynced. Keep both at the same commit.

Conventions follow `AGENTS.md` (build commands, device serials, adb gotchas). This doc
is the sequence; that one is the reference.

## The loop

### 0. Check state before touching anything

```bash
# top
git status --short && git rev-parse --short HEAD
# poppy
ssh poppy 'cd ~/src/github/Olauncher && git status --short && git rev-parse --short HEAD && ~/Android/Sdk/platform-tools/adb devices'
```

Both should be clean and on the same commit. `emulator-5562` showing `offline` is
expected — never `adb -e`, always `-s`.

### 1. Edit on top

Use the editor/agent tools on top as normal: grep to locate, read only the ranges you
need, exact-string edits. Don't edit on poppy over ssh unless there is no alternative —
heredoc edits lose exact-match safety.

Things that have bitten:

- Android resource XML **rejects comments inside a tag** (`<TextView <!-- x -->`). Put
  notes in the commit message, not the layout.
- `layout-land/` duplicates `fragment_home.xml`, `fragment_settings.xml`,
  `fragment_app_drawer.xml` — change both or neither.
- Scripts that insert "one more copy" of a block must assert each anchor matched
  exactly once and must **re-emit the original lines** (easy to drop the getter/setter
  body of the block you copied from). Check `git diff` for unexpected `-` lines.

### 2. Sync to poppy

```bash
# top
rsync -a --delete \
  --exclude build --exclude .gradle --exclude .git \
  --exclude local.properties --exclude run-build.sh \
  ~/src/github/Olauncher/ poppy:src/github/Olauncher/
```

- Excludes keep poppy's git-ignored `local.properties`, `run-build.sh`, build caches
  and its own `.git`. `--delete` removes files you deleted; the excludes protect the
  rest. Never rsync `.git`.
- Verify: `ssh poppy 'cd ~/src/github/Olauncher && git status --short'` should show
  exactly the files you changed.
- After committing on top, poppy is still on the old commit with those changes
  uncommitted. Make poppy's tree identical (rsync), confirm that, then
  `git stash push -u && git merge --ff-only origin/master && git stash drop`.
  **The check must compare file contents, not `git diff origin/master`**: a file that
  is new in the commit is *untracked* on poppy, so `git diff` reports it as deleted and
  the check fails every time. Compare each locally-modified tracked file and each
  untracked file against its `origin/master` blob:

  ```bash
  ssh poppy 'cd ~/src/github/Olauncher && git fetch -q origin
  for f in $(git diff --name-only HEAD); do git show origin/master:"$f" | cmp -s - "$f" || { echo "differs: $f"; exit 1; }; done
  for f in $(git ls-files --others --exclude-standard); do git show origin/master:"$f" | cmp -s - "$f" || { echo "differs: $f"; exit 1; }; done
  git stash push -u -q && git merge -q --ff-only origin/master && git stash drop -q
  git log --oneline -1'
  ```

  Chain with `&&` / `exit 1` so a failed check never falls through to the stash.

### 3. Build + unit tests on poppy

```bash
ssh poppy 'cd ~/src/github/Olauncher && export JAVA_HOME=/opt/android-studio/jbr \
  && ./gradlew --no-daemon -q assembleDebug testDebugUnitTest 2>&1 | grep -v "^w:" | tail -15; echo "exit=${PIPESTATUS[0]}"'
```

- `JAVA_HOME` is mandatory (system Java is 8). `./run-build.sh` wraps the same thing.
- `-q` + `grep -v ^w:` hides Kotlin warnings; `PIPESTATUS[0]` is the real exit code.
- On a Kotlin failure, re-run with `... 2>&1 | grep "^e:"` for just the errors.
- Test results: `grep -h -o 'tests="[0-9]*" ... failures="[0-9]*"' app/build/test-results/testDebugUnitTest/*.xml`.
- APK: `app/build/outputs/apk/debug/app-debug.apk` (check the mtime — a stale APK from
  a previous build is the classic false "success").

### 4. Install on the emulator and look at it

```bash
ssh poppy 'A=~/Android/Sdk/platform-tools/adb; S=emulator-5554; cd ~/src/github/Olauncher
  $A -s $S install -r app/build/outputs/apk/debug/app-debug.apk
  $A -s $S shell -n "am force-stop app.olauncher.debug; input keyevent KEYCODE_HOME"; sleep 3
  $A -s $S exec-out screencap -p > /tmp/shot.png'
scp -q poppy:/tmp/shot.png /tmp/shot.png     # then view it
```

- Always `-s emulator-5554`, always `shell -n` (or `</dev/null`) so adb doesn't eat
  the rest of the script.
- `force-stop` first: the launcher caches prefs in memory and would overwrite edits.
- Drive the UI with `input tap/swipe/keyevent`; confirm what launched with
  `dumpsys activity activities | grep -m1 topResumedActivity`.
- Exercise the change, not just the render: tap the thing, long-press the thing, read
  the prefs back (`run-as app.olauncher.debug cat shared_prefs/app.olauncher.xml`).

To reproduce a specific config, pull the prefs file, edit it on top, push it back:

```bash
ssh poppy 'adb -s emulator-5554 shell -n "am force-stop app.olauncher.debug; run-as app.olauncher.debug cat shared_prefs/app.olauncher.xml"' > /tmp/prefs.xml
# edit /tmp/prefs.xml on top, then:
scp -q /tmp/prefs.xml poppy:/tmp/prefs.xml
ssh poppy 'A=~/Android/Sdk/platform-tools/adb; S=emulator-5554
  $A -s $S push /tmp/prefs.xml /data/local/tmp/p.xml >/dev/null
  $A -s $S shell -n "run-as app.olauncher.debug sh -c \"cat /data/local/tmp/p.xml > shared_prefs/app.olauncher.xml\""'
```

Keys for a feature that didn't exist before won't be in the file — insert before
`</map>`; the app tolerates unknown/missing keys.

### 5. Share the screenshot

A throwaway static server runs on poppy:

- dir: `~/src/github/olauncher-shots/` (start with `./serve.sh` if it isn't running:
  `pgrep -af "[h]ttp.server"`)
- URL from top or a phone: **http://100.118.178.89:6565/** (poppy's Tailscale IP)
- naming: `NN_<device>_<what>.png`, zero-padded, next number in sequence
  (`07_emu_yellow_shortcuts.png`, `08_emu_nine_slots.png`, …).

```bash
scp -q /tmp/shot.png poppy:~/src/github/olauncher-shots/09_emu_<what>.png
curl -s -o /dev/null -w "HTTP %{http_code}\n" http://100.118.178.89:6565/09_emu_<what>.png
```

### 6. Stop and ask for the Pixel's wireless port

The Pixel 8a's wireless-debugging port changes; the mDNS serial
(`adb-38031JEKB00718-bPkuwR._adb-tls-connect._tcp`) resolves on poppy *when it feels
like it*, and the Tailscale IP is stable but the port isn't. **Don't guess.** Finish
steps 1–5, report what you verified on the emulator, and ask for the port.

Then install and check, without changing the phone's setup:

```bash
ssh poppy 'A=~/Android/Sdk/platform-tools/adb; S=100.91.160.100:<PORT>; cd ~/src/github/Olauncher
  $A -s $S get-state                                   # must print "device"
  $A -s $S install -r app/build/outputs/apk/debug/app-debug.apk
  $A -s $S shell -n "cmd package resolve-activity --brief -c android.intent.category.HOME -a android.intent.action.MAIN" | tail -1
  $A -s $S shell -n "am force-stop app.olauncher.debug; input keyevent KEYCODE_HOME"; sleep 3
  $A -s $S exec-out screencap -p > /tmp/pixel.png'
```

- Confirm the resolver still says `app.olauncher.debug/…MainActivity` before pressing
  HOME, so you know what you're looking at.
- Don't edit the phone's prefs to test; use what's there, or ask.
- The 6.4.2 config backup is `~/src/github/olauncher-phone-backup-2026-12-26/` on top.

### 7. Commit and push (on explicit request only)

On top: stage the exact files (not `git add -A`), commit with a sentence-case subject
matching `git log` style and a body that says *why*, then `git push origin master`.
Sync poppy per step 2 so both clones end on the same commit.

## Cheat sheet

```bash
# top → poppy
rsync -a --delete --exclude build --exclude .gradle --exclude .git --exclude local.properties --exclude run-build.sh ~/src/github/Olauncher/ poppy:src/github/Olauncher/
# build + test
ssh poppy 'cd ~/src/github/Olauncher && export JAVA_HOME=/opt/android-studio/jbr && ./gradlew --no-daemon -q assembleDebug testDebugUnitTest 2>&1 | grep -v "^w:" | tail -15; echo "exit=${PIPESTATUS[0]}"'
# emulator: install, restart, screenshot
ssh poppy 'A=~/Android/Sdk/platform-tools/adb; S=emulator-5554; cd ~/src/github/Olauncher && $A -s $S install -r app/build/outputs/apk/debug/app-debug.apk && $A -s $S shell -n "am force-stop app.olauncher.debug; input keyevent KEYCODE_HOME" && sleep 3 && $A -s $S exec-out screencap -p > /tmp/shot.png' && scp -q poppy:/tmp/shot.png /tmp/shot.png
# publish
scp -q /tmp/shot.png poppy:~/src/github/olauncher-shots/NN_emu_what.png && curl -s -o /dev/null -w "HTTP %{http_code}\n" http://100.118.178.89:6565/NN_emu_what.png
```
