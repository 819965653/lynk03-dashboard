#!/bin/bash
# 本地/容器构建脚本：工具链在 ~/workspace/tools（JDK17 + Android SDK + Gradle 8.7）
set -e
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-$HOME/workspace/tools/jdk17}"
export GRADLE_OPTS="-Xmx512m"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/workspace/tools/android-sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
echo "sdk.dir=$ANDROID_HOME" > local.properties
# 若环境有 http_proxy，生成 Gradle 代理配置到独立 GRADLE_USER_HOME（不写入工程）
if [ -n "$https_proxy" ]; then
  export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$HOME/workspace/tools/gradle-home}"
  mkdir -p "$GRADLE_USER_HOME"
  python3 - <<'EOF'
import os, urllib.parse
u = urllib.parse.urlparse(os.environ.get('https_proxy',''))
if u.hostname:
    lines = []
    for proto in ('http','https'):
        lines.append(f"systemProp.{proto}.proxyHost={u.hostname}")
        lines.append(f"systemProp.{proto}.proxyPort={u.port}")
        if u.username: lines.append(f"systemProp.{proto}.proxyUser={urllib.parse.unquote(u.username)}")
        if u.password: lines.append(f"systemProp.{proto}.proxyPassword={urllib.parse.unquote(u.password)}")
    open(os.path.join(os.environ['GRADLE_USER_HOME'],'gradle.properties'),'w').write("\n".join(lines)+"\n")
EOF
fi
GRADLE_BIN="${GRADLE_BIN:-$HOME/workspace/tools/gradle-8.7/bin/gradle}"
if [ -x "$GRADLE_BIN" ]; then "$GRADLE_BIN" --no-daemon assembleDebug --console=plain; else ./gradlew assembleDebug --console=plain; fi
