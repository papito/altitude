/**
 * The Edit panel's changes and their save (`altitude/static/js/edit/edit-session.js`) over a fake server. Run by
 * `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

import {
    createEditSession,
    SaveStatus,
} from "../../altitude/static/js/edit/edit-session.js"
import { defaults, normalize } from "../../altitude/static/js/edit/recipe.js"

const version = (number, fileKey = `key${number}`) => ({
    version: number,
    fileKey,
})

const exposure = (value) => normalize({ ...defaults(), exposure: value })

/**
 * A session on version 1 of an asset. Each save waits until the test answers it with `answer`, or lets it fail with `fail`.
 * `told` notes what the session reports.
 */
function started() {
    const sent = []
    const waiting = []
    const told = []
    const session = createEditSession({
        assetId: "a",
        latest: version(1),
        save: ({ seen, recipe }) => {
            sent.push([seen.version, recipe.exposure])
            return new Promise((resolve, reject) =>
                waiting.push({ resolve, reject }),
            )
        },
        onLatest: (latest) => told.push(`version ${latest.version}`),
        onConflict: (_, { mayBeSaved }) =>
            told.push(mayBeSaved ? "conflict, may be saved" : "conflict"),
        onFailure: (error) => told.push(error.message),
        isRefusal: (error) => error.message === "refused",
    })
    const settle = async (act) => {
        act(waiting.shift())
        await new Promise((resolve) => setImmediate(resolve))
    }
    return {
        session,
        sent,
        told,
        answer: (reply) => settle(({ resolve }) => resolve(reply)),
        fail: (message) => settle(({ reject }) => reject(new Error(message))),
    }
}

test("An Edit appears immediately and is saved once when Done is pressed", async () => {
    const { session, sent, told, answer } = started()

    assert.equal(session.commit(exposure(0.5)), true)
    assert.equal(session.commit(exposure(0.5)), false)
    assert.equal(session.commit(exposure(1)), true)
    assert.equal(session.snapshot().recipe.exposure, 1)
    assert.deepEqual(sent, [])

    session.done()
    assert.equal(session.snapshot().status, SaveStatus.saving)
    await answer({ latest: version(2) })
    assert.deepEqual(sent, [[1, 1]])
    assert.deepEqual(told, ["version 2"])
    assert.equal(session.snapshot().status, SaveStatus.saved)

    // The next Edit starts at zero, on the new version
    assert.equal(session.snapshot().recipe.exposure, 0)
    session.done()
    assert.equal(sent.length, 1)
    session.commit(exposure(0.3))
    session.done()
    assert.deepEqual(sent.at(-1), [2, 0.3])
})

test("Undo and Redo step through the pending changes, which are counted, and Cancel drops them all", () => {
    const { session, sent } = started()
    assert.equal(session.snapshot().canUndo, false)
    session.commit(exposure(0.5))
    session.commit(exposure(1))
    assert.equal(session.snapshot().heldCount, 2)

    assert.equal(session.undo(), true)
    assert.equal(session.snapshot().recipe.exposure, 0.5)
    assert.equal(session.snapshot().heldCount, 1)
    assert.equal(session.redo(), true)
    assert.equal(session.snapshot().recipe.exposure, 1)

    // A change after an Undo drops what Redo had
    session.undo()
    session.commit(exposure(2))
    assert.equal(session.snapshot().canRedo, false)

    session.cancel()
    assert.equal(session.snapshot().recipe.exposure, 0)
    assert.equal(session.snapshot().heldCount, 0)
    assert.equal(session.snapshot().canUndo, false)
    session.done()
    assert.deepEqual(sent, [])
})

test("Changes that lead back to the version as it is are nothing to save", () => {
    const { session, sent } = started()
    session.commit(exposure(0.5))
    session.commit(exposure(0))
    assert.equal(session.snapshot().heldCount, 0)
    assert.equal(session.hasUnsaved(), false)
    session.done()
    assert.deepEqual(sent, [])
})

