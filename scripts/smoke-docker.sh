#!/usr/bin/env bash

set -euo pipefail

IMAGE="${IMAGE:-altitude:local}"
START_TIMEOUT="${START_TIMEOUT:-1200}"
STOP_GRACE=120

SMOKE_NAME=smoke-docker
repo_root="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=scripts/smoke-common.sh
. "$repo_root/scripts/smoke-common.sh"

run="altitude-smoke-$$-$(date +%s)"
name="$run"
data_volume="$run-data"
containers=("$name")
volumes=("$data_volume")
work=""
container_made=0
passed=0
url=""
token=""
stop_took=0
restore_status=0

server_log() { docker logs "$name" 2>&1; }

cleanup() {
    status=$?
    trap - EXIT INT TERM
    # Bash can end with 0 on a syntax error that it finds midway
    [ "$passed" = 1 ] || [ "$status" != 0 ] || status=1
    if [ "$passed" != 1 ] && [ "$container_made" = 1 ]; then server_log | print_log_tail || true; fi
    if [ "${KEEP:-0}" = 1 ]; then
        say "KEEP=1: left the containers ${containers[*]}, the volumes ${volumes[*]} and $work"
    else
        docker rm -f -v "${containers[@]}" >/dev/null 2>&1 || true
        docker volume rm "${volumes[@]}" >/dev/null 2>&1 || true
        if [ -n "$work" ]; then rm -rf "$work"; fi
    fi
    exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

base_url() {
    local published
    published="$(docker port "$name" 8080/tcp | head -n 1)"
    [ -n "$published" ] || fail "the published port" "docker port names none for 8080/tcp"
    printf 'http://%s' "$published"
}

wait_until_healthy() {
    local what="$1" waited=0 state
    while :; do
        state="$(docker inspect --format '{{.State.Status}} {{.State.Health.Status}}' "$name")"
        case "$state" in
            "running healthy") return 0 ;;
            "running starting") ;;
            *) fail "$what" "the container is \"$state\", exit code $(docker inspect --format '{{.State.ExitCode}}' "$name")" ;;
        esac
        if [ "$waited" -ge "$START_TIMEOUT" ]; then
            fail "$what" "not healthy after $START_TIMEOUT seconds (START_TIMEOUT)"
        fi
        if [ "$waited" -gt 0 ] && [ $((waited % 30)) = 0 ]; then
            say "  still starting after ${waited}s: $(server_log | grep -v ' DEBUG ' | tail -n 1 | cut -c1-160)"
        fi
        sleep 2
        waited=$((waited + 2))
    done
}

stop_server() {
    local what="$1" started exit_code crash
    started="$(date +%s)"
    docker stop -t "$STOP_GRACE" "$name" >/dev/null
    stop_took=$(($(date +%s) - started))
    server_log >"$work/log"
    exit_code="$(docker inspect --format '{{.State.ExitCode}}' "$name")"
    if [ "$exit_code" != 143 ]; then
        crash="$(grep -A 12 -F 'A fatal error has been detected' "$work/log" | grep -E 'SIG[A-Z]+ |^# [CVJjv] ' |
            awk '!seen[$0]++' | head -n 4 | cut -c1-200 || true)"
        fail "$what" "the container's exit code is $exit_code, not 143, after $stop_took seconds" ${crash:+"the JVM crashed:" "$crash"}
    fi
}

make_data_volume() {
    docker volume create "$data_volume" >/dev/null
    # A new volume takes the owner of /data in the image, UID 1000, so another user could not write to it
    [ "$user" = 1000:1000 ] ||
        docker run --rm --user 0:0 --entrypoint chown -v "$data_volume:/data" "$IMAGE" -R "$user" /data
}

run_server() {
    docker run --detach --name "$name" "${as_compose[@]}" --volume "$data_volume:/data" --volume "$MODELS_DIR:/models" \
        --publish 127.0.0.1::8080 --env ALTITUDE_LOG_LEVEL=DEBUG --stop-timeout "$STOP_GRACE" "$IMAGE" >/dev/null
    wait_until_healthy "$1"
    url="$(base_url)"
}

restore() {
    name="$run-restore-${#containers[@]}"
    containers+=("$name")
    restore_status=0
    docker run --name "$name" "${as_compose[@]}" --volume "$data_volume:/data" --volume "$work/no-models:/models" \
        "$IMAGE" --restore "$1" >/dev/null 2>&1 || restore_status=$?
}

require_nothing_unpacked() {
    local changed unpacked
    changed="$(docker diff "$name")"
    # Docker itself makes the mount point of the Backups' folder
    [ -z "$changed" ] || [ "$changed" = 'A /backups' ] || fail "the read-only root filesystem" "the container's filesystem changed:" "$changed"
    unpacked="$(docker run --rm --user "$user" --volumes-from "$name" --entrypoint find "$IMAGE" /tmp /data -xdev \
        \( -name '*javacpp*' -o -name '*.so' -o -name '*.so.*' \))" || fail "nothing unpacked at runtime" "/tmp and /data could not be searched"
    [ -z "$unpacked" ] || fail "nothing unpacked at runtime" "found:" "$unpacked"
}

