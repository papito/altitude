# shellcheck shell=bash

photos_with_faces="$repo_root/altitude/test/resources/import/people"
other_photos="$repo_root/altitude/test/resources/import/images"
password="smoke-test-password"

say() { printf '%s\n' "$SMOKE_NAME: $*"; }

fail() {
    printf '\n%s\n' "$SMOKE_NAME: FAILED: $1" >&2
    shift
    for detail in "$@"; do printf '%s\n' "$detail" | sed 's/^/    /' >&2; done
    exit 1
}

print_log_tail() {
    {
        printf '\n%s\n' "$SMOKE_NAME: the last lines of the server's log, without DEBUG:"
        grep -E '^[0-9]{4}-[0-9]{2}-[0-9]{2}T' | grep -v ' DEBUG ' | tail -n 30 | cut -c1-300 || true
    } >&2
}

require_tools() {
    for tool in "$@"; do
        command -v "$tool" >/dev/null 2>&1 || fail "the host's tools" "$tool is not installed"
    done
    [ -d "$photos_with_faces" ] && [ -d "$other_photos" ] || fail "the test photos" "not found under $repo_root/altitude/test/resources/import"
}

user_cache_dir() {
    case "${XDG_CACHE_HOME:-}" in
        /* | [A-Za-z]:[/\\]*) printf '%s' "$XDG_CACHE_HOME/altitude" ;;
        *) printf '%s' "$HOME/.cache/altitude" ;;
    esac
}

request() {
    local body="$1"
    shift
    : >"$body"
    curl --silent --show-error --max-time 120 --output "$body" --write-out '%{http_code}' "$@" || true
}

token_of() { sed -n 's/^[Ss]et-[Cc]ookie: auth_token=\([^;]*\);.*/\1/p' "$1" | tr -d '\r' | head -n 1; }

sign_in() {
    local status
    status="$(request "$work/body" --dump-header "$work/headers" --data-urlencode 'login=smoke' \
        --data-urlencode "password=$password" "$url/login")"
    token="$(token_of "$work/headers")"
    if [ "$status" != 302 ] || [ -z "$token" ]; then
        fail "signing in after a restart" "status $status and no session cookie"
    fi
}

run_setup() {
    local setup status
    setup='{"repositoryName":"Smoke","adminEmail":"smoke@example.com","adminName":"Smoke Test","adminUsername":"smoke"'
    setup="$setup,\"password\":\"$password\",\"password2\":\"$password\"}"
    status="$(request "$work/body" --dump-header "$work/headers" -H 'Content-Type: application/json' --data "$setup" \
        "$url/htmx/setup")"
    repo="$(sed -n 's/^[Hh][Xx]-[Rr]edirect: \/r\/\([^[:space:]]*\).*/\1/p' "$work/headers" | tr -d '\r' | head -n 1)"
    token="$(token_of "$work/headers")"
    if [ "$status" != 200 ] || [ -z "$repo" ] || [ -z "$token" ]; then
        fail "Setup" "status $status, and no Library to go to or no session cookie: $(head -c 300 "$work/body")"
    fi
}

import_files() {
    local list="$1" url="$2" token="$3" count status id file file_name
    count="$(grep -c . "$list" || true)"
    status="$(request "$work/body" -H "Authorization: Bearer $token" -H 'Content-Type: application/json' \
        --data "{\"expectedFiles\":$count}" "$url/import/r/$repo/imports")"
    id="$(sed -n 's/.*"id":"\([^"]*\)".*/\1/p' "$work/body")"
    if [ "$status" != 200 ] || [ -z "$id" ]; then
        fail "opening an Import" "status $status: $(head -c 300 "$work/body")"
    fi

    while IFS= read -r file; do
        file_name="$(basename "$file")"
        case "$file_name" in
            *[!A-Za-z0-9._-]*) fail "uploading $file_name" "the script sends a file's name in the URL as it is: letters, digits, dot, dash and underscore alone" ;;
        esac
        status="$(request "$work/body" -H "Authorization: Bearer $token" -H 'Content-Type: application/octet-stream' \
            --data-binary "@$file" "$url/import/r/$repo/imports/$id/files?relPath=$file_name")"
        [ "$status" = 200 ] || fail "uploading $file_name" "status $status: $(head -c 300 "$work/body")"
    done <"$list"

    status="$(request "$work/body" -H "Authorization: Bearer $token" -X POST "$url/import/r/$repo/imports/$id/close")"
    [ "$status" = 200 ] || fail "closing Import $id" "status $status: $(head -c 300 "$work/body")"
    printf '%s' "$id"
}

read_history() {
    local status
    status="$(request "$work/history" -H "Authorization: Bearer $2" "$1/htmx/import/r/$repo/history")"
    [ "$status" = 200 ] || fail "reading the Import history" "status $status: $(head -c 300 "$work/history")"
}

in_progress() { grep -q "class=\"import in-progress\" data-import-id=\"$1\"" "$work/history"; }

outcome_count() {
    local count
    count="$(sed -n "/id=\"importStatus-$1\"/,/<\/ul>/p" "$work/history" |
        sed -n "s/.*<li class=\"$2\">\([0-9,]*\) .*/\1/p" | tr -d ',' | head -n 1)"
    printf '%s' "${count:-0}"
}

lines_with() { grep -c -F -e "$1" "$2" || true; }

require_line() { grep -q -F -e "$2" "$1" || fail "$3" "no line of the log says \"$2\""; }

forbid_line() {
    if grep -q -F -e "$2" "$1"; then
        fail "$3" "the log says: $(grep -F -e "$2" "$1" | head -n 3 | cut -c1-300)"
    fi
}

forbid_own_line() {
    grep -r -F -h -e "$2" "$repo_root/altitude/src" | grep -q '"' || fail "the script's own check of \"$3\"" \
        "no string in altitude/src says \"$2\": the line was reworded, and this check would pass whatever the log held"
    forbid_line "$@"
}

forbid_failure_lines() {
    local log="$1"
    forbid_line "$log" 'A fatal error has been detected by the Java Runtime Environment' "no crash report"
    forbid_line "$log" 'SIGSEGV' "no crash report"
    forbid_line "$log" 'SIGABRT' "no crash report"
    forbid_line "$log" 'terminate called' "no crash report"
    forbid_line "$log" 'java.lang.OutOfMemoryError' "no OutOfMemoryError"
    forbid_own_line "$log" "ONNX Runtime's telemetry is on" "ONNX Runtime's telemetry is off"
    forbid_line "$log" 'Failed to persist telemetry device ID' "ONNX Runtime's telemetry is off"
    forbid_own_line "$log" ' could not embed ' "every image was embedded"
    forbid_line "$log" ' ERROR ' "no error logged"
}

require_drain_lines() {
    local log="$1" stopping_at
    stopping_at="$(grep -n -F 'Stopping: new requests are answered 503' "$log" | tail -n 1 | cut -d: -f1 || true)"
    [ -n "$stopping_at" ] || fail "$2" "no line of the log says the shutdown began"
    tail -n "+$stopping_at" "$log" >"$log-stop"
    head -n "$stopping_at" "$log" >"$log-before-stop"
    require_line "$log-stop" 'Draining the import queue' "$2"
    require_line "$log-stop" 'The import queue has finished' "$2"
    forbid_own_line "$log-stop" 'did not finish within' "$2: every queue drained"
    require_line "$log-stop" 'Cleaned up' "$2: the database closed"
    require_line "$log-stop" 'The HTTP server has stopped' "$2: ended in order"
}

make_photos() {
    mkdir "$2"
    ffmpeg -nostdin -loglevel error -y -f lavfi -i "$4=size=640x480:rate=25" -frames:v "$1" -q:v 3 "$2/frame-%03d.jpg" ||
        fail "making photos" "ffmpeg -f lavfi -i $4 failed"
    find "$2" -type f | sort >>"$3"
}

import_faces_and_video() {
    local first_count waited imported status people face described

    ffmpeg -nostdin -loglevel error -y -f lavfi -i 'testsrc2=duration=3:size=640x360:rate=25' \
        -pix_fmt yuv420p "$work/clip.mp4" || fail "making the video" "ffmpeg -f lavfi failed"

    find -H "$photos_with_faces" -type f | sort >"$work/first"
    echo "$work/clip.mp4" >>"$work/first"
    first_count="$(grep -c . "$work/first" || true)"
    first_import="$(import_files "$work/first" "$url" "$token")"

    waited=0
    while :; do
        read_history "$url" "$token"
        if ! in_progress "$first_import"; then break; fi
        [ "$waited" -lt 300 ] || fail "the first import" "still in progress after 300 seconds"
        sleep 1
        waited=$((waited + 1))
    done
    imported="$(outcome_count "$first_import" imported)"
    [ "$imported" = "$first_count" ] || fail "the first import" \
        "$imported of $first_count files imported: $(sed -n "/id=\"importStatus-$first_import\"/,/<\/ul>/p" "$work/history" | grep '<li' | tr -s ' \n' ' ')"
    say "   $imported files imported"

    status="$(request "$work/body" -H "Authorization: Bearer $token" "$url/htmx/search/r/$repo?triaged=true&rpp=100")"
    [ "$status" = 200 ] || fail "listing the imported assets" "status $status"
    [ "$(lines_with 'data-media-type="video"' "$work/body")" = 1 ] || fail "the video" "the results hold no video asset"

    status="$(request "$work/body" -H "Authorization: Bearer $token" "$url/htmx/people/r/$repo/list?buckets=matched,unmatched&triaged=true")"
    people="$(lines_with ' data-person-id="' "$work/body")"
    if [ "$status" != 200 ] || [ "$people" -lt 1 ]; then
        fail "faces found" "status $status, and the People list holds $people people"
    fi
    face="$(sed -n "s/.*<img src=\"\(\/content\/r\/$repo\/[^\"]*\)\".*/\1/p" "$work/body" | head -n 1)"
    [ -n "$face" ] || fail "faces found" "no person of the People list has a cover face"
    status="$(request "$work/body" -H "Authorization: Bearer $token" "$url$face")"
    if [ "$status" != 200 ] || [ ! -s "$work/body" ]; then
        fail "a face's image" "$face answered $status"
    fi
    say "   $people people found, and a face's image is served"

    status="$(request "$work/body" -H "Authorization: Bearer $token" "$url/htmx/search/r/$repo?describe=a%20person&triaged=true&rpp=100")"
    described="$(sed -n 's/.*data-results-total="\([0-9]*\)".*/\1/p' "$work/body" | head -n 1)"
    if [ "$status" != 200 ] || [ "${described:-0}" -lt 1 ]; then
        fail "Scene embeddings written" "a Describe search answered $status with ${described:-no} results"
    fi
    say "   a Describe search finds $described images"
}

