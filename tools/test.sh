#!/bin/sh
# Plain-JVM tests for the Android-free logic (no Gradle, no android.jar): compiles only the
# pure classes in src/ plus tests/, then runs PureLogicTest. Needs just a JDK (JAVA_HOME or
# javac on PATH), so CI runs it before the Android SDK setup.
#   ./tools/test.sh        or        ./build.sh test
set -e
cd "$(dirname "$0")/.."

JAVAC=${JAVA_HOME:+$JAVA_HOME/bin/javac}
JAVA=${JAVA_HOME:+$JAVA_HOME/bin/java}
[ -x "$JAVAC" ] || JAVAC=$(command -v javac || true)
[ -x "$JAVA" ] || JAVA=$(command -v java || true)
if [ -z "$JAVAC" ] || [ -z "$JAVA" ]; then
    echo "no JDK found: set JAVA_HOME or put javac/java on PATH" >&2
    exit 1
fi

PURE="src/pl/qbanin/anyautodex/Version.java \
      src/pl/qbanin/anyautodex/DexLabels.java \
      src/pl/qbanin/anyautodex/StretchRules.java \
      src/pl/qbanin/anyautodex/RtpPacket.java \
      src/pl/qbanin/anyautodex/DragStart.java \
      src/pl/qbanin/anyautodex/LongPress.java \
      src/pl/qbanin/anyautodex/Touch.java \
      src/pl/qbanin/anyautodex/FitMap.java \
      src/pl/qbanin/anyautodex/FloatingDexLogic.java \
      src/pl/qbanin/anyautodex/DexDisplayDensity.java \
      src/pl/qbanin/anyautodex/DexAutoScale.java \
      src/pl/qbanin/anyautodex/TouchFit.java \
      src/pl/qbanin/anyautodex/DexInputSize.java \
      src/pl/qbanin/anyautodex/DexDisplayCache.java \
      src/pl/qbanin/anyautodex/DexQualityDefaults.java \
      src/pl/qbanin/anyautodex/ContentRect.java \
      src/pl/qbanin/anyautodex/TouchMath.java \
      src/pl/qbanin/anyautodex/DexSnap.java \
      src/pl/qbanin/anyautodex/DexSpike.java \
      src/pl/qbanin/anyautodex/DexVoice.java \
      src/pl/qbanin/anyautodex/TaskFields.java \
      src/pl/qbanin/anyautodex/Sps.java \
      src/pl/qbanin/anyautodex/AnnexBScanner.java \
      src/pl/qbanin/anyautodex/NavGeometry.java \
      src/pl/qbanin/anyautodex/DexStart.java"
rm -rf build/test-classes
mkdir -p build/test-classes
"$JAVAC" --release 17 -nowarn -encoding UTF-8 -d build/test-classes $(find tests/android -name '*.java' | LC_ALL=C sort) $PURE \
    tests/pl/qbanin/anyautodex/PureLogicTest.java
"$JAVA" -cp build/test-classes pl.qbanin.anyautodex.PureLogicTest
