#!/bin/sh
# Runs the demo of the upgrade page (MigrationDemo) in a scratch folder, and deletes the folder once the demo has stopped.
# Run as `make migration-demo`, which builds the demo first.
#
# The demo is started without Mill, which would not wait for it to stop. This also leaves Mill free to build a change.
set -eu

launcher="$PWD/out/altitude/test/launcher.dest/run"

scratch=$(mktemp -d "${TMPDIR:-/tmp}/altitude-migration-demo.XXXXXX")
trap 'rm -rf "$scratch"' EXIT
cd "$scratch"

export ORT_DISABLE_TELEMETRY=1
export JAVA_OPTS="-Dlogback.configurationFile=logback-dev.xml -Dserver.port=${PORT:-0}"
"$launcher" ${FAIL:+fail} &
demo=$!
trap 'kill $demo; wait $demo' INT TERM HUP
wait $demo
