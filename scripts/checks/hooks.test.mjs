import { after, before, test } from "node:test"
import assert from "node:assert/strict"
import { spawnSync } from "node:child_process"
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs"
import { tmpdir } from "node:os"
import { join } from "node:path"

import { ROOT, read } from "./sources.mjs"

const SERVER_GUIDE = "altitude/AGENTS.md"
const FRONTEND_GUIDE = "altitude/views/AGENTS.md"
const SUITE = "altitude/test/src/altitude/core/unit/NameKeyTests.scala"

let folder
before(() => (folder = mkdtempSync(join(tmpdir(), "altitude-hooks-"))))
after(() => rmSync(folder, { recursive: true, force: true }))

/** What a hook decides on a tool call, after the messages of a session's transcript */
function decision(hook, toolName, toolInput, messages = []) {
    const transcript = join(folder, "session.jsonl")
    writeFileSync(
        transcript,
        messages.map((message) => JSON.stringify(message) + "\n").join(""),
    )
    const run = spawnSync("node", [join(ROOT, ".claude/hooks", hook)], {
        input: JSON.stringify({
            hook_event_name: "PreToolUse",
            tool_name: toolName,
            tool_input: toolInput,
            transcript_path: transcript,
            cwd: ROOT,
        }),
        env: { ...process.env, CLAUDE_PROJECT_DIR: ROOT },
        encoding: "utf8",
    })
    assert.equal(run.status, 0, run.stderr)
    return run.stdout
        ? JSON.parse(run.stdout).hookSpecificOutput.permissionDecision
        : "allow"
}

const answered = (text) => ({
    type: "user",
    message: { content: [{ type: "tool_result", content: text }] },
})
const numbered = (text, from = 1) =>
    text
        .split("\n")
        .map((line, i) => `${from + i}\t${line}`)
        .join("\n")
const compaction = { type: "system", subtype: "compact_boundary" }

const edit = (path) => ({
    file_path: join(ROOT, path),
    old_string: "a",
    new_string: "b",
})
const guides = (call, messages) =>
    decision("require-guides.mjs", ...call, messages)

test("An edit under altitude/ needs the whole guide in the session, however it was read", () => {
    const call = ["Edit", edit("altitude/src/altitude/core/App.scala")]
    const guide = read(SERVER_GUIDE)
    const lines = guide.split("\n")
    const half = Math.floor(lines.length / 2)

    assert.equal(guides(call, []), "deny")
    assert.equal(guides(call, [answered(numbered(lines[0]))]), "deny")
    assert.equal(
        guides(call, [answered(numbered(lines.slice(0, half).join("\n")))]),
        "deny",
    )
    assert.equal(guides(call, [answered(numbered(guide))]), "allow")
    assert.equal(guides(call, [answered(guide)]), "allow")
    assert.equal(
        guides(call, [
            answered(numbered(lines.slice(0, half).join("\n"))),
            answered(numbered(lines.slice(half).join("\n"), half + 1)),
        ]),
        "allow",
    )
    assert.equal(guides(call, [answered(guide), compaction]), "deny")
})

test("A template, a script or a stylesheet needs the frontend guide too", () => {
    const server = answered(read(SERVER_GUIDE))
    for (const path of [
        "altitude/views/index.scala.html",
        "altitude/static/js/global.js",
        "altitude/static/css/core.css",
    ]) {
        const call = ["Edit", edit(path)]
        assert.equal(guides(call, [server]), "deny", path)
        assert.equal(
            guides(call, [server, answered(read(FRONTEND_GUIDE))]),
            "allow",
            path,
        )
    }
    assert.equal(guides(["Edit", edit("README.md")], []), "allow")
})

