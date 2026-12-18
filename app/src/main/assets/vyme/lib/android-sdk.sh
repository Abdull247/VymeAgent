#!/bin/sh
# Android SDK installation shared logic: shared by scenarios/android.sh and scenarios/flutter.sh.
# Refer to "Advanced Tutorial · Compiling Android Applications in Containers".

ANDROID_CLT_URL="https://mirrors.cloud.tencent.com/AndroidSDK/commandlinetools-linux-13114758_latest.zip"
ANDROID_MIRROR="https://mirrors.cloud.tencent.com/AndroidSDK/"
ARM_TOOLS_URL="https://github.com/lzhiyong/android-sdk-tools/releases/download/35.0.2/android-sdk-tools-static-aarch64.zip"
ARM_TOOLS_PROXY_URL="https://gh-proxy.com/$ARM_TOOLS_URL"

# ── Detect JAVA_HOME of JDK: Priority 17 (AGP/Tutorial Baseline), followed by 21; distribution paths are different, candidate one by one + reverse reasoning from java ──
java_home_dir() {
    for v in 17 21; do
        for d in /usr/lib/jvm/java-$v-openjdk-* /usr/lib/jvm/java-$v-* /usr/lib/jvm/openjdk-$v* /usr/lib/jvm/java-1.$v.0-*; do
            [ -x "$d/bin/java" ] && { echo "$d"; return 0; }
        done
    done
    if command -v java >/dev/null 2>&1; then
        jp=$(readlink -f "$(command -v java)" 2>/dev/null)
        case "$jp" in */bin/java) echo "${jp%/bin/java}"; return 0 ;; esac
    fi
    return 1
}

# ── JDK package name to be installed under apt: priority 17, fallback to 21 if not found in the source (Debian 13 / Ubuntu 26.04 only 21)──
apt_jdk_pkg() {
    for p in openjdk-17-jdk-headless openjdk-21-jdk-headless; do
        if apt-cache policy "$p" 2>/dev/null | grep -q '^  Candidate: [0-9]'; then
            echo "$p"; return 0
        fi
    done
    echo "openjdk-17-jdk-headless"
}

# ── Press the package manager to return the JDK package name (apt detection 17/21; apk/dnf/yum/pacman uses their respective names). The package name of
#    apt (openjdk-17-jdk-headless) does not exist on Alpine, and direct reuse will result in "no such package". ──
jdk_pkg() {
    case "$PMGR" in
        apt) apt_jdk_pkg ;;
        apk)
            for p in openjdk17-jdk openjdk21-jdk; do
                if apk info -e "$p" >/dev/null 2>&1 || apk search -x "$p" >/dev/null 2>&1; then
                    echo "$p"; return 0
                fi
            done
            echo "openjdk17-jdk" ;;
        dnf|yum) echo "java-17-openjdk-headless" ;;
        pacman) echo "jdk17-openjdk" ;;
        *) echo "openjdk-17-jdk-headless" ;;
    esac
}

