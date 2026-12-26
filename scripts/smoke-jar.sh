#!/usr/bin/env bash

set -euo pipefail

START_TIMEOUT="${START_TIMEOUT:-1200}"
STOP_TIMEOUT="${STOP_TIMEOUT:-120}"

case "$(uname -s)" in
    Linux) os=linux ;;
    Darwin) os=macosx ;;
    MINGW* | MSYS* | CYGWIN*) os=windows ;;
    *) os="$(uname -s)" ;;
esac
case "$(uname -m)" in
    x86_64 | amd64) arch=x86_64 ;;
    aarch64 | arm64) arch=arm64 ;;
    *) arch="$(uname -m)" ;;
esac
platform="$os-$arch"

host_path() {
    # Git Bash converts a /c/like/this path for a Windows program only where the argument looks like a path to it
    if [ "$os" = windows ]; then cygpath -m "$1"; else printf '%s' "$1"; fi
}

SMOKE_NAME=smoke-jar
repo_root="$(host_path "$(cd "$(dirname "$0")/.." && pwd)")"
# shellcheck source=scripts/smoke-common.sh
. "$repo_root/scripts/smoke-common.sh"

work=""
passed=0
url=""
token=""
pid=""
log=""
exit_code=""
stop_took=0

jar_pids() {
    local name query
    name="$(basename "$work")"
    if [ "$os" = windows ]; then
        query="Get-CimInstance Win32_Process | Where-Object { \$_.Name -eq 'java.exe' -and \$_.CommandLine -like '*$name*' } |"
        query="$query ForEach-Object { \$_.ProcessId }"
        powershell -NoProfile -NonInteractive -Command "$query" | tr -d '\r'
    else
        pgrep -f "$name/(app|restored)/altitude-" || true
    fi
}

jar_processes() { jar_pids | grep -c . || true; }

stop_leftovers() {
    local leftover
    if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
        if [ "$os" = windows ]; then
            taskkill //F //T //PID "$(cat "/proc/$pid/winpid")" >/dev/null 2>&1 || true
        else
            kill -TERM "$pid" 2>/dev/null || true
            for _ in $(seq 1 60); do kill -0 "$pid" 2>/dev/null || break; sleep 1; done
        fi
    fi
    [ -n "$work" ] || return 0
    for leftover in $(jar_pids 2>/dev/null || true); do
        if [ "$os" = windows ]; then
            taskkill //F //PID "$leftover" >/dev/null 2>&1 || true
        else
            kill -KILL "$leftover" 2>/dev/null || true
        fi
    done
}

cleanup() {
    status=$?
    trap - EXIT INT TERM
    # Bash can end with 0 on a syntax error that it finds midway
    [ "$passed" = 1 ] || [ "$status" != 0 ] || status=1
    if [ "$passed" != 1 ] && [ -n "$log" ] && [ -f "$log" ]; then print_log_tail <"$log" || true; fi
    stop_leftovers
    if [ "${KEEP:-0}" = 1 ]; then
        [ -z "$work" ] || say "KEEP=1: left $work"
    elif [ -n "$work" ]; then
        # On Windows a JVM's files stay locked for a moment after it ends
        for _ in 1 2 3 4 5; do rm -rf "$work" 2>/dev/null && break; sleep 2; done
        [ ! -e "$work" ] || say "could not remove $work"
    fi
    exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

listeners_on() {
    local port="$1"
    case "$os" in
        linux)
            ss -ltn | awk -v p="$port" 'NR > 1 { n = split($4, a, ":"); if (a[n] == p) { sub(":" p "$", "", $4); print $4 } }' ;;
        windows)
            netstat -an | tr -d '\r' |
                awk -v p="$port" '$1 == "TCP" && $4 == "LISTENING" { n = split($2, a, ":"); if (a[n] == p) { sub(":" p "$", "", $2); print $2 } }' ;;
        *)
            netstat -an -p tcp |
                awk -v p="$port" '$NF == "LISTEN" { n = split($4, a, "."); if (a[n] == p) { sub("\\." p "$", "", $4); print $4 } }' ;;
    esac
}

