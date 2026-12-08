# Local visualizer tutorial

`battle-viewer` is the local battle visualizer/runner for robot
development: pick robots from disk, run a battle on your own
machine, watch it live, use paint/console/debug output to debug,
tweak, re-run. No account, no ladder, no network beyond localhost.

This tutorial covers your first battle, paint debugging, seed
pinning, watch mode, recording replay, and troubleshooting.

> **Warning: only run robot jars you trust.** Local battles are not
> sandboxed. There is no upload scanner here, and the engine's
> allowlist classloader deliberately allows `java.io.File*` (for
> legacy data-file robots), so a robot jar runs with your file
> access and can read and write files on your machine during a
> local battle. Do not run jars from untrusted sources; if you did
> not build it or get it from someone you trust, do not battle it
> locally.

## Install and run

You need Java 21 or newer:

```sh
java -version
```

Download `battle-viewer-1.2.0.jar` and
`battle-viewer-1.2.0.jar.sha256` from the v1.2.0 GitHub Release.
Engine and viewer version in lockstep — the 1.2.0 viewer bundles
the 1.2.0 engine, so you do not need the engine jar beside it, and
you should not mix versions.

Verify the checksum before running the jar:

```sh
# macOS / Linux
shasum -a 256 -c battle-viewer-1.2.0.jar.sha256   # or: sha256sum -c ...
```

```powershell
# Windows (PowerShell): compare with the value in the .sha256 file
Get-FileHash battle-viewer-1.2.0.jar -Algorithm SHA256
```

Then run it:

```sh
java -jar battle-viewer-1.2.0.jar
```

That starts a small local server bound to `127.0.0.1` only and
opens the viewer in your browser. If the browser does not open,
copy the `127.0.0.1` URL printed in the terminal into your
browser. Keep the terminal open while you use the viewer; Ctrl+C
stops it. The URL carries a random per-launch token, so do not
share it — it is for your machine only, and the server is never
exposed on your LAN.

## Your first battle

1. **Pick robots.** The viewer scans for robot jars (and classes
   directories containing a robot `.properties` file) in the
   folders you point it at, and lists each robot's name, version,
   and author from its properties. Add a folder containing your
   robot jars, or paste/drag in a jar path. Bundled sample robots
   are there so the first launch works with zero setup — start
   with two of those if you have no jar handy yet.
2. **Set up the battle.** Choose two or more robots (melee is
   supported), then rounds, arena size, and the other battle
   knobs. Presets cover the common cases (for example ladder
   access / ladder main round counts and the classic 800×600
   arena); start from a preset rather than tuning everything.
3. **Start it and watch.** The battlefield shows each robot with
   its body/gun/radar colors and scan arc, bullets in flight, and
   name + energy labels. Use the transport controls to pause,
   step one turn or one round, and change speed. Click a robot to
   inspect its state (energy, headings, velocity, gun heat,
   score).
4. **Read the result.** At the end you get the results table.
   Re-run reloads the jars from disk in a fresh process, so the
   loop is: edit your robot, rebuild its jar, re-run.

Each battle runs in a child JVM process, separate from the
viewer. A robot that hangs, crashes, or calls `System.exit`
cannot take the viewer down; Stop kills the battle process, and
re-run always loads fresh jar bytes from disk.

## Paint debugging

Paint is how you see what your robot is thinking. Drawing from
`onPaint` (or through `getGraphics()`) is captured per frame and
rendered on the battlefield, with a per-robot paint toggle in the
viewer. A minimal example — draw a line to where you are aiming
and a circle around your target estimate:

```java
public void onPaint(Graphics2D g) {
    g.setColor(Color.RED);
    g.drawLine((int) getX(), (int) getY(), targetX, targetY);
    g.drawOval(targetX - 18, targetY - 18, 36, 36);
}
```

Tips:

- Toggle paint per robot when both robots draw — two paint layers
  at once is usually noise. Turn yours on, the opponent's off.
- Pause and step turn by turn with paint on: a targeting bug is
  much easier to see one frame at a time than at full speed.
- Paint is a debugging aid only. It does not affect the battle,
  and the ladder renders the same captured paint in replays, so
  what you draw locally is what a ladder replay would show.
- If you see no paint, check that your robot actually implements
  `onPaint` (or draws via `getGraphics()`), that the per-robot
  paint toggle is on, and that the code path you expect is being
  reached — put a console line next to the drawing code to
  confirm.

