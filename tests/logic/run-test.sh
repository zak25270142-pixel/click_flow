#!/usr/bin/env bash
# 本地 JVM 逻辑测试（纯逻辑，不连接手机）
set -e
TC="C:/Users/LEGION1/Desktop/tempwork/toolchain"
JAVA="$TC/jdk/jdk-17.0.21.1+2/bin/java.exe"
ROOT="$(cd "$(dirname "$0")/../.." && pwd -W)"
HERE="$(cd "$(dirname "$0")" && pwd -W)"
STDLIB="$TC/gradle/gradle-8.9/lib/kotlin-stdlib-1.9.23.jar"
ANDROID="$TC/sdk/platforms/android-34/android.jar"
mkdir -p "$HERE/out"
"$JAVA" -cp "$TC/gradle/gradle-8.9/lib/*;$ANDROID" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -classpath "$STDLIB;$ANDROID" -d "$HERE/out" \
  "$ROOT/app/src/main/java/com/clickflow/app/Flow.kt" \
  "$ROOT/app/src/main/java/com/clickflow/app/CardRules.kt" \
  "$HERE/LogicTest.kt"
"$JAVA" -cp "$HERE/out;$STDLIB;$ANDROID" LogicTestKt
