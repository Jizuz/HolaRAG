#!/usr/bin/env bash
# 构建本地 MinIO 镜像（官方二进制 + sha256 校验）。
#
# 单连接下载官方二进制在本机只有 ~40KB/s，113MB 要跑几十分钟；
# 这里用 12 路 HTTP Range 并行拉取，实测提速到 ~450KB/s。
#
# 用法：./build-local-image.sh [版本]
#   版本默认 RELEASE.2025-04-22T22-12-26Z
set -euo pipefail

VERSION="${1:-RELEASE.2025-04-22T22-12-26Z}"
ASSET="minio.linux-amd64.${VERSION}"
BASE="https://github.com/minio/minio/releases/download/${VERSION}"
WORKDIR="$(cd "$(dirname "$0")" && pwd)"
CHUNKS=12

cd "$WORKDIR"
rm -f minio.part.* minio

echo "== 取资产大小 =="
SIZE=$(curl -s -m 20 "https://api.github.com/repos/minio/minio/releases/tags/${VERSION}" \
  | python3 -c "
import json,sys
d=json.load(sys.stdin)
for a in d['assets']:
    if a['name']=='${ASSET}':
        print(a['size']); break
")
echo "   ${ASSET} = ${SIZE} 字节"

echo "== 并行分片下载 =="
CHUNK=$(( (SIZE + CHUNKS - 1) / CHUNKS ))
for i in $(seq 0 $((CHUNKS-1))); do
  START=$(( i * CHUNK ))
  END=$(( START + CHUNK - 1 ))
  [ "$END" -ge "$SIZE" ] && END=$((SIZE-1))
  curl -sL --retry 3 --retry-delay 1 -r "${START}-${END}" \
    -o "minio.part.$(printf %02d "$i")" "${BASE}/${ASSET}" &
done
wait
cat minio.part.* > minio
rm -f minio.part.*

echo "== 校验 sha256 =="
curl -sL -m 20 -o minio.sha256sum "${BASE}/${ASSET}.sha256sum"
EXPECT=$(awk '{print $1}' minio.sha256sum)
ACTUAL=$(shasum -a 256 minio | awk '{print $1}')
if [ "$EXPECT" != "$ACTUAL" ]; then
  echo "校验不通过：期望 $EXPECT，实际 $ACTUAL" >&2
  exit 1
fi
echo "   校验通过 ${ACTUAL}"

chmod +x minio
echo "== 构建镜像 =="
docker build -t "minio/minio:${VERSION}" -t minio/minio:latest .
echo "完成：minio/minio:${VERSION}"