test("A shell command or an IDE tool that writes under altitude/ needs the guides, one that only reads does not", () => {
    for (const command of [
        "sed -i '' 's/a/b/' altitude/src/altitude/core/App.scala",
        "perl -pi -e 's/a/b/' altitude/static/css/core.css",
        "cat > altitude/views/new.scala.html <<'EOF'\nx\nEOF",
        "echo x | tee -a altitude/resources/reference.conf",
        "python3 - <<'E'\nopen('altitude/src/A.scala', 'w').write(x)\nE",
        "git apply x.patch --include='altitude/src/*'",
        "cd altitude && sed -i '' 's/a/b/' src/altitude/core/App.scala",
        "cd altitude/static/css; echo x >> core.css",
        "cp /tmp/x.css 'altitude/static/css/x.css'",
        "python3 -c \"p='altitude/src/A.scala'; open(p,'w').write('x')\"",
    ])
        assert.equal(guides(["Bash", { command }], []), "deny", command)

    for (const command of [
        "cat altitude/src/altitude/core/App.scala",
        "grep -rn x altitude/src > /tmp/found",
        "grep -c x altitude/src/A.scala 2>/dev/null",
        "sed -n 1,5p altitude/static/css/core.css",
        "sed -i '' 's/a/b/' README.md",
        "make test-js",
        "git diff -- altitude/src | tee /tmp/altitude/src/x",
        "cp altitude/src/A.scala /tmp/x",
        "echo 'a -> altitude/src/x'",
        "git commit -m 'Move a => altitude/src/b'",
        "awk '$1 > 3' altitude/src/A.scala",
        "python3 -c \"open('/tmp/o','w').write(open('altitude/src/A.scala').read())\"",
    ])
        assert.equal(guides(["Bash", { command }], []), "allow", command)

    assert.equal(
        guides(
            [
                "mcp__idea__apply_patch",
                {
                    patch: "*** Update File: altitude/src/altitude/core/App.scala",
                },
            ],
            [],
        ),
        "deny",
    )
})

test("An edit inside a Scala test needs that test's comment in the session", () => {
    const source = read(SUITE)
    const start = source.indexOf("\n  test(")
    const comment = source.slice(
        source.indexOf("/**", start),
        source.indexOf("*/", start) + 2,
    )
    const body = source
        .slice(source.indexOf("*/", start) + 2)
        .split("\n")
        .find((line) => line.trim())
    const oldString = source.slice(
        source.indexOf(comment) + comment.length,
        source.indexOf(body, start) + body.length,
    )
    const comments = (toolInput, messages) =>
        decision("require-test-comments.mjs", "Edit", toolInput, messages)
    const call = {
        file_path: join(ROOT, SUITE),
        old_string: oldString,
        new_string: "x",
    }

    assert.equal(comments(call, []), "deny")
    assert.equal(comments(call, [answered("/** hidden */")]), "deny")
    assert.equal(comments(call, [answered(numbered(comment))]), "allow")
    assert.equal(
        comments({ ...call, old_string: comment + oldString }, []),
        "allow",
    )
    const importLine = source.match(/^import .*$/m)[0]
    assert.equal(comments({ ...call, old_string: importLine }, []), "allow")
    assert.equal(comments(edit("README.md"), []), "allow")
})

test("A pull request needs a body that starts with the Description heading", () => {
    const create = (command) =>
        decision("check-pr-body.mjs", "Bash", { command })
    const body = join(folder, "body.md")

    writeFileSync(body, "# Description\n\nWhat it does")
    assert.equal(create(`gh pr create --title x --body-file ${body}`), "allow")
    assert.equal(create(`gh pr create -t x -F "${body}"`), "allow")
    writeFileSync(body, "## Summary\n")
    assert.equal(create(`gh pr create --title x --body-file ${body}`), "deny")

    assert.equal(create(`gh pr create --body "# Description\n\nx"`), "allow")
    assert.equal(
        create(
            `gh pr create --title x --body "$(cat <<'EOF'\n# Description\n\nx\nEOF\n)"`,
        ),
        "allow",
    )
    assert.equal(create(`gh pr create --body "Fixes it"`), "deny")
    assert.equal(create("gh pr create --fill"), "deny")
    assert.equal(create("gh pr view 12"), "allow")
    assert.equal(create("gh pr create --help"), "allow")
    assert.equal(create('grep -rn "gh pr create" docs'), "allow")
    assert.equal(
        create(
            "cat > /tmp/new.md <<'EOF'\n# Description\n\nx\nEOF\ngh pr create --title x --body-file /tmp/new.md",
        ),
        "allow",
    )
    assert.equal(create('gh pr create --body-file "$FOLDER/x.md"'), "deny")
    assert.equal(create("git log --grep 'gh pr created'"), "allow")
})

test("Every hook that the settings name is a file of the project", () => {
    const commands = Object.values(
        JSON.parse(read(".claude/settings.json")).hooks,
    )
        .flat()
        .flatMap((entry) => entry.hooks.map((hook) => hook.command))
    assert.notEqual(commands.length, 0)
    for (const command of commands)
        readFileSync(
            join(ROOT, command.match(/"\$CLAUDE_PROJECT_DIR"\/(\S+)/)[1]),
        )
})