add_folder() {
    local status
    status="$(request "$work/body" --dump-header "$work/headers" -H "Authorization: Bearer $token" \
        -H 'Content-Type: application/json' --data "{\"name\":\"$2\",\"path\":\"$3\"}" "$url/htmx/$1/r/$repo/add")"
    if [ "$status" != 200 ] || ! grep -q -i '^app-success-detail:' "$work/headers"; then
        fail "adding \"$2\" to the $1" "status $status: $(head -c 300 "$work/body")"
    fi
}

import_by_file_event() {
    local waited=0 tree
    add_folder external-folders Events "$1"
    shift
    while ! server_log | grep -F 'is watched for changes at' | grep -q -F '"Events"'; do
        [ "$waited" -lt 60 ] || fail "the External folder is watched" \
            "after 60 seconds: $(server_log | grep -F 'is not watched' | tail -n 1 | cut -c1-300)"
        sleep 1
        waited=$((waited + 1))
    done
    sleep 5

    "$@" || fail "putting a photo in the External folder's directory" "$* failed"
    waited=0
    while :; do
        tree="$(request "$work/body" -H "Authorization: Bearer $token" "$url/api/folder/r/$repo/tree")"
        if [ "$tree" = 200 ] && grep -q '"name":"Events","numOfChildren":0,"numOfAssets":1,' "$work/body"; then break; fi
        [ "$waited" -lt 60 ] || fail "a file event starts a scan" \
            "60 seconds after a photo came, the External folder has no asset"
        sleep 1
        waited=$((waited + 1))
    done
    say "   a photo that came to an External folder's directory is an asset ${waited}s later, by a file event"
}

