#!/bin/sh
# Build + smoke-test battle-viewer with plain javac/java (no Maven
# downloads needed), mirroring the engine's build.sh. Compiles the
# engine from ../src, then the viewer, then runs ViewerSelfTest.
# Also assembles build/battle-viewer-1.1.0.jar (fat jar: viewer +
# engine + web/samples resources).
# Usage: sh viewer/build.sh [test]
set -e
cd "$(dirname "$0")"
ROOT=..
VERSION=1.1.0

ENGINE_OUT=build/engine-classes
VIEWER_OUT=build/classes
TEST_OUT=build/test-classes
mkdir -p "$ENGINE_OUT" "$VIEWER_OUT" "$TEST_OUT"

echo "== compiling battle-engine (main) =="
find "$ROOT/src/main/java" -name '*.java' > build/engine-sources.txt
javac --release 21 -d "$ENGINE_OUT" @build/engine-sources.txt

echo "== compiling battle-viewer (main) =="
find src/main/java -name '*.java' > build/viewer-sources.txt
javac --release 21 -cp "$ENGINE_OUT" -d "$VIEWER_OUT" @build/viewer-sources.txt
cp -R src/main/resources/. "$VIEWER_OUT/"

echo "== assembling fat jar =="
JAR="build/battle-viewer-$VERSION.jar"
rm -rf build/fatjar
mkdir -p build/fatjar
cp -R "$ENGINE_OUT/." build/fatjar/
cp -R "$VIEWER_OUT/." build/fatjar/
printf 'Main-Class: lucasslf.battle_engine.viewer.ViewerMain\n' > build/manifest.mf
jar --create --file "$JAR" --manifest build/manifest.mf -C build/fatjar .
echo "built $JAR"

echo "== compiling battle-viewer (self-test) =="
find src/test/java -name '*.java' > build/test-sources.txt
javac --release 21 -cp "$ENGINE_OUT:$VIEWER_OUT" -d "$TEST_OUT" @build/test-sources.txt
cp -R src/test/resources/. "$TEST_OUT/"

echo "== running ViewerSelfTest =="
exec java -cp "$ENGINE_OUT:$VIEWER_OUT:$TEST_OUT" \
    lucasslf.battle_engine.viewer.ViewerSelfTest
