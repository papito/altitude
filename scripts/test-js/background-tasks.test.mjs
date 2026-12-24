/**
 * What the footer shows of the Background tasks (`altitude/static/js/stores/background-tasks.js`): whose turn it is, how
 * far along a task is, the panel's rows, and the outcome. Run by `make test-js`.
 */
import { mock, test } from "node:test"
import assert from "node:assert/strict"

import { createBackgroundTasksStore } from "../../altitude/static/js/stores/background-tasks.js"

mock.timers.enable({ apis: ["setTimeout"] })

const task = (id, more = {}) => ({
    id,
    label: id,
    phase: "importing",
    done: 1,
    total: 4,
    state: "running",
    ...more,
})
const stalled = (id) => task(id, { state: "stalled" })
const finished = (id) => task(id, { state: "finished" })
const failed = (id) => task(id, { state: "failed" })
const scan = (id, state = "running") =>
    task(id, { phase: "scanning", total: null, state })
const check = (id, state = "running") => task(id, { phase: "checking", state })

// The steps of a case
const lists =
    (...tasks) =>
    (store) =>
        store.receive({ classes: [{ class: "external_folder", tasks }] })
const turn = (store) => store.turn()

const idsOf = (tasks) => tasks.map(({ id }) => id)

test("Tasks under way take turns on the line", () => {
    const [a, b, c] = ["a", "b", "c"].map((id) => task(id))

    const cases = {
        "in the feed's order, starting over at its end": [
            [lists(a, b, c), "a"],
            [turn, "b"],
            [turn, "c"],
            [turn, "a"],
        ],
        "a single task keeps the line until it ends": [
            [lists(a), "a"],
            [turn, "a"],
            [lists(finished("a"))],
        ],
        "a stalled task is passed over while another one moves": [
            [lists(a, stalled("b"), c), "a"],
            [turn, "c"],
            [turn, "a"],
            [lists(stalled("a"), stalled("b"), c), "c"],
            [lists(stalled("a"), stalled("b"), stalled("c")), "c"],
            [turn, "a"],
            [turn, "b"],
        ],
        "a task that ends gives way to the one after it": [
            [lists(a, b, c), "a"],
            [turn, "b"],
            [lists(a, finished("b"), c), "c"],
        ],
        "a task that leaves the list gives way to the one after it": [
            [lists(a, b, c), "a"],
            [turn, "b"],
            [lists(a, c), "c"],
        ],
        "other tasks come and go without changing whose turn it is": [
            [lists(b, c), "b"],
            [lists(a, b), "b"],
            [turn, "a"],
        ],
    }

    for (const [name, steps] of Object.entries(cases)) {
        const store = createBackgroundTasksStore()
        steps.forEach(([happens, ...shown], step) => {
            happens(store)
            assert.deepEqual(idsOf(store.shown), shown, `${name}: step ${step}`)
        })
    }
})

test("A task under way never shows 100%, and one without a total shows a count, or what a backup copies first", () => {
    const store = createBackgroundTasksStore()

    for (const [done, total, share] of [
        [299, 300, "99%"],
        [300, 300, "99%"],
        [29, 100, "29%"],
        [0, 300, "0%"],
    ]) {
        const counted = task("a", { done, total })
        assert.equal(store.lineProgressOf(counted), share)
        assert.equal(store.shareOf(counted), share)
    }

    for (const [done, total] of [
        [12, null],
        [0, 0],
    ]) {
        const uncounted = task("a", { done, total })
        assert.match(store.lineProgressOf(uncounted), new RegExp(`^${done} `))
        assert.equal(store.shareOf(uncounted), "")
    }

    // Counts no files until the database is copied
    const backup = { phase: "backing_up", done: 0, total: null }
    for (const state of ["running", "stalled", "failed"]) {
        const text = store.rowProgressOf(task("a", { ...backup, state }))
        assert.match(text, /\w/)
        assert.doesNotMatch(text, /\d/)
    }
})

