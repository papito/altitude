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

DIST_PLATFORMS = linux-x86_64 linux-arm64 macosx-arm64 windows-x86_64

dist-jars:
	rm -rf out/dist-jars
	mkdir -p out/dist-jars
	for platform in $(DIST_PLATFORMS); do \
		ALTITUDE_PLATFORM=$$platform ./mill altitude.platformJar && \
		cp out/altitude/platformJar.dest/altitude-*-$$platform.jar out/dist-jars/ || exit 1; \
	done
	ls -l out/dist-jars

smoke-jar:
	bash scripts/smoke-jar.sh $(JAR)

vendor-tokentweak:
	sh scripts/vendor-tokentweak.sh $(TOKENTWEAK)

sample-images:
	@sh scripts/sample-images.sh

GUIDE_FIGURES_PACKAGES = scripts/guide-figures/node_modules/.package-lock.json

$(GUIDE_FIGURES_PACKAGES): scripts/guide-figures/package-lock.json
	cd scripts/guide-figures && npm ci --ignore-scripts --no-audit --no-fund && npx playwright install chromium

guide-figures: $(GUIDE_FIGURES_PACKAGES)
	./mill altitude.platformJar
	SCENE=$(SCENE) FRESH=$(FRESH) node scripts/guide-figures/build.mjs

screenshots: $(GUIDE_FIGURES_PACKAGES)
	./mill altitude.platformJar
	SCENE=$(SCENE) FRESH=$(FRESH) node scripts/guide-figures/screenshots.mjs

migration-demo:
	./mill altitude.test.launcher
	ALTITUDE_ENV=test PORT=$(PORT) FAIL=$(FAIL) sh scripts/migration-demo.sh

lint:
	npm run lint:fix
	npm run format
	./mill altitude.fix
	./mill mill.scalalib.scalafmt/

SKIP_FLAKY = -l flaky

test: check test-js test-db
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

test-object-store: test-garage
	ALTITUDE_ENV=test ./mill altitude.test.testOnly *ObjectStoreSuiteBundle --show-output -- $(SKIP_FLAKY)

check:
	node --test 'scripts/checks/*.test.mjs'

# From Node 25 on, localStorage and sessionStorage are globals, which would hide a test that does not stub them
test-js:
	node --no-experimental-webstorage --test 'scripts/test-js/*.test.mjs'

db:
	docker compose -f compose.dev.yaml -f compose.test.yaml up

test-db:
	COMPOSE_IGNORE_ORPHANS=true docker compose -f compose.test.yaml up --wait

test-garage:
	COMPOSE_IGNORE_ORPHANS=true docker compose -f compose.test.yaml up --wait altitude_core_garage_test

.PHONY: dist-jars smoke-jar guide-figures screenshots migration-demo docker smoke-docker test-db test-garage

docker:
	docker buildx build --load $(if $(DOCKER_PLATFORM),--platform $(DOCKER_PLATFORM)) --tag altitude:local .

smoke-docker:
	bash scripts/smoke-docker.sh