Console output and debug properties are shown per robot in the
viewer, next to the battlefield: use the console tab for
follow-tail logs and filtering, and expect `robot_error` stack
traces to appear inline when a robot throws.

## Seed pinning

Every battle has a seed, and locally it is not secret: the viewer
shows it and lets you copy and pin it. Same setup + same seed +
same robot jars = same battle, which makes a debugging battle
reproducible:

- **Re-run same seed** when you are chasing a specific failure:
  fix the robot, re-run, and the battle unfolds identically up to
  the point your change alters it.
- **Re-run fresh seed** when you want to know whether a fix
  generalizes instead of overfitting one battle.

Two caveats, both inherent: robots that use their own randomness
(`Math.random()`, `Utils.getRandom()`) are outside the engine's
control, and the per-robot CPU budget is machine-dependent — a
robot that overruns it gets skipped turns, which is
timing-dependent. If a pinned-seed battle still diverges between
runs or machines, check those two first.

## Watch mode

Watch mode closes the iterate loop: point the viewer at your
selected robot jars, turn watch mode on, and when a jar changes
on disk the viewer automatically re-runs the battle with the
same setup and seed (debounced, so a half-written jar from your
build does not trigger a run). Combined with your IDE or build
tool rebuilding the jar on save, the loop is:

1. Edit robot source.
2. Build (your IDE/Gradle/Maven does this; the viewer does not
   compile source).
3. The viewer notices the new jar and re-runs the battle.

If a rebuild fails and the jar is stale or missing, fix the build
and save again, or re-run manually. Watch mode watches jars, not
source files — if nothing happens after an edit, confirm your
build actually rewrote the jar the viewer is watching.

## Recording replay

Save a battle's recording (`.jsonl.gz`) from the viewer and
reopen it later: replay uses the same renderer and transport
controls as a live battle — play/pause, step, speed, round
selector, scrub bar — with the same per-frame paint toggles,
console, debug properties, results, and event timeline markers
(deaths, errors).

Recordings from the ladder replay the same way: download a
recording and open the `.jsonl` / `.jsonl.gz` file in the viewer.
That is the fastest way to debug a ladder loss locally — replay
it with paint and console on, find the turn it went wrong, then
set up the same pairing locally and pin a seed to iterate.

Recordings are big (a long battle is tens of MB of JSON Lines
uncompressed), so keep the `.gz` form for anything you archive
or share.

## Troubleshooting

**`java -jar` fails immediately, or says the class file version
is unsupported.** Your Java is older than 21. Check
`java -version`, install a Java 21+ JDK/JRE, and make sure the
`java` on your PATH is the new one — having several Javas
installed and PATH picking the old one is the common case.

**The browser does not open.** Copy the `127.0.0.1` URL printed
in the terminal into your browser manually. Keep that terminal
running; closing it stops the viewer.

**Checksum mismatch.** Do not run the jar. Re-download both the
jar and its `.sha256` file from the release and verify again; a
mismatch means a truncated or corrupted (or wrong) download.

**My robot jar is not listed.** The viewer discovers robots from
jar files and classes directories that contain a robot
`.properties` file. Check that the folder you added actually
contains the jar, that the jar contains its `.properties`, and
that you rebuilt the jar after your last source change. Pasting
the jar's full path is a good way to rule out a scan-folder
mistake — on Windows, paste the path as-is; do not hand-convert
backslashes.

**The battle stops, a robot dies instantly, or an error appears.**
Open that robot's console tab: `robot_error` stack traces are
shown inline. A robot calling `System.exit` or crashing only
kills its battle process, not the viewer — fix the robot,
rebuild, re-run.

**A robot sits still or gets skipped turns.** It may be overrunning
its per-turn CPU budget (heavy computation per turn) and being
skipped. Check its console for skipped-turn signs and profile the
hot path; remember the budget is machine-dependent, so a robot
that is fine on a fast machine can skip on a slower one.

**Paint does not show.** See the paint section: `onPaint` /
`getGraphics()` implemented, per-robot paint toggle on, and the
drawing code actually reached.

**The local result differs from the ladder.** Check, in order:
same robot versions, same battle setup (rounds, arena, presets),
seed pinned if you are comparing a specific battle, robot-internal
randomness, and CPU-budget skipped turns. Also confirm your
viewer version matches the engine version the ladder ran —
engine and viewer version in lockstep for exactly this reason.

**Watch mode does not re-run.** Watch mode watches the selected
jars, not source. Confirm your build rewrote that exact jar file
(check its modification time), and that watch mode is still on
for the current setup.