test("The panel leaves out finished scans and checks", () => {
    const store = createBackgroundTasksStore()

    lists(
        scan("finished scan", "finished"),
        check("finished check", "finished"),
        scan("scan under way"),
        check("failed check", "failed"),
        task("finished refresh", { phase: "refreshing", state: "finished" }),
        finished("finished Import"),
    )(store)

    assert.deepEqual(idsOf(store.tasks), [
        "scan under way",
        "failed check",
        "finished refresh",
        "finished Import",
    ])
})

test("The outcome tells how the tasks seen under way ended", () => {
    const [a, b] = ["a", "b"].map((id) => task(id))

    // Each with its steps, the outcome after them, and the outcome once the timer has run out
    const cases = {
        "a finished task": [[lists(a), lists(finished("a"))], "All done", ""],
        "a finished scan alone": [
            [lists(scan("NAS")), lists(scan("NAS", "finished"))],
            "Scanned NAS",
            "",
        ],
        "a finished check alone": [
            [lists(check("NAS")), lists(check("NAS", "finished"))],
            "Scanned NAS",
            "",
        ],
        "a scan that finishes after an Import": [
            [
                lists(a, scan("NAS")),
                lists(finished("a"), scan("NAS")),
                lists(finished("a"), scan("NAS", "finished")),
            ],
            "All done",
            "",
        ],
        "a scan that starts after an Import's outcome": [
            [
                lists(a),
                lists(finished("a")),
                lists(finished("a"), scan("NAS")),
                lists(finished("a"), scan("NAS", "finished")),
            ],
            "Scanned NAS",
            "",
        ],
        "a failure beside a finished task": [
            [lists(a, b), lists(finished("a"), failed("b"))],
            "1 task failed",
            "1 task failed",
        ],
        "a failure while another task runs": [
            [lists(a, b), lists(a, failed("b"))],
            "",
            "",
        ],
        "a failure that leaves the list just after the last task finishes": [
            [
                lists(a, failed("b")),
                lists(finished("a"), failed("b")),
                lists(finished("a")),
            ],
            "",
            "",
        ],
        "a page that opens on a finished task": [
            [lists(finished("a"))],
            "",
            "",
        ],
        "a page that opens on failed tasks": [
            [lists(failed("a"), failed("b"))],
            "2 tasks failed",
            "2 tasks failed",
        ],
        "a task that leaves the list without ending": [
            [lists(a), lists()],
            "",
            "",
        ],
        "a task that leaves without ending after another finished": [
            [lists(a, b), lists(finished("a"), b), lists(finished("a"))],
            "",
            "",
        ],
        "a new task that cuts the outcome short, then leaves": [
            [
                lists(a),
                lists(finished("a")),
                lists(finished("a"), b),
                lists(finished("a")),
            ],
            "",
            "",
        ],
    }

    for (const [name, [steps, outcome, later]] of Object.entries(cases)) {
        const store = createBackgroundTasksStore()
        steps.forEach((happens) => happens(store))
        assert.equal(store.outcome, outcome, name)

        mock.timers.runAll()
        assert.equal(store.outcome, later, `${name}, later`)
    }
})

test("A lost connection clears everything, and the next message counts as the page's first", () => {
    const store = createBackgroundTasksStore()

    lists(task("a"))(store)
    lists(finished("a"))(store)
    assert.notEqual(store.outcome, "")
    store.forget()
    assert.equal(store.outcome, "")

    lists(task("a"))(store)
    store.forget()
    lists(finished("a"))(store)
    assert.equal(store.outcome, "")

    lists(task("a"), scan("NAS"))(store)
    lists(finished("a"), scan("NAS"))(store)
    store.forget()
    assert.equal(store.message, null)
    assert.deepEqual([store.tasks, store.shown], [[], []])

    lists(scan("Archive"), scan("NAS"))(store)
    assert.deepEqual(idsOf(store.shown), ["Archive"])
    lists(scan("Archive", "finished"), scan("NAS", "finished"))(store)
    assert.equal(store.outcome, "Scanned NAS")
})
