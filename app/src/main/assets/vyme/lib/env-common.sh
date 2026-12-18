#!/bin/sh
# Vyme Agent container environment public library: package manager detection, package name mapping, version detection, image source replacement, scenario definition and installation.
#
# is sourced by the container environment script provision.sh - its two entrances (the initialization menu when entering the terminal for the first time, the `vyme` command
# Open the environment installation menu) to share this library. The logic is concentrated here, and changing one entry to two entries will take effect at the same time. If the package list/installation logic is changed
# And the existing equipment needs to be re-initialized, and LinuxContainerEngine.PROVISION_VERSION needs to be synchronized.

# Public library directory: used to locate android-sdk.sh and scenarios/. Passed in after provision.sh sets SELF_DIR before source;
# Fall back to ~/.vyme/lib when sourcing alone.
: "${VYME_LIB_DIR:=${HOME:-/root}/.vyme/lib}"

# Multiple mirror candidates (sorted by priority, automatic detection and skipping when changing sources are unavailable; Alibaba Cloud puts 403 at the end of all server access, and detection will be skipped)
MIRRORS="mirrors.huaweicloud.com mirrors.tuna.tsinghua.edu.cn mirrors.ustc.edu.cn mirrors.cloud.tencent.com mirrors.aliyun.com"
MIRROR=""
# Basic tools (not involved in custom check, always installed): git/ripgrep is the foundation of AI workflow and version management, and bash/curl is a universal dependency
BASE_PKGS="bash curl ripgrep git"

# ── Diagnostic log: Write to $HOME/.vyme/provision.log visible to the host (/root/.vyme in the container is bound to the App private directory).
# When the terminal PTY cannot be started or is stuck, the "Container Diagnosis" on the App side will enter the end of this file into the log to determine which step the script has been executed.
# Does the menu pop up? If it exceeds 256KB, only the last 64KB is reserved to avoid infinite growth caused by appending a line every time you enter the terminal. All fail silently, without blocking initialization.
LOG_FILE="$HOME/.vyme/provision.log"
plog() {
    [ -n "$HOME" ] || return 0
    printf '%s %s\n' "$(date '+%Y-%m-%d %H:%M:%S' 2>/dev/null)" "$*" >> "$LOG_FILE" 2>/dev/null || return 0
    sz=$(wc -c < "$LOG_FILE" 2>/dev/null || echo 0)
    if [ "$sz" -gt 262144 ] 2>/dev/null; then
        tail -c 65536 "$LOG_FILE" > "$LOG_FILE.tmp" 2>/dev/null && mv "$LOG_FILE.tmp" "$LOG_FILE" 2>/dev/null
    fi
    return 0
}

# ──Terminal menu color matching──
C_BOLD=$(printf '\033[1m')
C_CYAN=$(printf '\033[36m')
C_YELLOW=$(printf '\033[33m')
C_GREEN=$(printf '\033[32m')
C_RED=$(printf '\033[31m')
C_DIM=$(printf '\033[2m')
C_RESET=$(printf '\033[0m')

# ── Package manager detection: Execute once before menu, shared by installation/manifest ──
detect_pmgr() {
    if command -v apk >/dev/null 2>&1; then
        PMGR=apk
    elif command -v apt-get >/dev/null 2>&1; then
        PMGR=apt
    elif command -v dnf >/dev/null 2>&1; then
        PMGR=dnf
    elif command -v yum >/dev/null 2>&1; then
        PMGR=yum
    elif command -v pacman >/dev/null 2>&1; then
        PMGR=pacman
    else
        PMGR=
    fi
}

# ── Install a batch of packages through the package manager──
pkg_add() {
    case "$PMGR" in
        apk)
            apk update
            apk add --no-cache "$@"
            ;;
        apt)
            export DEBIAN_FRONTEND=noninteractive
            apt-get update -y
            apt-get install -y "$@"
            ;;
        dnf) dnf install -y "$@" ;;
        yum) yum install -y "$@" ;;
        pacman) pacman -Sy --noconfirm "$@" ;;
        *)
            echo "Unsupported package manager (apk/apt-get/dnf/yum/pacman)" >&2
            return 1
            ;;
    esac
}

