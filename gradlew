#!/bin/sh
# Minimal wrapper launcher (generated manually; standard wrapper jar)
APP_HOME=$(cd "$(dirname "$0")" && pwd)
JAVA_HOME=${JAVA_HOME:-$HOME/workspace/tools/jdk17}
exec "$JAVA_HOME/bin/java" -Xmx384m -classpath "$APP_HOME/gradle/wrapper/gradle-wrapper.jar" org.gradle.wrapper.GradleWrapperMain "$@"