test("A failed save keeps the changes, nothing can be changed while saving, and no Undo goes back past a Done", async () => {
    const { session, sent, told, answer, fail } = started()
    session.commit(exposure(0.5))
    session.commit(exposure(1))
    session.commit(exposure(2))
    session.undo()

    session.done()
    const saving = session.snapshot()
    assert.equal(saving.locked, true)
    assert.equal(saving.canUndo, false)
    assert.equal(saving.canRedo, false)
    assert.equal(session.hasUnsaved(), true)
    assert.equal(session.commit(exposure(3)), false)
    assert.equal(session.undo(), false)
    assert.equal(session.redo(), false)
    session.cancel()
    session.done()
    assert.deepEqual(sent, [[1, 1]])
    assert.equal(session.snapshot().recipe.exposure, 1)

    await fail("offline")
    assert.deepEqual(told, ["offline"])
    assert.equal(session.snapshot().locked, false)
    assert.equal(session.snapshot().recipe.exposure, 1)
    assert.equal(session.snapshot().heldCount, 2)
    assert.equal(session.redo(), true)
    assert.equal(session.undo(), true)

    session.done()
    await answer({ latest: version(2) })
    assert.deepEqual(sent, [
        [1, 1],
        [1, 1],
    ])
    assert.equal(session.undo(), false)
    assert.equal(session.redo(), false)
    assert.equal(session.snapshot().recipe.exposure, 0)
    assert.equal(session.hasUnsaved(), false)
})

test("Nothing can be changed while another change of the asset runs, and the next Edit starts on its version", async () => {
    const { session, sent } = started()
    const unlock = session.lock("Deleting version 1…")
    assert.equal(session.snapshot().locked, true)
    assert.equal(session.snapshot().otherChange, "Deleting version 1…")
    assert.equal(session.hasUnsaved(), false)
    assert.equal(session.commit(exposure(0.5)), false)

    session.moveTo(version(2))
    assert.equal(session.commit(exposure(0.5)), false)

    unlock()
    assert.equal(session.snapshot().locked, false)
    assert.equal(session.commit(exposure(0.5)), true)
    session.done()
    assert.deepEqual(sent, [[2, 0.5]])
})

test("A conflict drops the changes, reports it and starts from the newer version", async () => {
    const { session, told, answer } = started()
    session.commit(exposure(0.5))
    session.done()
    await answer({ latest: version(3), isConflict: true })

    assert.deepEqual(told, ["version 3", "conflict"])
    assert.equal(session.snapshot().status, SaveStatus.conflict)
    assert.equal(session.snapshot().version, 3)
    assert.equal(session.snapshot().heldCount, 0)
    assert.equal(session.snapshot().canUndo, false)
})

test("An Edit that gives the same file starts at zero on the same version and reports none", async () => {
    const { session, told, answer } = started()
    session.commit(exposure(0.5))
    session.done()
    await answer({ latest: version(1) })

    assert.deepEqual(told, [])
    assert.equal(session.snapshot().status, SaveStatus.idle)
    assert.equal(session.snapshot().heldCount, 0)
})

test("Changes made on a version that is no longer the latest are dropped with a report, also after a failed save", async () => {
    const { session, told, fail } = started()
    session.moveTo(version(2))
    assert.deepEqual(told, [])

    session.commit(exposure(0.5))
    session.moveTo(version(2))
    assert.equal(session.snapshot().heldCount, 1)
    session.moveTo(version(3))
    assert.deepEqual(told, ["conflict"])
    assert.equal(session.snapshot().heldCount, 0)

    session.commit(exposure(0.5))
    session.done()
    session.moveTo(version(4))
    assert.deepEqual(told, ["conflict"])
    await fail("refused")
    assert.deepEqual(told, ["conflict", "version 4", "conflict"])
    assert.equal(session.snapshot().version, 4)
})

test("After a save without an answer, a newer version is reported as one that may have the changes", async () => {
    const { session, told, answer, fail } = started()
    session.commit(exposure(0.5))
    session.done()
    await fail("offline")
    session.done()
    await fail("refused")
    session.cancel()
    session.commit(exposure(0.5))
    session.done()
    await answer({ latest: version(2), isConflict: true })
    assert.deepEqual(told.slice(-1), ["conflict, may be saved"])

    session.commit(exposure(0.5))
    session.moveTo(version(3))
    assert.deepEqual(told.slice(-1), ["conflict"])
})

test("An asset shown again while its Edit is saved never gets the Edit twice", async () => {
    const { session, told, answer } = started()
    session.commit(exposure(0.5))
    session.done()

    // The page reads the new version before the save has its answer
    session.moveTo(version(2))
    assert.equal(session.snapshot().recipe.exposure, 0)
    assert.equal(session.snapshot().locked, true)
    assert.equal(session.commit(exposure(1)), false)

    await answer({ latest: version(2) })
    assert.deepEqual(told, ["version 2"])
    assert.equal(session.snapshot().status, SaveStatus.saved)
    assert.equal(session.snapshot().recipe.exposure, 0)
})