start_server() {
    docker start "$name" >/dev/null
    wait_until_healthy "$1"
    # Docker picks the published port anew at each start
    url="$(base_url)"
}

require_tools docker curl ffmpeg
docker image inspect "$IMAGE" >/dev/null 2>&1 || fail "the image" "$IMAGE does not exist: run make docker first"

MODELS_DIR="${MODELS_DIR:-$(user_cache_dir)/models}"
mkdir -p "$MODELS_DIR"
MODELS_DIR="$(cd "$MODELS_DIR" && pwd)"

work="$(mktemp -d "${TMPDIR:-/tmp}/altitude-smoke.XXXXXX")"
user="$(id -u):$(id -g)"
architecture="$(docker image inspect --format '{{.Architecture}}' "$IMAGE")"
say "image $IMAGE ($architecture), as user $user, models in $MODELS_DIR"

say "1. the image holds native libraries of its own architecture alone"

case "$architecture" in
    amd64) machine=3e00 ;;
    arm64) machine=b700 ;;
    *) fail "the image's architecture" "$architecture is neither amd64 nor arm64" ;;
esac
# shellcheck disable=SC2016  # the script is the container's shell's to expand
docker run --rm --entrypoint sh "$IMAGE" -c '
    find /app/native -type f | while read -r file; do
        printf "%s%s %s\n" "$(od -An -tx1 -N4 "$file" | tr -d " \n")" "$(od -An -tx1 -j18 -N2 "$file" | tr -d " \n")" "$file"
    done' >"$work/natives"
natives="$(grep -c . "$work/natives" || true)"
[ "$natives" -gt 0 ] || fail "the image's native libraries" "/app/native holds no file"
if grep -v "^7f454c46$machine " "$work/natives" >"$work/foreign"; then
    fail "the image's native libraries" "not ELF files for $architecture (magic and machine, then the file):" "$(head -n 10 "$work/foreign")"
fi
say "   $natives files in /app/native, all ELF for $architecture"

# shellcheck disable=SC2016  # the script is the container's shell's to expand
writable="$(docker run --rm --user "$user" --entrypoint sh "$IMAGE" -c '
    find /app ! -user 0
    find /app \( -type d -o -type f \) -writable
    for dir in /app /app/lib /app/native; do touch "$dir/written" 2>/dev/null && echo "$dir/written was made"; done
    true' | head -n 10)"
[ -z "$writable" ] || fail "the application's files are root's" "not root's, or writable by $user:" "$writable"
say "   /app is root's, and $user can write nothing in it"

say "2. the first start, on a read-only root filesystem"

# Docker would make a missing folder of a bind mount as root
mkdir "$work/backups" "$work/no-models"
as_compose=(--user "$user" --read-only --cap-drop ALL --security-opt no-new-privileges:true \
    --volume /tmp --volume "$work/backups:/backups")

make_data_volume
container_made=1
run_server "the first start"
status="$(request "$work/body" "$url/api/health")"
if [ "$status" != 200 ] || ! grep -q '"status":"ok"' "$work/body"; then
    fail "the health check from the host" "$url/api/health answered $status: $(head -c 300 "$work/body")"
fi
say "   healthy, and $url/api/health answers ok"

say "3. Setup"

run_setup
say "   the Admin and Library $repo exist"

say "4. an import of photos with faces and a video, and one by a file event"

import_faces_and_video

docker exec "$name" mkdir /tmp/shown || fail "a directory for an External folder" "/tmp/shown could not be made"
copy_photo() { docker exec -i "$name" sh -c 'cat >/tmp/shown/photo.jpg' <"$1"; }
import_by_file_event /tmp/shown copy_photo "$(find "$other_photos" -type f -name '*.jpg' | sort | head -n 1)"

say "5. a stop with nothing under way, and a second start"

docker exec "$name" sh -c 'echo spooled >/tmp/altitude/undertow-leftover && mkdir /tmp/altitude/apache-tika-leftover &&
    echo kept >/tmp/beside-the-temp-folder' || fail "the temp folder" "/tmp/altitude is not there to write to"
stop_server "a stop with nothing under way"
say "   stopped in ${stop_took}s with exit code 143"
start_server "the second start"
sign_in
# shellcheck disable=SC2016  # the script is the container's shell's to expand
temp_state="$(docker exec "$name" sh -c '
    ls -A /tmp/altitude | grep leftover
    [ -f /tmp/beside-the-temp-folder ] || echo "/tmp/beside-the-temp-folder is gone"
    # The base image also has one, of root
    own="$(find /tmp -maxdepth 1 -name "hsperfdata_*" -user "$(id -u)")"
    [ -z "$own" ] || [ -f "$own/1" ] || echo "the running JVM lost its hsperfdata file"
    true' 2>&1)"
[ -z "$temp_state" ] || fail "the start empties its temp folder, and that alone" "$temp_state"
say "   the second start emptied /tmp/altitude and left the rest of /tmp alone"

say "6. a stop in the middle of an import, right after a start"

