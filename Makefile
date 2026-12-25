SHELL=/bin/sh

run:
	ALTITUDE_ENV=dev ./mill altitude.run

watch:
	ALTITUDE_ENV=dev ./mill -w altitude.runBackground

compile:
	./mill altitude.compile

clean:
	rm -rf out
	./mill clean

clear-db:
	ALTITUDE_ENV=dev ./mill altitude.runMain altitude.tools.clearDb

# The native jars, one per platform, all built on this machine: each altitude.platformJar run takes its natives from
# ALTITUDE_PLATFORM, and each jar is copied out of the task's folder, which the next run replaces, into out/dist-jars/.
DIST_PLATFORMS = linux-x86_64 linux-arm64 macosx-arm64 windows-x86_64

dist-jars:
	rm -rf out/dist-jars
	mkdir -p out/dist-jars
	for platform in $(DIST_PLATFORMS); do \
		ALTITUDE_PLATFORM=$$platform ./mill altitude.platformJar && \
		cp out/altitude/platformJar.dest/altitude-*-$$platform.jar out/dist-jars/ || exit 1; \
	done
	ls -l out/dist-jars

# Starts this machine's native jar (./mill altitude.platformJar first) from a scratch folder, imports into it, stops it and starts
# it again, checking what the jar promises; JAR=<path> tests another. See the script.
smoke-jar:
	bash scripts/smoke-jar.sh $(JAR)

# Vendors the tokentweak package (the design tweaks panel) into altitude/static/js/lib; see the README there.
vendor-tokentweak:
	sh scripts/vendor-tokentweak.sh $(TOKENTWEAK)

# Downloads the sample Library images for browser checks into the per-user cache, once, and prints their folder.
sample-images:
	@sh scripts/sample-images.sh

# The user guide's animated figures, made from this machine's native jar on a Library of sample photos and written to
# altitude/static/images/guide. SCENE=<name> makes one, FRESH=1 seeds the Library anew; see the README.
guide-figures:
	./mill altitude.platformJar
	cd scripts/guide-figures && npm ci --ignore-scripts --no-audit --no-fund && npx playwright install chromium
	SCENE=$(SCENE) FRESH=$(FRESH) node scripts/guide-figures/build.mjs

# Shows the upgrade page at work: a Migration of about two minutes on a scratch database, then the app. It prints the address and
# the Admin's login. Ctrl-C ends it and deletes the database. FAIL=1 makes a step fail once, to show Try again. PORT=<port>
# sets the port, which is otherwise any free one. To see a change to the page's JavaScript, run ./mill altitude.resources and
# reload the page. A change to its CSS or template needs a restart.
migration-demo:
	./mill altitude.test.launcher
	ALTITUDE_ENV=test PORT=$(PORT) FAIL=$(FAIL) sh scripts/migration-demo.sh

lint:
	npm run lint:fix
	npm run format
	./mill altitude.fix
	./mill mill.scalalib.scalafmt/


# Tests tagged Flaky (TestFocus.scala) are left out of every target but test-flaky and the focused ones
SKIP_FLAKY = -l flaky

# The JS tests first: they take a second and fail before the Scala bundles start
test: test-js test-db
	ALTITUDE_ENV=test ./mill -j4 altitude.test.testOnly '*SuiteBundle' -- $(SKIP_FLAKY)

test-flaky: test-db
	ALTITUDE_ENV=test ./mill -j4 altitude.test.testOnly '*SuiteBundle' -- -n flaky -oD

test-focused: test-db
	ALTITUDE_ENV=test ./mill -j4 altitude.test.testOnly '*SuiteBundle' -- -n focused -oD

test-focused-psql: test-db
	ALTITUDE_ENV=test ./mill -j1 altitude.test.testOnly *PostgresSuiteBundle -- -n focused -oD

test-focused-sqlite:
	ALTITUDE_ENV=test ./mill -j1 altitude.test.testOnly *SqliteSuiteBundle -- -n focused -oD

test-focused-unit:
	ALTITUDE_ENV=test ./mill -j1 altitude.test.testOnly *UnitSuiteBundle -- -n focused -oD

test-focused-controllers:
	ALTITUDE_ENV=test ./mill -j1 altitude.test.testOnly *ControllerSuiteBundle -- -n focused -oD

test-focused-object-store: test-garage
	ALTITUDE_ENV=test ./mill -j1 altitude.test.testOnly *ObjectStoreSuiteBundle -- -n focused -oD

test-psql: test-db
	ALTITUDE_ENV=test ./mill -j1 altitude.test.testOnly *PostgresSuiteBundle --show-output -- $(SKIP_FLAKY)

test-sqlite:
	ALTITUDE_ENV=test ./mill -j1 altitude.test.testOnly *SqliteSuiteBundle --show-output -- $(SKIP_FLAKY)

test-unit:
	ALTITUDE_ENV=test ./mill altitude.test.testOnly *UnitSuiteBundle --show-output -- $(SKIP_FLAKY)

test-controllers:
	ALTITUDE_ENV=test ./mill altitude.test.testOnly *ControllerSuiteBundle --show-output -- $(SKIP_FLAKY)

# Against Garage, unless ALTITUDE_TEST_OBJECT_STORE_* name another Object store (TestObjectStore)
test-object-store: test-garage
	ALTITUDE_ENV=test ./mill altitude.test.testOnly *ObjectStoreSuiteBundle --show-output -- $(SKIP_FLAKY)

# The client modules' tests, under Node's built-in runner with no dependencies. Node's own localStorage and sessionStorage
# are off (a global from Node 25 on), so a module that reads a storage no suite stood in fails here as on any Node
test-js:
	node --no-experimental-webstorage --test 'scripts/test-js/*.test.mjs'

# The dev and test databases of a server run from the sources, and the tests' Garage; compose.yaml is Altitude itself
# under Docker
db:
	docker compose -f compose.dev.yaml -f compose.test.yaml up

# The test database and the Garage of the Object store bundle (compose.test.yaml), started unless they are up already;
# --wait returns once their health checks pass, and fails if one turns unhealthy. The dev container is in the same compose
# project but not in this file, so compose would call it an orphan: COMPOSE_IGNORE_ORPHANS keeps that warning out and
# leaves the container alone.
test-db:
	COMPOSE_IGNORE_ORPHANS=true docker compose -f compose.test.yaml up --wait

test-garage:
	COMPOSE_IGNORE_ORPHANS=true docker compose -f compose.test.yaml up --wait altitude_core_garage_test

.PHONY: dist-jars smoke-jar guide-figures migration-demo docker smoke-docker test-db test-garage

# Builds the image and loads it as altitude:local, for this machine's architecture. DOCKER_PLATFORM=linux/arm64 (or
# linux/amd64) builds the other one's, which needs QEMU for the image's one RUN:
# docker run --privileged --rm tonistiigi/binfmt --install arm64. The Dockerfile's cache mounts need BuildKit, so the
# docker-buildx package.
docker:
	docker buildx build --load $(if $(DOCKER_PLATFORM),--platform $(DOCKER_PLATFORM)) --tag altitude:local .

# Starts altitude:local, imports into it and stops it mid-import, checking what the image promises; see the script
smoke-docker:
	bash scripts/smoke-docker.sh