# ── Detect available openjdk package names under apt (trixie only 21/25, no 17, bookworm defaults to 17; LTS 21 is preferred)──
apt_java_headless() {
    for p in openjdk-21-jdk-headless openjdk-17-jdk-headless; do
        if apt-cache policy "$p" 2>/dev/null | grep -q '^  Candidate: [0-9]'; then
            echo "$p"
            return 0
        fi
    done
    echo "openjdk-17-jdk-headless"
}

# ── Runtime → Package name mapping under the current package manager (customized installation list and installation are shared) ──
runtime_pkgs() {
    case "$PMGR:$1" in
        apk:node)    echo "nodejs npm" ;;
        apk:python)  echo "python3 py3-pip" ;;
        apk:java)    echo "openjdk17-jdk" ;;
        apk:go)      echo "go" ;;
        apt:node)    echo "nodejs npm" ;;
        apt:python)  echo "python3 python3-pip python3-venv" ;;
        apt:java)    echo "$(apt_java_headless)" ;;
        apt:go)      echo "golang-go" ;;
        dnf:node|yum:node)     echo "nodejs npm" ;;
        dnf:python|yum:python) echo "python3 python3-pip" ;;
        dnf:java|yum:java)     echo "java-17-openjdk-headless" ;;
        dnf:go|yum:go)         echo "golang" ;;
        pacman:node)   echo "nodejs npm" ;;
        pacman:python) echo "python python-pip" ;;
        pacman:java)   echo "jdk17-openjdk" ;;
        pacman:go)     echo "go" ;;
        apk:rust)      echo "rust cargo" ;;
        apk:php)       echo "php83 composer" ;;
        apt:rust)      echo "rustc cargo" ;;
        apt:php)       echo "php-cli composer" ;;
        dnf:rust|yum:rust) echo "rust cargo" ;;
        dnf:php)           echo "php-cli composer" ;;
        yum:php)           echo "php-cli" ;;
        pacman:rust)   echo "rust" ;;
        pacman:php)    echo "php composer" ;;
    esac
}

# ── List the available versions of a package in the warehouse (one per line, latest first; retain the complete version string for installation and fixation; return empty on failure)──
pkg_versions() {
    pkg="$1"
    case "$PMGR" in
        # apk search -v output is "package name-version-description..." and -e will hit provides similar packages (such as nodejs-current),
        # Use "package name-number" to filter to only get the real package rows, and then get the version in the first column; multi-source/multi-warehouse rows are deduplicated in version order (latest first)
        apk) apk search -e -v "$pkg" 2>/dev/null | grep -E "^$pkg-[0-9]" | sed -n "s/^$pkg-//p" | awk '{print $1}' | sort -Vu -r ;;
        # madison has no header, the first row is the data; multiple sources/warehouses will have multiple rows, and deduplication will be done in version order (latest first)
        apt) apt-cache madison "$pkg" 2>/dev/null | awk -F'|' '{gsub(/^ +| +$/, "", $2); print $2}' | sort -Vu -r ;;
        dnf) dnf list available --showduplicates "$pkg" 2>/dev/null | awk 'NR>2 {print $2}' | sort -Vu -r ;;
        yum) yum list available "$pkg" 2>/dev/null | awk 'NR>2 {print $2}' | sort -Vu -r ;;
        pacman) pacman -Si "$pkg" 2>/dev/null | sed -n 's/^Version *: //p' ;;
    esac
}