cores="$(getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)"
extra_photos=$((cores * 3))
attempt=1
while :; do
    if [ "$attempt" = 1 ]; then
        find "$other_photos" -type f | sort >"$work/second"
        make_photos "$extra_photos" "$work/frames-1" "$work/second" testsrc2
    else
        : >"$work/second"
        make_photos "$((extra_photos * 2))" "$work/frames-2" "$work/second" testsrc
    fi
    second_count="$(grep -c . "$work/second" || true)"
    second_import="$(import_files "$work/second" "$url" "$token")"
    # At once, during the Scene models' first pass: ONNX Runtime frees its environment in a JVM shutdown hook of its own, which
    # can crash a pass under way, and a later stop would not show it
    stop_server "the stop in the middle of an import"

    require_drain_lines "$work/log" "the stop drained the import"

    settled="$(lines_with "of Import [$second_import] is " "$work/log")"
    settled_before="$(lines_with "of Import [$second_import] is " "$work/log-before-stop")"
    [ "$settled_before" -ge "$second_count" ] || break
    [ "$attempt" = 1 ] || fail "the stop's timing" \
        "twice, all the files of an import ($second_count the second time) were settled before the stop began, so it drained nothing"
    say "   all $second_count files were settled before the stop began: once more, with other photos"
    attempt=2
    start_server "the start before the second try"
    sign_in
done
[ "$settled" = "$second_count" ] || fail "the stop drained the import" \
    "$settled of $second_count files of the second import were settled when the server stopped"
say "   stopped in ${stop_took}s with exit code 143: the drain settled $((second_count - settled_before)) of $second_count files"

say "7. a third start finds no Import left in progress"

start_server "the third start"
sign_in
read_history "$url" "$token"
if in_progress "$first_import" || in_progress "$second_import"; then
    fail "no Import left in progress" "the Import history shows one in progress"
fi
failed="$(outcome_count "$second_import" failed)"
pending="$(outcome_count "$second_import" pending)"
done_count=$(($(outcome_count "$second_import" imported) + $(outcome_count "$second_import" duplicate)))
done_count=$((done_count + $(outcome_count "$second_import" unsupported)))
if [ "$failed" != 0 ] || [ "$pending" != 0 ] || [ "$done_count" != "$second_count" ]; then
    fail "the second import's files" "of $second_count: $done_count done, $failed failed, $pending pending"
fi
say "   the second import shows $done_count of $second_count files done, none failed"

say "8. a backup in each format, to a folder of the host"

docker exec "$name" mkdir /tmp/watched || fail "a directory for a Watch folder" "/tmp/watched could not be made"
prepare_for_backup /tmp/watched
back_up /backups archive
archive="$backup"
back_up /backups incremental
incremental="$backup"

say "9. the log of the three runs"

server_log >"$work/log"
forbid_own_line "$work/log" 'a restart interrupted' "no Import left in progress"
forbid_failure_lines "$work/log"
say "   no interrupted Import, no crash report, no error, no telemetry"

say "10. nothing was unpacked or written outside the volumes"

read_only="$(docker inspect --format '{{.HostConfig.ReadonlyRootfs}}' "$name")"
[ "$read_only" = true ] || fail "the read-only root filesystem" "the container is not read-only"
dropped="$(docker inspect --format '{{.HostConfig.CapDrop}} {{.HostConfig.SecurityOpt}}' "$name")"
[ "$dropped" = "[ALL] [no-new-privileges:true]" ] || fail "the container's privileges" "CapDrop and SecurityOpt are $dropped"
if docker exec "$name" sh -c 'touch /app/written 2>/dev/null'; then
    fail "the read-only root filesystem" "a file could be written in /app"
fi
require_nothing_unpacked
say "   the root filesystem is unchanged, and no library or javacpp cache is in /tmp or /data"

say "11. a Server restore of each Backup into an empty volume"

stop_server "the stop before the restore"

for restored in "$archive" "$incremental"; do
    data_volume="$run-data-${#volumes[@]}"
    volumes+=("$data_volume")
    make_data_volume
    restore "$restored"
    [ "$restore_status" = 0 ] || fail "the Server restore of $restored" "its exit status is $restore_status"
    server_log >"$work/log"
    require_line "$work/log" 'The Server restore is complete' "the Server restore of $restored"
    require_nothing_unpacked
    [ -z "$(ls -A "$work/no-models")" ] || fail "a Server restore needs no models" "/models holds: $(ls -A "$work/no-models")"
    say "   $restored: exit status 0, no model file downloaded, and nothing unpacked"
done

restore "$incremental"
server_log >"$work/log"
[ "$restore_status" = 1 ] || fail "a restore into a used volume is refused" "its exit status is $restore_status, not 1"
require_line "$work/log" 'The Server restore failed: This server is not empty' "a restore into a used volume is refused"
say "   a second restore into the same volume is refused, with exit status 1"

say "12. the restored server"

name="$run-restored"
containers+=("$name")
run_server "the restored server's start"
require_restored
server_log >"$work/log"
forbid_failure_lines "$work/log"
require_nothing_unpacked
say "   no error in its log, and nothing unpacked"

passed=1
say "PASSED"
