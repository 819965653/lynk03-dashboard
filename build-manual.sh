#!/bin/bash
# 无 Gradle 手动构建（容器内存紧张时用）：aapt2 + kotlinc + d8 + apksigner
set -e
cd "$(dirname "$0")"
TOOLS="${TOOLS:-$HOME/workspace/tools}"
export JAVA_HOME="${JAVA_HOME:-$TOOLS/jdk17}"
export PATH="$JAVA_HOME/bin:$PATH"
BT="$TOOLS/android-sdk/build-tools/30.0.3"
ANDROID_JAR="$TOOLS/android-sdk/platforms/android-30/android.jar"
OUT=app/build/manual
mkdir -p "$OUT/gen" "$OUT/dex" "$OUT/res"
# 1) 资源+清单 -> 未签名 APK
#    AGP 8 不允许源码 manifest 写 package 属性（包名由 build.gradle 的 namespace 提供）；
#    手动 aapt2 打包需要它，故生成临时清单副本注入 package，不改动源码清单。
PKG="com.ak.lynk03dash"
TMP_MANIFEST="$OUT/AndroidManifest.xml"
sed "s|<manifest |<manifest package=\"$PKG\" |" app/src/main/AndroidManifest.xml > "$TMP_MANIFEST"
"$BT/aapt2" compile --dir app/src/main/res -o "$OUT/res"
"$BT/aapt2" link -o "$OUT/app-unsigned.apk" -I "$ANDROID_JAR" \
  --manifest "$TMP_MANIFEST" --java "$OUT/gen" \
  --min-sdk-version 26 --target-sdk-version 30 "$OUT"/res/*.flat
# 生成调试 token 源码（.dash-token 不入 git，见 .gitignore）
mkdir -p "$OUT/gen-src"
TOKEN_VAL=$(cat .dash-token 2>/dev/null || echo "")
cat > "$OUT/gen-src/DebugToken.kt" <<EOF
package com.ak.lynk03dash
object DebugToken { const val VALUE = "$TOKEN_VAL" }
EOF
# 2) Kotlin -> jar（含 stdlib）；先编译 aapt2 生成的 R.java
mkdir -p "$OUT/gen-classes"
"$JAVA_HOME/bin/javac" --release 8 -cp "$ANDROID_JAR" -d "$OUT/gen-classes" $(find "$OUT/gen" -name "*.java")
JAVA_OPTS="-Xmx320m" "$TOOLS/kotlinc/bin/kotlinc" \
  app/src/main/java/com/ak/lynk03dash/*.kt "$OUT/gen-src/DebugToken.kt" \
  -cp "$ANDROID_JAR:$OUT/gen-classes:libs/shizuku-api.jar:libs/shizuku-provider.jar:libs/shizuku-aidl.jar:libs/shizuku-shared.jar" -include-runtime -jvm-target 1.8 -d "$OUT/classes.jar"
(cd "$OUT/gen-classes" && zip -q ../classes.jar $(find . -name "*.class"))
# 3) dex
JAVA_OPTS="-Xmx320m" "$BT/d8" --lib "$ANDROID_JAR" --min-api 26 \
  --output "$OUT/dex" "$OUT/classes.jar" libs/shizuku-api.jar libs/shizuku-provider.jar libs/shizuku-aidl.jar libs/shizuku-shared.jar
# 4) 合并 dex、对齐、debug 签名
cp "$OUT/app-unsigned.apk" "$OUT/app.apk"
(cd "$OUT/dex" && zip -q ../app.apk classes.dex)
"$BT/zipalign" -f 4 "$OUT/app.apk" "$OUT/app-aligned.apk"
if [ ! -f "$OUT/debug.keystore" ]; then
  "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$OUT/debug.keystore" -storepass android \
    -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
mkdir -p app/build/outputs/apk/debug
JAVA_OPTS="-Xmx256m" "$BT/apksigner" sign --ks "$OUT/debug.keystore" --ks-pass pass:android \
  --key-pass pass:android --out app/build/outputs/apk/debug/app-debug.apk "$OUT/app-aligned.apk"
ls -lh app/build/outputs/apk/debug/app-debug.apk
