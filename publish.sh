#!/usr/bin/env bash
# 把最近一次构建的 APK 复制到 dist/ 并（可选）重启局域网下载服务
# 用法：bash publish.sh          -> 只复制
#       bash publish.sh serve    -> 复制并以 8123 端口服务 dist/
set -e
PROJ="$(cd "$(dirname "$0")" && pwd)"
cp -f "$PROJ/ClickFlow-debug.apk" "$PROJ/dist/ClickFlow-debug.apk"
echo "已更新 dist/ClickFlow-debug.apk"
if [ "${1:-}" = "serve" ]; then
  python -m http.server 8123 --bind 0.0.0.0 --directory "$PROJ/dist"
fi
