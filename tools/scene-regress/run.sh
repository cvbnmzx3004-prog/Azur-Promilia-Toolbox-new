#!/bin/sh
# 界面识别回归（纯 Java，不需要 Android SDK）。用法：
#   sh tools/scene-regress/run.sh <截图目录> [--gen android/app/assets/scenes/default.txt]
# 截图目录里要有 labels.txt（见 tools/scene-regress/labels.example.txt）。
set -e
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
J="$ROOT/android/app/java/com/azp/defog"
OUT="$(mktemp -d)"
javac -encoding UTF-8 -source 8 -target 8 -nowarn -d "$OUT" "$J"/vision/*.java "$ROOT"/tools/scene-regress/SceneRegress.java
LC_ALL=C.UTF-8 java -Dfile.encoding=UTF-8 -Dsun.jnu.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$OUT" SceneRegress "$@"