# ── Candidate major version package detection: java/php does not lock a single version, and lists the main version packages that are actually available in the warehouse (latest first); other runtime single packages──
runtime_candidates() {
    case "$PMGR:$1" in
        # apk search outputs "package name-version", which cannot be used directly; it is changed to a known candidate list + precise existence verification, and the pure package name is output
        apk:java)
            for p in openjdk25-jdk openjdk21-jdk openjdk17-jdk openjdk11-jdk openjdk8-jdk; do
                [ -n "$(pkg_versions "$p" | head -1)" ] && echo "$p"
            done
            ;;
        apt:java)  apt-cache search '^openjdk-[0-9]*-jdk-headless$' 2>/dev/null | awk '{print $1}' | sort -V -r ;;
        dnf:java|yum:java)
            for p in java-21-openjdk-headless java-17-openjdk-headless; do
                [ -n "$(pkg_versions "$p" | head -1)" ] && echo "$p"
            done
            ;;
        pacman:java)
            for p in jdk21-openjdk jdk17-openjdk jdk-openjdk; do
                [ -n "$(pkg_versions "$p" | head -1)" ] && echo "$p"
            done
            ;;
        apk:php)
            for p in php84 php83 php82; do
                [ -n "$(pkg_versions "$p" | head -1)" ] && echo "$p"
            done
            ;;
        apt:php)
            for p in php8.4-cli php8.3-cli php8.2-cli; do
                [ -n "$(pkg_versions "$p" | head -1)" ] && echo "$p"
            done
            ;;
        *)
            echo "$(runtime_pkgs "$1" | awk '{print $1}')"
            ;;
    esac
}

# ── Runtime main package version number (for display, take the default candidate, remove the -rN suffix of apk)──
runtime_ver() {
    pkg_versions "$(runtime_candidates "$1" | head -1)" | head -1 | sed 's/-r[0-9]*$//'
}

# ── Update software package index (pre-step for version detection and installation)──
pkg_update() {
    case "$PMGR" in
        apk) apk update ;;
        apt) apt-get update -y ;;
        dnf) dnf makecache -y ;;
        yum) yum makecache -y ;;
        pacman) pacman -Sy --noconfirm ;;
    esac
}

# ── Candidate major version selection: List the available major version packages (pure package names), single-select a serial number (return/illegal input will fall back to the first one); the result is written $PICKED_PKG ──
pick_candidate() {
    PICKED_PKG=""
    cands=$(runtime_candidates "$1")
    [ -z "$cands" ] && return 1
    n=1
    for c in $cands; do
        echo "    $n) $c"
        n=$((n + 1))
    done
    printf "Pick a major version (number): "
    read ans
    case "$ans" in
        ""|*[!0-9]*) PICKED_PKG=$(echo "$cands" | head -1) ;;
        *) PICKED_PKG=$(echo "$cands" | sed -n "${ans}p" | head -1) ;;
    esac
    [ -z "$PICKED_PKG" ] && PICKED_PKG=$(echo "$cands" | head -1)
}

# ── Runtime main package name (customized installation will give priority to the selected candidate package, and fall back to the default candidate if not selected) ──
pkg_for() {
    case "$1" in
        node)   [ -n "$node_pkg" ] && echo "$node_pkg" || runtime_candidates node | head -1 ;;
        python) [ -n "$python_pkg" ] && echo "$python_pkg" || runtime_candidates python | head -1 ;;
        java)   [ -n "$java_pkg" ] && echo "$java_pkg" || runtime_candidates java | head -1 ;;
        go)     [ -n "$go_pkg" ] && echo "$go_pkg" || runtime_candidates go | head -1 ;;
        rust)   [ -n "$rust_pkg" ] && echo "$rust_pkg" || runtime_candidates rust | head -1 ;;
        php)    [ -n "$php_pkg" ] && echo "$php_pkg" || runtime_candidates php | head -1 ;;
    esac
}

# ── The main package version number has been selected during runtime (for display)──
ver_for() {
    pkg_versions "$(pkg_for "$1")" | head -1 | sed 's/-r[0-9]*$//'
}