prepare_for_backup() {
    add_folder watch-folders Watched "$1"
    read_library "$work/library"
}

read_library() {
    local into="$1" status content
    mkdir "$into"
    status="$(request "$work/body" -H "Authorization: Bearer $token" "$url/htmx/search/r/$repo?triaged=true&rpp=100")"
    [ "$status" = 200 ] || fail "listing the assets" "status $status"
    sed -n 's/.*<div class="drag-drop" data-asset-id="\([^"]*\)".*/\1/p' "$work/body" | sort >"$into/assets"
    sed -n -e '/data-is-external="true"/,/ data-asset-id="/d' \
        -e 's/.*<div class="drag-drop" data-asset-id="\([^"]*\)".*/file\/\1/p' "$work/body" >"$work/contents"
    [ -s "$work/contents" ] || fail "reading the Library" "the results list no asset with an original of its own"
    status="$(request "$work/body" -H "Authorization: Bearer $token" "$url/htmx/people/r/$repo/list?buckets=matched,unmatched&triaged=true")"
    [ "$status" = 200 ] || fail "listing the people" "status $status"
    sed -n 's/.* data-person-id="\([^"]*\)".*/\1/p' "$work/body" | sort -u >"$into/people"
    if [ ! -s "$into/assets" ] || [ ! -s "$into/people" ]; then
        fail "reading the Library" "$(grep -c . "$into/assets" || true) assets and $(grep -c . "$into/people" || true) people"
    fi

    {
        sed 's/^/preview\//' "$into/assets"
        sed -n "s/.*<img src=\"\/content\/r\/$repo\/\([^\"]*\)\".*/\1/p" "$work/body"
    } >>"$work/contents"
    while IFS= read -r content; do
        status="$(request "$into/$(printf '%s' "$content" | tr / -)" -H "Authorization: Bearer $token" "$url/content/r/$repo/$content")"
        [ "$status" = 200 ] || fail "reading the Library" "$content answered $status"
    done <"$work/contents"
}

