import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { announcePolitely } from "../common/snackbar.js"
import { ALL_DONE } from "../stores/background-tasks.js"
import { followFilesState, forgetFilesState } from "./library-files.js"
import { reloadDuplicatesNotice, reloadTriageSummary } from "./triage.js"

const TURN_MS = 4000

const TURN_HOLD_SELECTOR =
    "#backgroundTasksLine:is(:hover, :focus-visible), #backgroundTasksPanel:popover-open"

export function registerBackgroundTaskListeners(app) {
    const onFeed = (type, handler) =>
        document.body.addEventListener(type, (event) => {
            if ("appProgressFeed" in event.target.dataset) {
                handler(event)
            }
        })

    onFeed("htmx:ws:before:message:incoming", ({ detail }) => {
        detail.waitUntil(
            detail.message.json().then(
                (message) => {
                    receive(message)
                    followDuplicateCheck(message.duplicate_check)
                    followFilesState(message.files, app.searchDetailCoordinator)
                },
                () => {
                    detail.cancelled = true
                },
            ),
        )
    })

    onFeed("htmx:ws:after:connection", () => {
        forgetFilesState()
        if (duplicateCheck !== undefined) {
            reloadDuplicateCounts()
        }
        duplicateCheck = undefined
    })

    onFeed("htmx:ws:close", ({ detail }) => {
        // hx-ws itself closes the socket of a hidden tab, and that close (1000)
        // can arrive after the tab is visible again
        if (!document.hidden && detail.code !== 1000) {
            Alpine.store(Const.state.backgroundTasks).forget()
            forgetFilesState()
        }
    })

    let turnTimer
    Alpine.watch(
        () => Alpine.store(Const.state.backgroundTasks).shownId,
        () => {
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

let duplicateCheck

function followDuplicateCheck(latest) {
    if (duplicateCheck !== undefined && latest !== duplicateCheck) {
        reloadDuplicateCounts()
    }
    duplicateCheck = latest
}

function reloadDuplicateCounts() {
    reloadTriageSummary()
    reloadDuplicatesNotice()
}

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