# ── Runtime installation package list (selected candidate main package + subsidiary package)──
runtime_install() {
    rest=$(runtime_pkgs "$1" | awk '{$1=""; sub(/^ /, ""); print}')
    if [ -n "$rest" ]; then
        echo "$(pkg_for "$1") $rest"
    else
        pkg_for "$1"
    fi
}

# ── One line of the installation list: name → package list (v version, when detected; display without the -rN suffix of apk)──
plan_line() {
    line="    · $1 → $2"
    if [ -n "$3" ]; then
        disp=$(echo "$3" | sed 's/-r[0-9]*$//')
        line="$line (v$disp)"
    fi
    echo "$line"
}

# ── y/N query: $1 prompt, $2 default value (y/n), $3 version number (optional); answer y returns 0, n returns 1 ──
ask_yn() {
    def="$2"
    while :; do
        if [ "$def" = "y" ]; then
            printf "%s (install by default) [Y/n]: " "$1"
        else
            printf "%s (skip by default) [y/N]: " "$1"
        fi
        read ans
        [ -z "$ans" ] && ans="$def"
        case "$ans" in
            y|Y) return 0 ;;
            n|N) return 1 ;;
            *) echo "  Please enter y or n" ;;
        esac
    done
}

# ── List the installation list and confirm: $1 is a space-separated runtime list (can be empty); entering y returns 0, and the rest returns 1 ──
show_plan() {
    echo ""
    echo "══════════════ Install plan ══════════════"
    echo "  Base tools: $BASE_PKGS"
    runtimes="$1"
    if [ -n "$runtimes" ]; then
        echo "  Runtimes:"
        for r in $runtimes; do
            case "$r" in
                node)   plan_line "Node.js" "$(runtime_install node)" "$(ver_for node)" ;;
                python) plan_line "Python 3" "$(runtime_install python)" "$(ver_for python)" ;;
                java)   plan_line "Java" "$(runtime_install java)" "$(ver_for java)" ;;
                go)     plan_line "Go" "$(runtime_install go)" "$(ver_for go)" ;;
                rust)   plan_line "Rust" "$(runtime_install rust)" "$(ver_for rust)" ;;
                php)    plan_line "PHP" "$(runtime_install php)" "$(ver_for php)" ;;
            esac
        done
    else
        echo "  Runtimes: (none selected, base tools only)"
    fi
    echo "══════════════════════════════════════"
    printf "  Enter y to install, any other key to go back: "
    read ans
    [ "$ans" = "y" ] || [ "$ans" = "Y" ]
}

# ── Source change interaction: List image candidates for single selection (1 = automatic detection, middle = specified image, last = no source change), execute source change after selection ──
ask_mirror() {
    echo ""
    echo "Choose a software mirror:"
    echo "    1) Auto-detect (recommended)"
    n=2
    for m in $MIRRORS; do
        echo "    $n) $m"
        n=$((n + 1))
    done
    echo "    0) Keep the default mirror"
    printf "Enter a number (Enter = 1): "
    read ans
    case "$ans" in
        ""|*[!0-9]*|1)
            pick_mirror
            ;;
        0)
            echo "Keeping the default mirror."
            return 0
            ;;
        *)
            MIRROR=$(echo "$MIRRORS" | awk -v i="$((ans - 1))" '{print $i}')
            [ -z "$MIRROR" ] && { echo "Invalid number, using auto-detect."; pick_mirror; }
            ;;
    esac
    setup_mirror
}

