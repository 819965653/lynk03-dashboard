#!/bin/bash
# 下载模拟测试依赖 jar 到 tools/lib（约 199MB，已 gitignore，不入库）
# 来源：Maven Central
set -e
cd "$(dirname "$0")/.."
LIB=${SIM_LIB:-$(pwd)/tools/lib}
mkdir -p "$LIB"
cd "$LIB"

M=https://repo1.maven.org/maven2
get() { # $1=url  $2=输出文件名
  if [ -f "$2" ]; then echo "已存在 $2"; return; fi
  echo "下载 $2 ..."
  curl -fL --retry 3 -o "$2" "$1"
}

get "$M/org/jetbrains/kotlin/kotlin-compiler/1.9.0/kotlin-compiler-1.9.0.jar"        kotlin-compiler-1.9.0.jar
get "$M/org/jetbrains/kotlin/kotlin-stdlib/1.9.0/kotlin-stdlib-1.9.0.jar"            kotlin-stdlib-1.9.0.jar
get "$M/org/jetbrains/kotlin/kotlin-reflect/1.9.0/kotlin-reflect-1.9.0.jar"          kotlin-reflect-1.9.0.jar
get "$M/org/jetbrains/kotlin/kotlin-script-runtime/1.9.0/kotlin-script-runtime-1.9.0.jar" kotlin-script-runtime-1.9.0.jar
get "$M/org/jetbrains/intellij/deps/trove4j/1.0.20200330/trove4j-1.0.20200330.jar"   trove4j-1.0.20200330.jar
get "$M/org/jetbrains/annotations/13.0/annotations-13.0.jar"                         annotations-13.0.jar
get "$M/org/robolectric/android-all/11-robolectric-6757853/android-all-11-robolectric-6757853.jar" android-all-11.jar

echo "完成：$(ls -lh "$LIB" | tail -n +2 | awk '{print $9, $5}' | tr '\n' ' ')"