back_up() {
    local directory="$1" format="$2" status waited=0 weekday name
    weekday=$((($(date +%u) + 2) % 7 + 1))
    status="$(request "$work/body" -H "Authorization: Bearer $token" -H 'Content-Type: application/json' \
        --data "{\"destination\":\"$directory\",\"format\":\"$format\",\"keep_count\":\"7\",\"schedule_kind\":\"weekly\",\"schedule_weekday\":\"$weekday\",\"schedule_minute\":\"03:00\"}" \
        "$url/htmx/backup/r/$repo")"
    if [ "$status" != 200 ] || grep -q 'class="error"' "$work/body"; then
        fail "saving the Backup page" "status $status: $(grep 'class="error"' "$work/body" | head -c 500)"
    fi
    status="$(request "$work/body" -H "Authorization: Bearer $token" -X POST "$url/htmx/backup/r/$repo/start")"
    [ "$status" = 204 ] || fail "Back up now" "status $status: $(head -c 300 "$work/body")"

    while :; do
        status="$(request "$work/body" -H "Authorization: Bearer $token" "$url/htmx/backup/r/$repo/status")"
        [ "$status" = 200 ] || fail "the backup's status" "status $status: $(head -c 300 "$work/body")"
        grep -q 'aria-label="Backup progress"' "$work/body" || break
        [ "$waited" -lt 120 ] || fail "the $format backup" "still under way after 120 seconds"
        sleep 1
        waited=$((waited + 1))
    done
    grep -r -q -F 'class="missing"' "$repo_root/altitude/views" || fail "the script's own check of missing originals" \
        "no template in altitude/views has class=\"missing\""
    if ! grep -q 'status-chip succeeded' "$work/body" || grep -q 'class="missing"' "$work/body"; then
        fail "the $format backup" "it did not succeed with every original:" "$(grep -E 'status-chip|class="(failure|missing)"' "$work/body")"
    fi

    status="$(request "$work/body" -H "Authorization: Bearer $token" "$url/htmx/backup/r/$repo/list")"
    name="$(sed -n 's/.*docker compose run --rm altitude --restore .*\(altitude-[0-9TZ.zip]*\).*/\1/p' "$work/body" | head -n 1)"
    if [ "$status" != 200 ] || [ -z "$name" ]; then
        fail "the list of the Backups" "status $status, and no command to restore one: $(head -c 300 "$work/body")"
    fi
    backup="$directory/$name"
    say "   the $format backup $name succeeded, with no original missing"
}

require_restored() {
    local status difference
    sign_in
    read_library "$work/restored-library"
    difference="$(diff -r "$work/library" "$work/restored-library" 2>&1 | head -n 10 || true)"
    [ -z "$difference" ] || fail "the restored Library" "it differs from the one that was backed up:" "$difference"
    say "   the Admin signs in; $(grep -c . "$work/library/assets") assets with their originals and Previews and $(grep -c . "$work/library/people") people are the same"

    status="$(request "$work/body" -H "Authorization: Bearer $token" "$url/htmx/watch-folders/r/$repo/list")"
    if [ "$status" != 200 ] || [ "$(lines_with 'status-chip paused' "$work/body")" != 1 ]; then
        fail "the restored Watch folder is paused" "status $status: $(grep 'status-chip' "$work/body" | head -n 3)"
    fi
    status="$(request "$work/body" -H "Authorization: Bearer $token" "$url/settings/backup/r/$repo")"
    if [ "$status" != 200 ] || ! grep -q '<option value="off" selected>' "$work/body"; then
        fail "the restored server's schedule is off" "status $status: $(grep '<option value="[a-z]*" selected>' "$work/body")"
    fi
    status="$(request "$work/body" -H "Authorization: Bearer $token" -X POST "$url/htmx/backup/r/$repo/start")"
    [ "$status" = 409 ] || fail "a restored server backs nothing up unasked" "Back up now answered $status, not 409"
    say "   its Watch folder is paused, the backup schedule is off, and Back up now is refused"
}