# ── Customized installation: When running, check the items one by one, the basic tools are always installed, and execute after the list is confirmed ──
# Return: 0=Complete 1=Installation failed 2=User canceled (unconfirmed list)
install_custom() {
    echo ""
    echo "Custom install will add base tools ($BASE_PKGS) plus the runtimes you pick."
    echo ""
    ask_mirror
    echo "Updating package lists..."
    pkg_update || { echo "${C_RED}Failed to update package lists. Check the network and retry.${C_RESET}"; return 1; }
    echo ""
    echo "Choose the packages to install"
    runtimes=""
    node_pkg=""; python_pkg=""; java_pkg=""; go_pkg=""; rust_pkg=""; php_pkg=""
    if ask_yn "Install Node.js?" y; then
        echo "  Available Node.js major versions:"
        pick_candidate node
        node_pkg=$PICKED_PKG
        runtimes="$runtimes node"
    fi
    if ask_yn "Install Python 3?" y; then
        echo "  Available Python 3 major versions:"
        pick_candidate python
        python_pkg=$PICKED_PKG
        runtimes="$runtimes python"
    fi
    if ask_yn "Install Java?" n; then
        echo "  Available Java major versions:"
        pick_candidate java
        java_pkg=$PICKED_PKG
        runtimes="$runtimes java"
    fi
    if ask_yn "Install Go?" n; then
        echo "  Available Go major versions:"
        pick_candidate go
        go_pkg=$PICKED_PKG
        runtimes="$runtimes go"
    fi
    if ask_yn "Install Rust?" n; then
        echo "  Available Rust major versions:"
        pick_candidate rust
        rust_pkg=$PICKED_PKG
        runtimes="$runtimes rust"
    fi
    if ask_yn "Install PHP?" n; then
        echo "  Available PHP major versions:"
        pick_candidate php
        php_pkg=$PICKED_PKG
        runtimes="$runtimes php"
    fi
    if [ -z "$runtimes" ]; then
        echo "No runtime selected. Only base tools ($BASE_PKGS) will be installed."
    fi
    show_plan "$runtimes" || return 2
    echo ""
    echo "Installing selected packages. This may take a few minutes..."
    pkgs="$BASE_PKGS"
    for r in $runtimes; do
        pkgs="$pkgs $(runtime_install "$r")"
    done
    pkg_add $pkgs || return 1
    return 0
}

# ── Detect the http status code of a single URL (curl takes priority, wget uses bottom, and 000 is returned if it cannot be detected)──
http_code() {
    if command -v curl >/dev/null 2>&1; then
        curl -s -o /dev/null --max-time 8 -w '%{http_code}' "$1" 2>/dev/null || echo "000"
    elif command -v wget >/dev/null 2>&1; then
        wget -q -T 8 -O /dev/null "$1" 2>/dev/null && echo "200" || echo "000"
    else
        echo "000"
    fi
}

# ── Detect whether the mirror station $1 is available for the current container: Press the package manager to select the real content path;
#    apk requires http direct connection 2xx (3xx will jump to https, minirootfs is not available without CA certificate);
#    apt accepts 2xx/3xx (apt can follow https redirect); dnf/pacman can be used if there is a response──
probe_mirror() {
    m="$1"
    case "$PMGR" in
        apk)
            code=$(http_code "http://$m/alpine/v3.21/main/x86_64/APKINDEX.tar.gz")
            case "$code" in 2[0-9][0-9]) return 0 ;; *) return 1 ;; esac
            ;;
        apt)
            . /etc/os-release 2>/dev/null
            if [ "$ID" = "ubuntu" ]; then
                url="http://$m/ubuntu/dists/jammy/Release"
            else
                url="http://$m/debian/dists/stable/Release"
            fi
            code=$(http_code "$url")
            case "$code" in 2[0-9][0-9]|3[0-9][0-9]) return 0 ;; *) return 1 ;; esac
            ;;
        dnf|yum|pacman)
            code=$(http_code "https://$m/archlinux/core/os/x86_64/core.db")
            case "$code" in 2[0-9][0-9]|3[0-9][0-9]|4[0-9][0-9]) return 0 ;; *) return 1 ;; esac
            ;;
    esac
}

# ── Select the currently available image from the candidates (if all are unavailable, choose the first one)──
pick_mirror() {
    for m in $MIRRORS; do
        if probe_mirror "$m"; then
            MIRROR="$m"
            return 0
        fi
    done
    MIRROR=$(echo "$MIRRORS" | awk '{print $1}')
}

