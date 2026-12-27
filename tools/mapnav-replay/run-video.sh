#!/bin/sh
# 用实机录像回放定位链路。需要 ffmpeg、python3+Pillow、JDK。
# 用法：sh tools/mapnav-replay/run-video.sh <录像.mp4> <星图项目目录> <地图id fulisi|xinaya> [起始秒=0] [时长=9999] [帧率=4] [每隔几帧用一帧=1] [quiet|-] [起始世界坐标 x,y]
set -e
export LC_ALL="${LC_ALL:-C.UTF-8}"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
J="$ROOT/android/app/java/com/azp/defog"
V="$1"; PACK="$2"; ID="$3"; SS="${4:-0}"; T="${5:-9999}"; FPS="${6:-4}"; SKIP="${7:-1}"; Q="${8:--}"; SEED="${9:-}"
CACHE="${TMPDIR:-/tmp}/azp-replay-$ID.8b"
[ -f "$CACHE" ] || python3 - "$PACK" "$ID" "$CACHE" <<'PY'
import glob, os, re, sys
from PIL import Image
pack, mid, out = sys.argv[1:]
d = glob.glob(os.path.join(pack, 'maps', 'cbt3-*', mid, '6'))[0]
im = Image.new('RGB', (4096, 4096)); xy = []
for f in glob.glob(d + '/**/*.*', recursive=True):
    m = re.search(r'tile-(-?\d+)_(-?\d+)\.\w+$', f)
    if m: xy.append((int(m.group(1)), int(m.group(2)), f))
x0 = min(v[0] for v in xy); y0 = min(v[1] for v in xy)
for x, y, f in xy: im.paste(Image.open(f).convert('RGB'), ((x - x0) * 256, (y - y0) * 256))
open(out, 'wb').write(im.convert('L').tobytes())
PY
OUT="$(mktemp -d)"
javac -encoding UTF-8 -source 8 -target 8 -nowarn -d "$OUT" "$J"/vision/*.java "$J"/mapnav/*.java "$ROOT"/tools/mapnav-replay/VideoReplay.java 2>&1 | grep -v "Picked up\|warning" || true
# 旋转过的手机录像：ffmpeg 会自动转正，这里取转正后的宽高
set -- $(ffmpeg -v error -ss "$SS" -i "$V" -frames:v 1 -f image2pipe -c:v png - | python3 -c "import sys,io;from PIL import Image;print(*Image.open(io.BytesIO(sys.stdin.buffer.read())).size)")
W=$1; H=$2; CW=$((W*22/100)); CH=$((H*36/100))
ffmpeg -v error -ss "$SS" -t "$T" -i "$V" -vf "fps=$FPS,crop=$CW:$CH:0:0:exact=1" -f rawvideo -pix_fmt rgb24 - |
  java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$OUT" VideoReplay "$CACHE" 4096 "$ID" $CW $CH $W $H "$FPS" "$SS" "$SKIP" "$Q" $SEED
