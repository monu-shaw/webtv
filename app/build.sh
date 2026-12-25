#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "$0")"

# Prefer an explicitly configured toolchain; support the local setup used here.
if [[ -z "${JAVA_HOME:-}" && -x .tools/jdk/bin/java ]]; then
    export JAVA_HOME="$PWD/.tools/jdk"
fi
if [[ -z "${ANDROID_HOME:-}" && -d "$HOME/Android/Sdk" ]]; then
    export ANDROID_HOME="$HOME/Android/Sdk"
fi
if [[ $# -eq 0 ]]; then
    set -- :tv:assembleDebug :phone:assembleDebug :core:testDebugUnitTest :tv:lintDebug :phone:lintDebug
fi
if [[ -x .tools/gradle-9.1.0/bin/gradle ]]; then
    exec .tools/gradle-9.1.0/bin/gradle "$@" --console=plain
fi
exec ./gradlew "$@" --console=plain
