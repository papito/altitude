import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { announcePolitely } from "../common/snackbar.js"
import { ALL_DONE } from "../stores/background-tasks.js"
import { followFilesState, forgetFilesState } from "./library-files.js"

const TURN_MS = 4000

// Not `:focus`, which would hold the turns after a mouse click
const TURN_HOLD_SELECTOR =
    "#backgroundTasksLine:is(:hover, :focus-visible), #backgroundTasksPanel:popover-open"

/**
 * The progress feed (`hx-ws`): each message goes to the `backgroundTasks` store, its state of the Library's files to
 * `library-files.js`, and nothing is swapped in. "All done" and failures are announced. A finished scan is not, since the
 * work it found is a task of its own. The tasks take turns on the footer's line.
 */
export function registerBackgroundTaskListeners(app) {
    const onFeed = (type, handler) =>
        document.body.addEventListener(type, (event) => {
            if ("appProgressFeed" in event.target.dataset) {
                handler(event)
            }
        })

    onFeed("htmx:ws:before:message:incoming", ({ detail }) => {
        // `hx-ws` waits for this, and would swap in non-JSON
        detail.waitUntil(
            detail.message.json().then(
                (message) => {
                    receive(message)
                    followFilesState(message.files, app.searchDetailCoordinator)
                },
                () => {
                    detail.cancelled = true
                },
            ),
        )
    })

    onFeed("htmx:ws:after:connection", forgetFilesState)

    onFeed("htmx:ws:close", ({ detail }) => {
        // `hx-ws` itself closes the socket of a hidden tab, which needs the last message to tell the outcome on return.
        // That close (1000) can arrive after the return
        if (!document.hidden && detail.code !== 1000) {
            Alpine.store(Const.state.backgroundTasks).forget()
            forgetFilesState()
        }
    })

    let turnTimer
    Alpine.watch(
        () => Alpine.store(Const.state.backgroundTasks).shownId,
        () => {
            // A task that a message puts on the line gets its full time too
            clearInterval(turnTimer)
            turnTimer = setInterval(takeTurn, TURN_MS)
        },
    )
}

function takeTurn() {
    const isHeld =
        matchMedia("(prefers-reduced-motion: reduce)").matches ||
        document.querySelector(TURN_HOLD_SELECTOR)
    if (!isHeld) {
        Alpine.store(Const.state.backgroundTasks).turn()
    }
}

function receive(message) {
    const store = Alpine.store(Const.state.backgroundTasks)
    const outcomeBefore = store.outcome
    store.receive(message)
    announceOutcome(store, outcomeBefore)
}

// Failed tasks stay listed for a while, so their outcome returns after other work
const announcedFailures = new Set()

function announceOutcome({ outcome, tasks }, outcomeBefore) {
    const newFailures = tasks.filter(
        ({ id, state }) => state === "failed" && !announcedFailures.has(id),
    )
    const isNews =
        newFailures.length > 0 ||
        (outcome === ALL_DONE && outcome !== outcomeBefore)

    if (outcome && isNews) {
        newFailures.forEach(({ id }) => announcedFailures.add(id))
        announcePolitely(outcome)
    }
}