# ── Install Android SDK: cmdline-tools + sdkmanager component.
#    $1=platform version (separated by spaces, such as "36"), $2=build-tools version (separated by spaces, such as "33.0.1 35.0.0").
#    components use Tencent Cloud mirror (SDK_TEST_BASE_URL covers the sdkmanager warehouse root). Idempotent: skip if already installed. ──
install_android_sdk() {
    platforms="$1"
    buildtools="$2"
    sdk="$HOME/android/sdk"
    mkdir -p "$sdk"
    if [ ! -x "$sdk/cmdline-tools/latest/bin/sdkmanager" ]; then
        echo "Downloading Android commandline-tools..."
        (
            cd "$sdk" || exit 1
            rm -rf cmdline-tools-tmp
            curl -fL -C - -o clt.zip "$ANDROID_CLT_URL" || exit 1
            unzip -q -o clt.zip || exit 1
            mv cmdline-tools cmdline-tools-tmp || exit 1
            mkdir -p cmdline-tools/latest || exit 1
            mv cmdline-tools-tmp/* cmdline-tools/latest/ || exit 1
            rmdir cmdline-tools-tmp
            rm -f clt.zip
        ) || { echo "${C_RED}Failed to download/extract commandline-tools.${C_RESET}"; return 1; }
    fi
    jh=$(java_home_dir) || { echo "${C_RED}JDK 17 not found. Cannot continue.${C_RESET}"; return 1; }
    export JAVA_HOME="$jh"
    export ANDROID_HOME="$sdk" ANDROID_SDK_ROOT="$sdk"
    export PATH="$sdk/cmdline-tools/latest/bin:$sdk/platform-tools:$PATH"
    export SDK_TEST_BASE_URL="$ANDROID_MIRROR"
    args=""
    for p in $platforms; do args="$args \"platforms;android-$p\""; done
    for b in $buildtools; do args="$args \"build-tools;$b\""; done
    echo "Installing with sdkmanager: $args \"platform-tools\""
    eval "yes | sdkmanager --install $args \"platform-tools\"" || {
        unset SDK_TEST_BASE_URL
        echo "${C_RED}sdkmanager install failed. Check the network and retry.${C_RESET}"
        return 1
    }
    unset SDK_TEST_BASE_URL
    return 0
}

# ── aarch64 replaces the native binary in the Android SDK (Google's aapt2/adb, etc. are x86_64 and cannot run on ARM64).
#    x86_64 container is skipped (the official binary can be used directly). If the download fails, only an alarm will be issued and subsequent updates will not be blocked. ──
install_android_tools_arm64() {
    [ "$(uname -m)" = "aarch64" ] || return 0
    sdk="$HOME/android/sdk"
    [ -d "$sdk/build-tools" ] || return 0
    zip="$HOME/.vyme-cache/android-sdk-tools-static-aarch64.zip"
    mkdir -p "$HOME/.vyme-cache"
    if [ ! -f "$zip" ]; then
        echo "Downloading ARM64 native binaries (aapt2 / adb, etc.)..."
        curl -fL -o "$zip" "$ARM_TOOLS_PROXY_URL" || curl -fL -o "$zip" "$ARM_TOOLS_URL" || {
            echo "${C_YELLOW}ARM64 binary download failed. Retry in a new terminal.${C_RESET}"
            return 1
        }
    fi
    tmp="$HOME/.vyme-cache/armtools35"
    rm -rf "$tmp"
    mkdir -p "$tmp"
    unzip -q -o "$zip" -d "$tmp" || return 1
    for d in "$sdk"/build-tools/*/; do
        [ -d "$d" ] || continue
        cp -pf "$tmp"/build-tools/* "$d" 2>/dev/null
    done
    [ -d "$sdk/platform-tools" ] && cp -pf "$tmp"/platform-tools/* "$sdk/platform-tools/" 2>/dev/null
    chmod +x "$sdk"/build-tools/*/* "$sdk"/platform-tools/* 2>/dev/null
    echo "Replaced ARM64 native binaries."
    return 0
}

# ── Write Android environment variables to the container login shell, and configure Gradle’s aapt2 coverage (global, not polluting the project)──
write_android_profile() {
    sdk="$HOME/android/sdk"
    jh=$(java_home_dir)
    mkdir -p /etc/profile.d
    {
        echo "# Vyme: Android / Kotlin development environment (written by the setup tool)"
        [ -n "$jh" ] && echo "export JAVA_HOME=\"$jh\""
        echo "export ANDROID_HOME=\"$sdk\""
        echo "export ANDROID_SDK_ROOT=\"$sdk\""
        echo "export PATH=\"$sdk/cmdline-tools/latest/bin:$sdk/platform-tools:\$PATH\""
    } > /etc/profile.d/vyme-android.sh
    if [ -x "$sdk/build-tools/35.0.0/aapt2" ]; then
        mkdir -p "$HOME/.gradle"
        gp="$HOME/.gradle/gradle.properties"
        if [ -f "$gp" ]; then
            grep -v "aapt2FromMavenOverride" "$gp" > "$gp.tmp" 2>/dev/null || true
        else
            : > "$gp.tmp"
        fi
        echo "android.aapt2FromMavenOverride=$sdk/build-tools/35.0.0/aapt2" >> "$gp.tmp"
        mv "$gp.tmp" "$gp"
    fi
    # Current session available immediately
    [ -n "$jh" ] && export JAVA_HOME="$jh"
    export ANDROID_HOME="$sdk" ANDROID_SDK_ROOT="$sdk"
    export PATH="$sdk/cmdline-tools/latest/bin:$sdk/platform-tools:$PATH"
}