# ── Mirror source: Press the package manager to change the domestic mirror source (multiple candidates are automatically detected), and the original configuration will be automatically restored if it fails (does not block subsequent installations)──
setup_mirror() {
    [ -z "$MIRROR" ] && pick_mirror
    if command -v apk >/dev/null 2>&1; then
        setup_apk_mirror
    elif command -v apt-get >/dev/null 2>&1; then
        setup_apt_mirror
    elif command -v dnf >/dev/null 2>&1; then
        setup_dnf_mirror
    elif command -v yum >/dev/null 2>&1; then
        echo "yum (RHEL/CentOS) does not support auto mirror switch; using the default source" >&2
        return 0
    elif command -v pacman >/dev/null 2>&1; then
        setup_pacman_mirror
    fi
}

setup_apk_mirror() {
    # Use http instead of https: minirootfs has no ca-certificates, apk performs independent signature verification on the index and package, and http does not affect the integrity.
    mkdir -p /etc/apk
    # Alpine large version branches are dynamically read from the image itself and are compatible with different versions of Alpine images imported by users:
    # 1) Prioritize extraction from existing repositories (official sources/replaced sources all contain `alpine/<branch>/`, edge can also get it);
    # 2) If it cannot be read, it will fall back to the VERSION_ID of /etc/os-release (such as 3.21.3 → v3.21);
    # 3) Finally v3.21 (consistent with built-in Alpine).
    branch=""
    if [ -f /etc/apk/repositories ]; then
        branch=$(sed -n 's#.*alpine/\([^/]*\)/.*#\1#p' /etc/apk/repositories 2>/dev/null | head -1)
    fi
    if [ -z "$branch" ] && [ -f /etc/os-release ]; then
        . /etc/os-release 2>/dev/null
        if [ "$ID" = "alpine" ] && [ -n "$VERSION_ID" ]; then
            branch="v$(echo "$VERSION_ID" | cut -d. -f1-2)"
        fi
    fi
    [ -z "$branch" ] && branch="v3.21"
    cat > /etc/apk/repositories <<EOF
http://$MIRROR/alpine/$branch/main
http://$MIRROR/alpine/$branch/community
EOF
}

