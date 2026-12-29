import { test } from "node:test"
import assert from "node:assert/strict"

import { files, git, read } from "./sources.mjs"

const ENGINES = ["postgres", "sqlite"]
const MIGRATIONS = "altitude/resources/migrations"
const REGISTRY = "altitude/src/altitude/core/service/migration/Migrations.scala"
// PostgreSQL's parent of the other tables, and the one row that SQLite draws numbers from
const WITHOUT_TRIGGER = ["_core", "person_label"]
// A shipped step that failed for some users and was corrected with the same result, as `<engine>/<version>/<key>.sql`
const CORRECTED = []

const withoutComments = (sql) => sql.replace(/--.*$/gm, "")
const statements = (sql) => withoutComments(sql).replace(/\s+/g, " ").trim()

/** The registered versions, each with the keys of its steps and of those that are scripts */
const versionsIn = (registry) =>
    registry
        .match(/val VERSIONS[\s\S]*?\n {2}\)/)[0]
        .split("MigrationVersion(")
        .slice(1)
        .map((version) => ({
            number: Number(version.match(/^\s*(\d+)/)[1]),
            steps: [...version.matchAll(/Step\(\s*"([\w-]+)"/g)].map(
                (m) => m[1],
            ),
            scripts: [...version.matchAll(/\bScriptStep\(\s*"([\w-]+)"/g)].map(
                (m) => m[1],
            ),
        }))

const versions = versionsIn(read(REGISTRY))

function shippedCommit(t) {
    try {
        return git("merge-base", "HEAD", "origin/trunk").trim()
    } catch (error) {
        if (process.env.CI) throw error
        t.skip("There is no origin/trunk to compare with")
        return null
    }
}
const shipped = (commit, path) => git("show", `${commit}:${path}`)

test("Every table has the trigger that stamps updated_at, or the one that refuses an update", () => {
    for (const engine of ENGINES) {
        const schema = withoutComments(read(`${MIGRATIONS}/${engine}/all.sql`))
        const tables = [...schema.matchAll(/^CREATE TABLE (\w+)/gm)].map(
            (m) => m[1],
        )
        const triggers = new Set(
            [
                ...schema.matchAll(
                    /^CREATE TRIGGER (\w+)_(?:updated_at|append_only)\s+(?:BEFORE|AFTER) UPDATE\b[\s\S]*?\bON (\w+)/gm,
                ),
            ]
                .filter(([, name, table]) => name === table)
                .map((m) => m[1]),
        )
        assert.ok(tables.length > 30, engine)
        assert.deepEqual(
            tables.filter(
                (table) =>
                    !triggers.has(table) && !WITHOUT_TRIGGER.includes(table),
            ),
            [],
            `${engine}: add <table>_updated_at, or <table>_append_only for rows that are never written again`,
        )
    }
})

test("The schema versions are numbered consecutively, and each script exists for both engines", () => {
    assert.deepEqual(
        versions.map(({ number }) => number),
        versions.map((_, i) => i + 2),
    )
    const registered = versions.flatMap(({ number, scripts }) =>
        ENGINES.flatMap((engine) =>
            scripts.map(
                (key) => `${MIGRATIONS}/${engine}/${number}/${key}.sql`,
            ),
        ),
    )
    const present = files(
        /^altitude\/resources\/migrations\/\w+\/\d+\/.*\.sql$/,
    )
    assert.deepEqual(present.toSorted(), registered.toSorted())
})

test("A Migration script leaves its transaction alone", () => {
    const found = files(
        /^altitude\/resources\/migrations\/\w+\/\d+\/.*\.sql$/,
    ).filter((path) =>
        /\b(COMMIT|ROLLBACK|CONCURRENTLY)\b/i.test(withoutComments(read(path))),
    )
    assert.deepEqual(found, [])
})

test("A change to all.sql comes with a new schema version", (t) => {
    const commit = shippedCommit(t)
    if (!commit) return
    const changed = ENGINES.map(
        (engine) => `${MIGRATIONS}/${engine}/all.sql`,
    ).filter(
        (path) => statements(read(path)) !== statements(shipped(commit, path)),
    )
    const added = versions.length - versionsIn(shipped(commit, REGISTRY)).length
    assert.ok(
        changed.length === 0 || added > 0,
        `The schema is frozen. Add a version to Migrations.VERSIONS that makes the same change to an existing database, as .claude/skills/make-migration/SKILL.md says: ${changed}`,
    )
})

test("A schema version that has shipped never changes", (t) => {
    const commit = shippedCommit(t)
    if (!commit) return
    const before = versionsIn(shipped(commit, REGISTRY))
    assert.deepEqual(versions.slice(0, before.length), before)

    const scripts = git(
        "ls-tree",
        "-r",
        "--name-only",
        commit,
        MIGRATIONS,
        "altitude/test/resources/schema-scripts/version-1",
    )
        .split("\n")
        .filter((path) => /\/(\d+\/[^/]+|version-1\/\w+\/all)\.sql$/.test(path))
        .filter((path) => !CORRECTED.some((script) => path.endsWith(script)))
    assert.notEqual(scripts.length, 0)
    const present = new Set(files(/\.sql$/))
    assert.deepEqual(
        scripts.filter(
            (path) =>
                !present.has(path) || read(path) !== shipped(commit, path),
        ),
        [],
        "Put the change into a later version. A step corrected with the same result goes into CORRECTED",
    )
})