free_port() {
    local candidate
    for _ in $(seq 1 20); do
        # Below every system's ephemeral ports: Linux's start at 32768, macOS' and Windows' at 49152
        candidate=$((20000 + RANDOM % 12000))
        if [ -z "$(listeners_on "$candidate")" ]; then
            printf '%s' "$candidate"
            return 0
        fi
    done
    fail "a free port" "20 ports picked at random between 20000 and 32000 were all taken"
}

server_log() { cat "$log"; }

running() { kill -0 "$pid" 2>/dev/null; }

exec_jar() {
    local variable
    cd "$run_dir"
    for variable in $(compgen -e); do
        case "$variable" in ALTITUDE_* | ORT_DISABLE_TELEMETRY) unset "$variable" ;; esac
    done
    export ALTITUDE_MODELS_DIR="$models_dir" ALTITUDE_PORT="$port"
    export HOME="$home" XDG_CACHE_HOME="$cache" TMPDIR="$temp" TMP="$temp" TEMP="$temp"
    # Java takes user.home, where javacpp caches, from the system's account and not from $HOME
    exec "$java" "-Duser.home=$home" "-Djava.io.tmpdir=$temp" -jar "$app/$jar_name" "$@"
}

start_server() {
    log="$work/log-$1"
    exec_jar >"$log" 2>&1 &
    pid=$!
}

restore_backup() {
    log="$work/log-$1"
    exit_code=0
    (exec_jar --restore "$backup") >"$log" 2>&1 || exit_code=$?
}

wait_until_healthy() {
    local what="$1" waited=0 status
    while :; do
        if ! running; then
            exit_code=0
            wait "$pid" || exit_code=$?
            fail "$what" "the jar exited with status $exit_code before it answered"
        fi
        status="$(request "$work/health" --max-time 5 "$url/api/health" 2>/dev/null)"
        if [ "$status" = 200 ] && grep -q '"status":"ok"' "$work/health"; then return 0; fi
        if [ "$waited" -ge "$START_TIMEOUT" ]; then
            fail "$what" "$url/api/health did not answer ok within $START_TIMEOUT seconds (START_TIMEOUT): $status"
        fi
        if [ "$waited" -gt 0 ] && [ $((waited % 30)) = 0 ]; then
            say "  still starting after ${waited}s: $(tail -n 1 "$log" | cut -c1-160)"
        fi
        sleep 2
        waited=$((waited + 2))
    done
}

stop_server() {
    local what="$1" started
    started="$(date +%s)"
    if [ "$os" = windows ]; then
        # On Windows no signal from outside its console can ask a JVM to drain
        taskkill //F //T //PID "$(cat "/proc/$pid/winpid")" >/dev/null || fail "$what" "taskkill could not end the jar"
    else
        kill -TERM "$pid"
    fi
    while running; do
        if [ $(($(date +%s) - started)) -ge "$STOP_TIMEOUT" ]; then
            fail "$what" "the jar was still running $STOP_TIMEOUT seconds after the stop (STOP_TIMEOUT)"
        fi
        sleep 1
    done
    exit_code=0
    wait "$pid" || exit_code=$?
    stop_took=$(($(date +%s) - started))
    pid=""
    cp "$log" "$log-at-exit"
    [ "$(jar_processes)" = 0 ] || fail "$what" "a JVM of the jar is still running after the launcher ended"
    [ "$os" = windows ] && return 0
    if [ "$exit_code" != 143 ]; then
        fail "$what" "the launcher's exit status is $exit_code, not 143, after $stop_took seconds"
    fi
    require_drain_lines "$log-at-exit" "$what"
}

manifest_build_of() {
    local home tool
    home="$("$java" -XshowSettings:properties -version 2>&1 | sed -n 's/^ *java\.home = //p' | tr -d '\r' | head -n 1)"
    tool="$(host_path "${home:-.}")/bin/jar"
    mkdir -p "$work/manifest"
    if [ -n "$home" ] && { [ -x "$tool" ] || [ -x "$tool.exe" ]; }; then
        (cd "$work/manifest" && "$tool" xf "$1" META-INF/MANIFEST.MF) || true
    elif command -v unzip >/dev/null 2>&1; then
        unzip -q -o "$1" META-INF/MANIFEST.MF -d "$work/manifest" || true
    fi
    [ ! -f "$work/manifest/META-INF/MANIFEST.MF" ] ||
        tr -d '\r' <"$work/manifest/META-INF/MANIFEST.MF" | sed -n 's/^Altitude-Build: //p'
}

