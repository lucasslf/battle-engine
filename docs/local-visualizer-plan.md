# Local battle visualizer / runner — plan

Status: proposal, not built. Owner decisions flagged at the end.

## Goal

A local app for human robot development, like legacy Robocode:
pick robots from disk, run a battle on your own machine, watch it
live, use paint/console/debug output to debug, tweak, re-run.
No account, no ladder, no network beyond localhost.

Non-goals (at least initially): a robot source editor/IDE (people
have IDEs), robot packaging/upload (the ladder CLI does that),
ladder integration, Phase 2 multi-language robots.

## What already exists to build on

- **Engine** (`battle-engine` jar, zero runtime deps): runs battles
  between jars (`RobotSpec.fromJar`), configurable arena/rounds/etc.
  (`BattleConfig`), deterministic for a given seed.
- **Recording schema v2** (`docs/recording-schema.md`): turn-by-turn
  JSON Lines with snapshots, bullets, colors, and capture data —
  `paint` ops from `onPaint`/`getGraphics()`, `console` lines,
  `debug_properties`, `robot_error` with stack traces. Paint is
  already captured as bounded, renderer-friendly ops in battlefield
  coordinates; no new capture work is needed for debugging.
- **A proven canvas renderer**: the ladder web app's
  `BattleVisualizer.tsx` (~1,100 lines) already renders recordings
  including per-frame paint, console, and timeline markers. The
  local viewer should reuse that rendering logic, not reinvent it.
- **`DemoBattle` CLI**: runs jars headless, writes a recording.
  Close to a local runner already, but supervisor-shaped (secret
  seed via stdin, battle UUID required, no pacing/control).

Missing pieces: any UI, battle pacing/pause/step control in the
engine (today `runBattle` runs flat-out to completion), robot
discovery on disk, and packaging for end users.

## Architecture options

### A. Local web app (recommended)

A small Java launcher serves a static HTML/JS canvas UI on
`127.0.0.1` (JDK built-in `com.sun.net.httpserver`, no new deps)
and opens the browser. Battles run in a child JVM process; the
recording event stream is forwarded to the page over Server-Sent
Events. Replay of a saved `.jsonl[.gz]` uses the exact same
renderer and event pipeline as live battles.

- Pros: reuses the ladder's canvas/paint rendering; modern UI;
  one cross-platform jar; live and replay share one code path;
  recording schema is the contract, already versioned/validated.
- Cons: two languages in the repo; browser file-picker limits
  (mitigated: server-side directory scan + path entry, see below);
  SSE/polling instead of websockets (fine for one-way stream).

### B. Java Swing/AWT desktop app

Single-language, native `Graphics2D` could render paint directly,
`jpackage` installers per OS.

- Pros: no browser, no JS; classic desktop feel; direct file access.
- Cons: rewrites the renderer in Java (paint-op rendering, console,
  timeline — all already solved on canvas); Swing look-and-feel;
  per-OS packaging/signing from day one; HiDPI/accessibility weaker.

### C. JavaFX

Nicer than Swing, real Canvas, but adds external modules and
per-platform native libraries to packaging. Rejected unless we
decide against the browser and want a modern native UI.

### D. Electron/Tauri shell around option A

Best distribution polish (installers, auto-update, native menus),
but heavy: signing/notarization, update infrastructure, another
toolchain. Defer; option A's jar can be wrapped later without
changing the UI or protocol.

### E. Headless CLI + export standalone replay HTML

Fastest to ship, but no live watching, pause/step, or re-run loop —
misses the point of the ask. The replay half is slice 1 of A anyway.

**Recommendation: A**, shipped as a separate `battle-viewer`
artifact from this repo, versioned in lockstep with the engine
(same tag, both jars published). Viewer code must **not** go into
the engine jar: that jar runs untrusted robots in the production
sandbox and stays zero-dependency with no server/UI surface.

## Design (option A)

### Layout

```
viewer/
  pom.xml                  depends on battle-engine (same-repo build)
  src/main/java/.../viewer/
    ViewerMain.java        launcher: bind 127.0.0.1, open browser
    ViewerServer.java      HTTP + SSE endpoints, robot scan
    BattleProcess.java     spawn/control the runner child JVM
    LocalRunner.java       child main: run battle, stream events
  src/main/resources/web/  index.html, app.js, style.css (vanilla)
```

Vanilla JS, no build step, no npm — keeps the repo toolchain
Java-only and the artifact a single fat jar (`java -jar
battle-viewer-X.Y.Z.jar`). The canvas draw code is ported from the
ladder's `BattleVisualizer.tsx`; the recording schema (plus a
golden recording fixture in tests) is the shared contract, so the
two renderers can drift in chrome but not in semantics.

### Process model

Each battle runs in a **child JVM** (the viewer re-invokes itself
in runner mode), for the same reasons production does: a hung,
crashing, or `System.exit`-calling robot cannot take the viewer
down; Stop is a process kill; Re-run always loads fresh jar bytes
from disk (the iterate loop); robot threads/classloaders never
accumulate in the viewer. The child streams recording events as
JSON Lines on stdout; the server relays them to the page via SSE
and optionally tees them to a recording file. Control commands
(pause/step/speed) go to the child's stdin.

Local trust model: robots are the user's own code on their own
machine, so no sandboxing beyond process isolation. Still bind
only `127.0.0.1`, use a random per-launch token in the URL, and
never expose the server on the LAN.

### Engine change needed: pacing/control hook

`BattleEngine` currently has no pause/step/speed/cancel surface.
Add a small optional control interface (minor version bump, e.g.
1.1.0), defaulting to today's behavior:

```java
public interface BattleControl {
    /** Called once per turn, after the turn is recorded. */
    void onTurn(long turn) throws InterruptedException;
}
```

The local runner's implementation paces to the target TPS
(legacy default ~30), blocks while paused, releases N turns on
step, and throws/aborts on stop. Production passes no control and
is byte-for-byte unaffected. A determinism test pins that
pause/step/pacing do not change the outcome for a given seed
(aside from the known machine-dependent CPU-budget caveat; locally
we can also offer a generous/unlimited CPU budget toggle for
debugging heavy bots, clearly labelled as not ladder-faithful).

### Robot discovery and battle setup

- Scan configured directories (default: current dir, `~/robocode-
  robots` style paths, plus user-added folders) for robot jars and
  classes directories containing a robot `.properties`; list name,
  version, author from properties. Drag-and-drop a jar path, paste
  a path, recent robots. (Browser sandbox means paths are resolved
  server-side; the scan list is the picker.)
- Setup: 2+ robots (melee supported by the engine), rounds, arena
  size, gun cooling, inactivity — the `BattleConfig` knobs that
  matter, with presets (ladder access 10 rounds, ladder main 35,
  classic 800×600) and saved custom presets.
- Seed: shown, copyable, pinnable. Locally the seed is not secret;
  pinning it makes a debugging battle reproducible. "Re-run same
  seed" vs "re-run fresh seed" are both one click.
- Bundled sample robots (a mover, a shooter, a paint-demo bot) so
  first launch works with zero setup.

### Watching and debugging

- Canvas battlefield: robots with body/gun/radar colors and scan
  arc, bullets with fire-time color, name + energy labels, grid.
- Transport: play/pause, step 1 turn, step 1 round, speed
  (1–1000 TPS + flat-out), round selector, scrub bar for replay
  and for the already-run portion of a live battle.
- Paint: per-robot toggle, exactly the frame's captured ops
  (same semantics as ladder replay).
- Console: per-robot tab, follow-tail, filter; `robot_error`
  stack traces inline.
- Debug properties panel per robot; click a robot to inspect
  state (energy, headings, velocity, gun heat, score).
- Results table at battle end; save recording (`.jsonl.gz`) and
  reopen it later; event timeline markers (deaths, errors).

### Iterate loop

- **Re-run** reloads jars from disk in a fresh child process.
- **Watch mode** (slice 3): file-watch the selected jars; on
  change (debounced), auto re-run with same setup/seed. Combined
  with the user's IDE/Gradle build, this is the tight loop legacy
  Robocode had with its editor, without building an editor.
- Battle history (setup + seed + result) kept locally, one-click
  restore. Config/history under `~/.config/battle-viewer/`.

### Performance notes

Recordings are big (a 50-round battle is tens of MB of JSONL).
Live: stream and render latest frame, drop intermediate frames at
high TPS (stride), keep turn snapshots in memory for scrubbing
with a cap; beyond the cap, scrubbing reads from the teed
recording file by byte-offset index. Replay: parse streaming,
same frame store. No interpolation initially (discrete turns at
30 TPS read fine, as in legacy); optional interpolation later.

## MVP slices

Each slice is independently useful and shippable.

0. **Engine control hook + local runner CLI** (S)
   `BattleControl` pacing/pause/step; `LocalRunner` main with
   friendly args (jars/classes dirs, rounds, arena, `--seed`,
   `--tps`, recording out). Engine 1.1.0.
   Accept: headless battle at 30 TPS, pause/step via stdin,
   determinism test green, production path unchanged.
1. **Replay viewer** (M)
   Launcher + server + canvas UI; open a `.jsonl[.gz]` recording;
   transport/scrub, paint toggles, console, debug props, results.
   Accept: ladder recording and local recording both replay;
   paint frame matches ladder visualizer on the golden fixture.
2. **Live battles** (M)
   Robot scan/picker, setup screen + presets, child-process
   streaming, pause/step/speed/stop, re-run, seed pin, save
   recording, sample robots.
   Accept: fresh user goes jar-on-disk → watched battle → tweak →
   re-run without touching a terminal after launch.
3. **Dev-loop polish** (M)
   Watch mode, history, presets persistence, robot inspector,
   keyboard shortcuts, melee setup, error surfacing (bad jar,
   robot crash) in UI.
4. **Packaging** (S–M)
   Release workflow publishes `battle-viewer` jar + sha256 beside
   the engine jar; README/tutorial with screenshots. Optional
   later: `jpackage` installers (needs signing decisions).

Later, if wanted: pause-on-event breakpoints (death/scan/error),
energy/score graphs, compile-from-source for single-file robots,
download robot/recording from the ladder, Phase 2 robots behind
their flag, Electron/Tauri wrap.

## Risks / open questions

- **Renderer drift** between ladder TS and viewer JS: mitigated by
  schema contract + golden fixture; accept chrome drift.
- **Memory** on very long battles: frame cap + file index (above).
- **Windows paths/processes**: child JVM and browser-open need
  per-OS care; CI should at least build/test on Windows/macOS
  runners before calling it cross-platform.
- **Name/branding**: `battle-viewer`? Product name later; keep
  "Robocode" nominative only, as elsewhere.

## Decisions for the owner

1. Option A (local web) vs B (Swing desktop)?
2. Viewer in this repo, lockstep versioning — ok?
3. Jar-first distribution, installers later — ok?
4. Watch-mode auto re-run in scope for v1, or slice 3 as planned?
