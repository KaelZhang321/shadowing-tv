#!/bin/bash
# 纯 Java 核心层单元测试：javac 编译 core + tests -> JUnit 4 运行（不依赖 Android / Gradle）
set -e
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
OUT=build/jvm-test
rm -rf "$OUT" && mkdir -p "$OUT/classes" "$OUT/test-classes"
JUNIT="$HOME/.m2/repository/junit/junit/4.12/junit-4.12.jar"
HAMCREST="$HOME/.m2/repository/org/hamcrest/hamcrest-core/1.3/hamcrest-core-1.3.jar"
CP="$JUNIT:$HAMCREST"
echo "[1/3] javac core (--release 8)"
javac -encoding UTF-8 --release 8 -Xlint:all,-serial -d "$OUT/classes" $(find app/src/core -name '*.java')
echo "[2/3] javac tests"
javac -encoding UTF-8 --release 8 -cp "$OUT/classes:$CP" -d "$OUT/test-classes" $(find tests -name '*.java')
echo "[3/3] JUnitCore"
java -cp "$OUT/classes:$OUT/test-classes:$CP" org.junit.runner.JUnitCore \
  com.fubao.shadow.core.DataTest com.fubao.shadow.core.PracticeTest \
  com.fubao.shadow.core.ShadowScoreTest com.fubao.shadow.core.VoiceCommandsTest \
  com.fubao.shadow.core.ReviewQueueTest com.fubao.shadow.core.PlanTest
