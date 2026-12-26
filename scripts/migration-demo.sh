#!/bin/sh
set -eu

launcher="$PWD/out/altitude/test/launcher.dest/run"

scratch=$(mktemp -d "${TMPDIR:-/tmp}/altitude-migration-demo.XXXXXX")
trap 'rm -rf "$scratch"' EXIT
cd "$scratch"

export ORT_DISABLE_TELEMETRY=1
export JAVA_OPTS="-Dlogback.configurationFile=logback-dev.xml -Dserver.port=${PORT:-0}"
# Not through Mill, which does not wait for the demo to stop
"$launcher" ${FAIL:+fail} &
demo=$!
trap 'kill $demo; wait $demo' INT TERM HUP
wait $demo
