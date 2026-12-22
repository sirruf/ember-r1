#!/bin/bash
# Builds app/libs/systemapi-stubs.jar (compileOnly): signatures of @SystemApi classes the launcher calls.
set -euo pipefail
cd "$(dirname "$0")"
JDK=${JAVA_HOME:-"$HOME/Applications/Android Studio.app/Contents/jbr/Contents/Home"}
SDK=${ANDROID_HOME:-$HOME/Library/Android/sdk}
rm -rf out && mkdir out
"$JDK/bin/javac" -source 11 -target 11 -nowarn -cp "$SDK/platforms/android-35/android.jar" -d out $(find src -name '*.java')
"$JDK/bin/jar" cf ../app/libs/systemapi-stubs.jar -C out .
rm -rf out
echo "ok: app/libs/systemapi-stubs.jar"
