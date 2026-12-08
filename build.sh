#!/bin/sh
# Build + self-test battle-engine with plain javac/java (no Maven
# downloads needed). Used locally and by CI.
# Usage: sh build.sh [filter ...] [--list] [--timeout-seconds=N]
#   Arguments go to EngineSelfTest: filters select sections by
#   name substring (see --list), each section runs under a
#   per-section timeout watchdog.
set -e
cd "$(dirname "$0")"

MAIN_OUT=build/classes
TEST_OUT=build/test-classes

mkdir -p "$MAIN_OUT" "$TEST_OUT"

echo "== compiling battle-engine (main) =="
find src/main/java -name '*.java' > build/main-sources.txt
javac --release 21 -d "$MAIN_OUT" @build/main-sources.txt

echo "== compiling battle-engine (self-test) =="
find src/test/java -name '*.java' > build/test-sources.txt
javac --release 21 -cp "$MAIN_OUT" -d "$TEST_OUT" @build/test-sources.txt

echo "== running EngineSelfTest =="
# PHASE2_ROBOTS_ENABLED=true for this test process only: the Phase 2
# protocol conformance checks need the kill-switch on (default off
# everywhere else; the gate checks spawn child JVMs with it
# unset/false/invalid to prove the off state blocks). Phase 1
# checks do not read the flag.
PHASE2_ROBOTS_ENABLED=true exec java -cp "$MAIN_OUT:$TEST_OUT" lucasslf.battle_engine.EngineSelfTest "$@"