contents() { (cd "$1" && ls -A) | sort; }

make_folder() { mkdir "$work/$1" && host_path "$(cd "$work/$1" && pwd -P)"; }

require_empty_temp() {
    local leftovers
    if [ "$os" = windows ]; then
        # ONNX Runtime removes its folder when the JVM exits by itself, which one ended by taskkill does not
        leftovers="$(find -H "$temp" -mindepth 1 -maxdepth 1 ! -name 'hsperfdata_*' ! \( -type d -name 'onnxruntime-java*' -empty \))"
    else
        leftovers="$(find -H "$temp" -mindepth 1 -maxdepth 1 ! -name 'hsperfdata_*')"
    fi
    [ -z "$leftovers" ] || fail "nothing is left in the temp folder" "$1 it holds:" "$leftovers"
}

written_elsewhere() {
    local folder seen=""
    for folder in "$(host_path "$HOME")/.javacpp" "$(host_path "$(user_cache_dir)")/natives"; do
        # head can cut find short, which pipefail and set -e would turn into the end of the script
        [ ! -d "$folder" ] || find -H "$folder" -newer "$work/began" 2>/dev/null | head -n 5 || true
    done
    for folder in /tmp "${caller_tmpdir:-}" "${caller_tmp:-}" "${caller_temp:-}"; do
        # macOS' TMPDIR ends in a slash, so the same folder would be searched twice
        [ "$folder" = / ] || folder="${folder%/}"
        [ -n "$folder" ] && [ -d "$folder" ] || continue
        case "$seen" in *"|$folder|"*) continue ;; esac
        seen="$seen|$folder|"
        find -H "$folder" -mindepth 1 -maxdepth 1 -newer "$work/began" ! -name 'altitude-smoke*' \( -iname '*onnxruntime*' \
            -o -iname '*sqlite*' -o -iname '*javacpp*' -o -iname '*.so' -o -iname '*.so.*' -o -iname '*.dylib' -o -iname '*.jnilib' \
            -o -iname '*.dll' -o -iname 'undertow*' -o -iname 'apache-tika*' \) 2>/dev/null | head -n 5 || true
    done
    return 0
}

require_tools curl ffmpeg
case "$os" in
    linux) require_tools ss ;;
    macosx | windows) require_tools netstat ;;
    *) fail "the host" "$(uname -s) is neither Linux, macOS nor Windows" ;;
esac
if [ "$os" = windows ]; then require_tools powershell taskkill; else require_tools pgrep; fi

if [ -n "${JAVA:-}" ]; then
    java="$JAVA"
elif [ -n "${JAVA_HOME:-}" ] && [ -x "$(host_path "$JAVA_HOME")/bin/java" ]; then
    java="$(host_path "$JAVA_HOME")/bin/java"
else
    java="$(command -v java)" || fail "the host's tools" "no java on the PATH, and neither JAVA nor JAVA_HOME names one"
fi

jar="${1:-${JAR:-}}"
if [ -n "$jar" ]; then
    jar="$(host_path "$jar")"
else
    built="$repo_root/out/altitude/platformJar.dest"
    for candidate in "$built"/altitude-*-"$platform".jar; do
        [ -f "$candidate" ] || fail "the jar" "no altitude-<version>-$platform.jar in $built: run ./mill altitude.platformJar first"
        [ -z "$jar" ] || fail "the jar" "more than one jar for $platform in $built: name one in JAR"
        jar="$candidate"
    done
fi
[ -f "$jar" ] || fail "the jar" "$jar is not a file"
jar_name="$(basename "$jar")"
case "$jar_name" in
    *-"$platform".jar) ;;
    *) fail "the jar" "$jar_name is no jar for this machine, $platform" ;;
esac

