import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { announcePolitely } from "../common/snackbar.js"
import { ALL_DONE } from "../stores/background-tasks.js"

/**
 * The progress feed (`hx-ws`): each message goes to the `backgroundTasks` store, and nothing is swapped in. "All done" and
 * failures are announced. A finished scan is not, since the work it found is a task of its own.
 */
export function registerBackgroundTaskListeners() {
    const onFeed = (type, handler) =>
        document.body.addEventListener(type, (event) => {
            if ("appProgressFeed" in event.target.dataset) {
                handler(event)
            }
        })

    onFeed("htmx:ws:before:message:incoming", ({ detail }) => {
        // `hx-ws` waits for this, and would swap in non-JSON
        detail.waitUntil(
            detail.message.json().then(receive, () => {
                detail.cancelled = true
            }),
        )
    })

    onFeed("htmx:ws:close", () => {
        // `hx-ws` itself closes the socket of a hidden tab, which needs the last message to tell the outcome on return
        if (!document.hidden) {
            Alpine.store(Const.state.backgroundTasks).forget()
        }
    })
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