setup_apt_mirror() {
    . /etc/os-release 2>/dev/null
    codename="${VERSION_CODENAME:-}"
    [ -z "$codename" ] && { echo "Could not detect the apt codename; skipping mirror switch" >&2; return 1; }
    # The Ubuntu package of ARM architecture (common in mobile phones) is in the ubuntu-ports warehouse (corresponding to ports.ubuntu.com); x86 is in the ubuntu main warehouse.
    # Debian main repository itself contains arm64/armhf, no ports required.
    arch=$(dpkg --print-architecture 2>/dev/null || uname -m)
    case "$ID" in
        ubuntu)
            case "$arch" in
                amd64|i386) repo="ubuntu" ;;
                *) repo="ubuntu-ports" ;;
            esac
            uri="http://$MIRROR/$repo/"
            suites="$codename $codename-updates $codename-backports $codename-security"
            components="main restricted universe multiverse"
            ;;
        debian)
            uri="http://$MIRROR/debian/"
            suites="$codename $codename-updates $codename-backports"
            components="main contrib non-free non-free-firmware"
            security_uri="http://$MIRROR/debian-security/"
            ;;
        *) echo "Unsupported apt distro: $ID; skipping mirror switch" >&2; return 1 ;;
    esac
    # Write Signed-By only if the keyring exists; when the keyring is missing, apt will fall back to trusted.gpg.d
    signed_by=""
    [ -f /usr/share/keyrings/ubuntu-archive-keyring.gpg ] && signed_by="Signed-By: /usr/share/keyrings/ubuntu-archive-keyring.gpg"
    [ -f /usr/share/keyrings/debian-archive-keyring.gpg ] && signed_by="Signed-By: /usr/share/keyrings/debian-archive-keyring.gpg"
    # Back up and clear old sources (sources.list and sources.list.d formats are processed together)
    backup_dir=/etc/apt/mirror-backup
    rm -rf "$backup_dir" && mkdir -p "$backup_dir"
    [ -f /etc/apt/sources.list ] && cp /etc/apt/sources.list "$backup_dir/" 2>/dev/null
    [ -d /etc/apt/sources.list.d ] && cp -a /etc/apt/sources.list.d "$backup_dir/" 2>/dev/null
    rm -f /etc/apt/sources.list
    rm -rf /etc/apt/sources.list.d
    mkdir -p /etc/apt/sources.list.d
    {
        echo "Types: deb"
        echo "URIs: $uri"
        echo "Suites: $suites"
        echo "Components: $components"
        [ -n "$signed_by" ] && echo "$signed_by"
    } > /etc/apt/sources.list.d/vyme-mirror.sources
    if [ -n "$security_uri" ]; then
        {
            echo "Types: deb"
            echo "URIs: $security_uri"
            echo "Suites: $codename-security"
            echo "Components: $components"
            [ -n "$signed_by" ] && echo "$signed_by"
        } > /etc/apt/sources.list.d/vyme-mirror-security.sources
    fi
    # Verification: output the reason for update failure and restore the original configuration
    if ! apt-get update -y; then
        echo "apt update failed after switching mirrors; restored the original sources" >&2
        rm -rf /etc/apt/sources.list.d
        [ -f "$backup_dir/sources.list" ] && cp "$backup_dir/sources.list" /etc/apt/sources.list
        [ -d "$backup_dir/sources.list.d" ] && mv "$backup_dir/sources.list.d" /etc/apt/sources.list.d
        rm -rf "$backup_dir"
        return 1
    fi
    rm -rf "$backup_dir"
    return 0
}