models_dir="$(host_path "${ALTITUDE_MODELS_DIR:-$(user_cache_dir)/models}")"
mkdir -p "$models_dir"
models_dir="$(host_path "$(cd "$models_dir" && pwd)")"

caller_tmpdir="$(host_path "${TMPDIR:-/tmp}")"
caller_tmp="$(host_path "${TMP:-/tmp}")"
caller_temp="$(host_path "${TEMP:-/tmp}")"

work="$(host_path "$(mktemp -d "${TMPDIR:-/tmp}/altitude-smoke-jar.XXXXXX")")"
app="$work/app"
run_dir="$work/run"
home="$work/home"
cache="$work/cache"
temp="$work/temp"
mkdir "$app" "$run_dir" "$home" "$cache" "$temp"
cp "$jar" "$app/"
touch "$work/began"
port="$(free_port)"
url="http://localhost:$port"
say "$jar_name on $platform with $("$java" -version 2>&1 | head -n 1), port $port, models in $models_dir"

say "1. the first start"

start_server 1
wait_until_healthy "the first start"
say "   healthy, and $url/api/health answers ok"

processes="$(jar_processes)"
[ "$processes" = 2 ] || fail "the launcher's second JVM" "$processes processes run the jar, not the launcher and its second JVM"
say "   the launcher runs the server in a second JVM"

require_line "$log" "Altitude is listening on http://localhost:$port " "the server listens on localhost"
listeners="$(listeners_on "$port")"
[ -n "$listeners" ] || fail "the server listens on localhost" "no socket listens on port $port, by $( [ "$os" = linux ] && echo ss || echo netstat)"
wildcard="$(printf '%s\n' "$listeners" | grep -v -E '^(127\.[0-9.]+|\[?::1\]?|\[?::ffff:127\.[0-9.]+\]?)$' || true)"
[ -z "$wildcard" ] || fail "the server listens on localhost" "port $port is listened on at another address than a loopback one:" "$wildcard"
say "   it listens on $(printf '%s\n' "$listeners" | tr '\n' ' ')alone"

say "2. Setup"

run_setup
say "   the Admin and Library $repo exist"

say "3. an import of photos with faces and a video, one by a file event, and a backup"

import_faces_and_video

shown="$(make_folder shown)"
import_by_file_event "$shown" cp "$(find "$other_photos" -type f | sort | head -n 1)" "$shown/"

prepare_for_backup "$(make_folder watched)"
back_up "$(make_folder backups)" incremental

say "4. a stop"

stop_server "the first stop"
if [ "$os" = windows ]; then
    say "   ended by taskkill in ${stop_took}s: the drain is not checked on Windows"
else
    say "   the launcher passed the stop on and ended with the server, in ${stop_took}s with exit status 143, and the stop drained"
fi
log_1="$log"
require_line "$log_1" 'Unpacked ' "the first start unpacked the natives"
require_line "$log_1" "Data directory: " "the start names its Data directory"
forbid_failure_lines "$log_1"

say "5. what the run wrote, and where"

[ "$(contents "$app")" = "$(printf '%s\n%s' "$jar_name" data | sort)" ] ||
    fail "data/ is beside the jar" "the jar's folder holds:" "$(contents "$app")"
[ -f "$app/data/db/altitude.db" ] || fail "data/ is beside the jar" "data/db/altitude.db is not there; data/ holds:" "$(contents "$app/data")"
[ -z "$(contents "$run_dir")" ] || fail "nothing is written where the jar is started" "the folder it was started from holds:" "$(contents "$run_dir")"
say "   data/ is beside the jar, and the folder it was started from is empty"

require_empty_temp "after the stop"
say "   the temp folder is empty"

[ "$(contents "$cache")" = altitude ] && [ "$(contents "$cache/altitude")" = natives ] ||
    fail "the natives alone are in the user cache" "it holds:" "$(cd "$cache" && find . | sort | head -n 20)"
natives="$cache/altitude/natives"
builds="$(contents "$natives" | grep -v -x -F .lock || true)"
if ! printf '%s' "$builds" | grep -q -x -E "[0-9a-f]{16}-$platform"; then
    fail "the natives are unpacked into natives/<build>-<platform>/" "natives/ holds:" "$(contents "$natives")"
