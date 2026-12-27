#!/bin/sh
# 编译并运行识别框架 / 体力计算的自检（纯 Java，不需要 Android SDK）。
# 用法：在仓库根目录执行  sh tools/selftest/run.sh
set -e
export LC_ALL="${LC_ALL:-C.UTF-8}"     # 文件名有中文，locale 是 C 时 javac 会报错
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
J="$ROOT/android/app/java/com/azp/defog"
OUT="$(mktemp -d)"
javac -encoding UTF-8 -source 8 -target 8 -nowarn -d "$OUT" \
  "$J"/vision/*.java \
  "$J"/stamina/Stamina.java "$J"/stamina/StaminaState.java "$J"/stamina/StaminaMath.java \
  "$J"/stamina/StaminaValidator.java "$J"/stamina/StaminaTracker.java "$J"/stamina/StaminaTask.java \
  "$J"/stamina/StaminaFlow.java \
  "$J"/stamina/ProcProbe.java "$J"/stamina/CloseWatch.java \
  "$J"/overlay/HudGeometry.java "$J"/overlay/HudData.java \
  "$J"/stamina/StripReader.java \
  "$J"/mapnav/*.java \
  "$ROOT"/tools/selftest/SelfTest.java "$ROOT"/tools/selftest/SceneTests.java "$ROOT"/tools/selftest/HudTests.java "$ROOT"/tools/selftest/MapnavTests.java "$ROOT"/tools/selftest/FogTests.java "$ROOT"/tools/selftest/CloseTests.java "$ROOT"/tools/selftest/MapPackTests.java "$ROOT"/tools/selftest/BigMapTests.java "$ROOT"/tools/selftest/ImportTests.java "$ROOT"/tools/selftest/MapUxTests.java "$ROOT"/tools/selftest/FlightTests.java
java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$OUT" SelfTest
