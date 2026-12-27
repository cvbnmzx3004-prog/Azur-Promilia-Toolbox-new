#!/bin/sh
# 编译并运行回放工具。用法：sh tools/mapnav-replay/run.sh proxy 大地图.jpg 标定小地图.jpg 小地图1.jpg ...
#                       sh tools/mapnav-replay/run.sh odo 帧目录 每帧间隔秒
set -e
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
J="$ROOT/android/app/java/com/azp/defog"
OUT="$(mktemp -d)"
javac -encoding UTF-8 -source 8 -target 8 -nowarn -d "$OUT" "$J"/vision/*.java "$J"/mapnav/*.java "$ROOT"/tools/mapnav-replay/Replay.java 2>&1 | grep -v "Picked up\|warning" || true
java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$OUT" Replay "$@"