fi
build_dir="$natives/$builds"
manifest_build="$(manifest_build_of "$app/$jar_name")"
[ -n "$manifest_build" ] || fail "the jar's Altitude-Build" \
    "neither the JDK's jar tool (next to $java) nor unzip read Altitude-Build from the jar's manifest"
if [ "$builds" != "$manifest_build-$platform" ]; then
    fail "the natives are unpacked into natives/<build>-<platform>/" "the folder is $builds, and the jar's Altitude-Build $manifest_build"
fi
require_line "$log_1" "Native libraries: " "the start names the natives' folder"
grep -F 'Native libraries: ' "$log_1" | grep -q -F "$builds" ||
    fail "the start loads the natives from the user cache" "the start's line names another folder: $(grep -F 'Native libraries: ' "$log_1" | head -n 1)"
unpacked="$(contents "$build_dir")"
for library in onnxruntime sqlitejdbc vector $([ "$os" != macosx ] || echo jnidispatch); do
    printf '%s\n' "$unpacked" | grep -q -i "$library" || fail "the natives are unpacked" "no $library library in $builds:" "$unpacked"
done
if printf '%s\n' "$unpacked" | grep -q -F .part; then
    fail "the natives are unpacked whole" "a .part file is left in $builds:" "$unpacked"
fi
say "   natives/$builds holds $(printf '%s\n' "$unpacked" | grep -c .) libraries, and the user cache nothing else"

[ "$(contents "$home")" = .javacpp ] || fail "nothing but javacpp's cache is in the home folder" "it holds:" "$(contents "$home")"
elsewhere="$(written_elsewhere)"
[ -z "$elsewhere" ] || fail "nothing of Altitude's went elsewhere" "written in the caller's own folders during the run:" "$elsewhere"
say "   the home folder holds javacpp's cache alone, and the caller's home, cache and temp folders are left as they were"

say "6. a second start writes nothing in the natives folder"

touch "$work/second-began"
before="$(contents "$build_dir")"
start_server 2
wait_until_healthy "the second start"
stop_server "the second stop"
log_2="$log"
forbid_own_line "$log_2" 'Unpacked ' "the second start writes no native library"
require_line "$log_2" "Native libraries: " "the second start loads the natives from the user cache"
grep -F 'Native libraries: ' "$log_2" | grep -q -F "$builds" ||
    fail "the second start loads the natives from the user cache" "its line names another folder: $(grep -F 'Native libraries: ' "$log_2" | head -n 1)"
[ "$(contents "$build_dir")" = "$before" ] || fail "the second start writes nothing in the natives folder" \
    "before it:" "$before" "after it:" "$(contents "$build_dir")"
rewritten="$(find -H "$build_dir" -mindepth 1 -newer "$work/second-began")"
[ -z "$rewritten" ] || fail "the second start writes nothing in the natives folder" "written again:" "$rewritten"
forbid_failure_lines "$log_2"
require_empty_temp "after the second stop"
[ -z "$(contents "$run_dir")" ] || fail "nothing is written where the jar is started" "the folder it was started from holds:" "$(contents "$run_dir")"
say "   the natives were found in place and none was written again; the temp folder is empty"

say "7. a Server restore beside a second copy of the jar"

app="$work/restored"
mkdir "$app"
cp "$jar" "$app/"
restore_backup restore
[ "$exit_code" = 0 ] || fail "the Server restore" "its exit status is $exit_code"
require_line "$log" 'The Server restore is complete' "the Server restore"
restore_backup restore-again
[ "$exit_code" = 1 ] || fail "a restore into a server in use is refused" "its exit status is $exit_code, not 1"
require_line "$log" 'The Server restore failed: This server is not empty' "a restore into a server in use is refused"
require_empty_temp "after the restore"
say "   exit status 0, then 1 for a second one, which is refused; the temp folder is empty"

start_server 3
wait_until_healthy "the restored server's start"
require_restored
stop_server "the restored server's stop"
forbid_failure_lines "$log"

passed=1
say "PASSED"