setup_dnf_mirror() {
    # Fedora: Back up the original repo and write Huawei Cloud baseurl (domestic metalink is not available, overwrite the repo file directly)
    backup_dir=/etc/yum.repos.d/mirror-backup
    rm -rf "$backup_dir" && mkdir -p "$backup_dir"
    cp -a /etc/yum.repos.d/ "$backup_dir/" 2>/dev/null
    rm -f /etc/yum.repos.d/*.repo
    cat > /etc/yum.repos.d/fedora.repo <<EOF
[fedora]
name=Fedora \$releasever - \$basearch
baseurl=https://$MIRROR/fedora/releases/\$releasever/Everything/\$basearch/os/
enabled=1
gpgcheck=1
EOF
    cat > /etc/yum.repos.d/fedora-updates.repo <<EOF
[updates]
name=Fedora \$releasever - \$basearch - Updates
baseurl=https://$MIRROR/fedora/updates/\$releasever/\$basearch/
enabled=1
gpgcheck=1
EOF
    if ! dnf makecache -y >/dev/null 2>&1; then
        echo "dnf makecache failed after switching mirrors; restored the original repos" >&2
        rm -f /etc/yum.repos.d/fedora.repo /etc/yum.repos.d/fedora-updates.repo
        cp -a "$backup_dir/." /etc/yum.repos.d/ 2>/dev/null
        rm -rf "$backup_dir"
        return 1
    fi
    rm -rf "$backup_dir"
    return 0
}

setup_pacman_mirror() {
    backup=/etc/pacman.d/mirrorlist
    [ -f "$backup" ] && cp "$backup" "$backup.backup"
    cat > "$backup" <<EOF
Server = https://$MIRROR/archlinux/\$repo/os/\$arch
EOF
    if ! pacman -Sy --noconfirm >/dev/null 2>&1; then
        echo "pacman -Sy failed after switching mirrors; restored the original mirrorlist" >&2
        [ -f "$backup.backup" ] && mv "$backup.backup" "$backup"
        return 1
    fi
    rm -f "$backup.backup"
    return 0
}

git_config() {
    # Skip credential configuration when git is not installed (manual installation/exit path)
    command -v git >/dev/null 2>&1 || return 0
    # Credential injection minimization: only effective for warehouses under the workspace root directory ($HOME/workspace/)——
    # credential.helper is written into gitconfig.credential and loaded according to directory conditions via includeIf.
    # Git repositories in other directories within the container will not be injected (vyme custom helper decodes the credential file if it hits, and when it misses, it will be backfilled through the file IPC pop-up window).
    # Use $HOME instead of hard-coding /root: the container home is determined by the environment and remains consistent (GIT_CONFIG_GLOBAL on the App side points to $HOME/.vyme/.gitconfig).
    VYME_DIR="$HOME/.vyme"
    mkdir -p "$VYME_DIR"
    cat > "$VYME_DIR/gitconfig.credential" <<EOF
[credential]
    helper = $VYME_DIR/git-credential-vyme
EOF
    # First clear the old includeIf section (idempotent), and then write the includeIf that limits the root of the workspace.
    # The section name must contain subsection: the real section is [includeIf "gitdir:…"], just write `--remove-section includeIf`
    # cannot match it, reports fatal and is swallowed by 2>/dev/null. Therefore, --add will accumulate a duplicate path every time the initialization is run.
    git config --global --remove-section "includeIf.gitdir:$HOME/workspace/" 2>/dev/null || true
    git config --global --add includeIf."gitdir:$HOME/workspace/".path "$VYME_DIR/gitconfig.credential"
    # Clear the global top-level [credential] section: helper should only be loaded by directory via includeIf above.
    # Writing at the top level will take effect on all warehouses in the container, destroying the minimal design of "only injecting under the root of the workspace".
    git config --global --remove-section credential 2>/dev/null || true
    # By default, the initial branch of a new warehouse is unified as main (standard for modern platforms such as GitHub/GitLab to avoid misalignment caused by master)
    git config --global init.defaultBranch main
}

# ── Scene frame──
# One script for each development environment, placed under lib/scenarios/, define scenario_name_<id> and install_scenario_<id>;
# SCENARIO_IDS determines the menu order. android / flutter are heavier, and the logic is in their own files (share lib/android-sdk.sh).
SCENARIO_IDS="common python node android android_compiler flutter java go rust php base"

# Load shared tools and each scene script (android-sdk.sh is shared by android / flutter scenes)
[ -f "$VYME_LIB_DIR/android-sdk.sh" ] && . "$VYME_LIB_DIR/android-sdk.sh"
for f in "$VYME_LIB_DIR/scenarios/"*.sh; do
    [ -f "$f" ] && . "$f"
done

# Scene name (if undefined, fallback to id)
scenario_name() {
    fn="scenario_name_$1"
    if command -v "$fn" >/dev/null 2>&1; then "$fn"; else echo "$1"; fi
}

# Scene installation and distribution
install_scenario() {
    fn="install_scenario_$1"
    if command -v "$fn" >/dev/null 2>&1; then "$fn"; else echo "${C_RED}Unknown scenario: $1${C_RESET}"; return 1; fi
}

# ── Light scene installer (for light scene calls): change source → update index → make list and confirm → package.
#    Get the latest major version by default at runtime; if you need to specify the major version, please go to "Custom Installation".
#    Return: 0=Complete 1=Installation failed 2=User canceled (unconfirmed list)
install_light_runtimes() {
    runtimes="$1"
    ask_mirror
    echo ""
    echo "Updating package lists..."
    pkg_update || { echo "${C_RED}Failed to update package lists. Check the network and retry.${C_RESET}"; return 1; }
    echo ""
    show_plan "$runtimes" || return 2
    echo ""
    echo "Installing. This may take a few minutes..."
    pkgs="$BASE_PKGS"
    for r in $runtimes; do
        pkgs="$pkgs $(runtime_install "$r")"
    done
    pkg_add $pkgs || return 1
    return 0
}
