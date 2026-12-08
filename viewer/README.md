# battle-viewer

Local battle visualizer and runner for robot development: pick
robots from disk, run a battle on your own machine, watch it live,
use paint/console/debug output to debug, tweak, re-run. No account,
no ladder, no network beyond localhost.

This is slices 1–3 of `docs/local-visualizer-plan.md` (replay
viewer, live battles, dev-loop polish). Packaging/release wiring
is slice 4.

## Run

```sh
java -jar battle-viewer-1.1.0.jar            # opens the browser
java -jar battle-viewer-1.1.0.jar --no-open  # just print the URL
java -jar battle-viewer-1.1.0.jar replay battle.jsonl.gz
```

The launcher binds `127.0.0.1` on a free port and prints a URL
with a random per-launch token; every request needs that token.
Requires a JDK 21 (sample robots are compiled at runtime; your own
robot jars only need the JRE half).

First launch with zero setup: **Sample robots** builds three
bundled bots (a mover, a shooter, a paint-demo) into
`~/.config/battle-viewer/samples/`. Pick two, Run.

## What it does

- **Live battles** — scan folders for robot jars (name/version/
  author from `.properties`; bad jars are reported, not hidden),
  pick 2+ robots (copies count for mirror/melee), set rounds,
  arena, gun cooling, inactivity, seed (shown, copyable, pinnable),
  presets (ladder access/main, classic, plus your own saved ones).
  Battles run in a child JVM; re-run always reloads jar bytes from
  disk. Save the recording as `.jsonl[.gz]`.
- **Replay** — open any recording `.jsonl[.gz]` by server-side
  path; same renderer and transport as live.
- **Watching/debugging** — canvas arena with body/gun/radar/scan
  colors, bullet trails and explosions, name+energy labels;
  play/pause, step 1/10 turns, next round, round selector, scrub
  bar (including the already-run part of a live battle), speed
  1–1000 TPS or flat out; per-robot paint toggles (exactly the
  frame's captured ops); console with per-robot/text filters,
  `robot_error` stack traces inline; debug-properties panel;
  results table; click a robot (canvas or table) to inspect it.
- **Iterate loop** — watch mode auto re-runs (same seed) when a
  selected jar changes on disk, debounced; battle history and
  presets persist in `~/.config/battle-viewer/`; keyboard
  shortcuts (space, ←/→, shift+→, R, L, 1–9).
- **Error surfacing** — bad jars, missing paths, and child-process
  crashes (exit code + stderr tail) show in the UI.

Local trust model: only run robot jars you trust. Local battles
are not sandboxed — there is no upload scanner, `java.io.File*` is
allowed for legacy data-file robots, and a jar runs with your file
access, so a jar from an untrusted source can read and write files
on your machine. The seed is not secret locally — that is the
point of pinning it.

## Headless runner

```sh
java -jar battle-viewer-1.1.0.jar runner a.jar b.jar \
    [--rounds N] [--width N] [--height N] [--seed N] [--tps N] \
    [--gun-cooling X] [--inactivity N] [--cpu-budget MS] \
    [--recording out.jsonl[.gz]] [--stream] [--paused]
```

Without `--stream`, stdout is the result table; with it, stdout is
the recording JSON Lines. Control commands on stdin, one per line:
`pause`, `resume`, `step [n]`, `speed <tps>` (0 = flat out),
`stop`.

## Build

```sh
sh viewer/build.sh   # javac only: engine + viewer + fat jar + smoke test
```

Or Maven: `mvn -f viewer/pom.xml package` (depends on
`battle-engine` 1.1.0, lockstep version; shade produces the fat
jar). The viewer is a separate artifact on purpose: viewer code
must never enter the engine jar, which runs untrusted robots in
the production sandbox and stays zero-dependency.

The canvas renderer is a vanilla-JS port of the ladder's
`BattleVisualizer.tsx`; the recording schema
(`docs/recording-schema.md`) plus the golden fixture in
`viewer/src/test/resources/golden.jsonl` are the shared contract.
