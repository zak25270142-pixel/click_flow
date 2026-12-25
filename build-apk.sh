#!/usr/bin/env bash
# 构建脚本：项目自定位，工具链共用 tempwork/toolchain，不依赖系统 PATH
set -e
TC="/c/Users/LEGION1/Desktop/tempwork/toolchain"
export JAVA_HOME="$TC/jdk/jdk-17.0.21.1+2"
export ANDROID_HOME="$TC/sdk"
export ANDROID_SDK_ROOT="$TC/sdk"
export PATH="$JAVA_HOME/bin:$PATH"
GRADLE="$TC/gradle/gradle-8.9/bin/gradle"
PROJ="$(cd "$(dirname "$0")" && pwd)"
cd "$PROJ"
case "${1:-assembleDebug}" in
  assembleDebug)
    "$GRADLE" --no-daemon -q assembleDebug "$@"
    cp -f app/build/outputs/apk/debug/app-debug.apk "$PROJ/ClickFlow-debug.apk" 2>/dev/null || true
    mkdir -p "$PROJ/dist" && cp -f "$PROJ/ClickFlow-debug.apk" "$PROJ/dist/ClickFlow-debug.apk" 2>/dev/null || true
    ls -la "$PROJ/ClickFlow-debug.apk" 2>/dev/null || true
    ;;
  *)
    "$GRADLE" --no-daemon "$@"
    ;;
esac
