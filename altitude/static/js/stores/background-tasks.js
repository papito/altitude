/**
 * The Background tasks in the footer: the one on the line, the panel's rows, and the outcome once nothing is under way.
 * Each message of the progress feed is its whole state, so the latest replaces the one before. DOM-free, so the tests run
 * it under Node.
 */

const COMPLETION_MS = 5000

export const ALL_DONE = "All done"

const VERBS = {
    scanning: "Scanning",
    checking: "Checking",
    importing: "Importing",
    refreshing: "Refreshing",
    purging: "Purging",
    restoring_previews: "Restoring Previews for",
    backing_up: "Backing up",
    finding_faces: "Finding faces in",
}

// What a task without a label works on, where that is not files
const UNNAMED = {
    purging: "assets",
    backing_up: "the server",
    finding_faces: "assets",
}

const CLASS_ICONS = {
    upload: "fa-folder",
    watch_folder: "fa-binoculars",
    external_folder: "fa-eye",
    purge: "fa-fire",
    preview: "fa-image",
    backup: "fa-hdd",
    people: "fa-users",
}

const END_ICONS = {
    finished: "fa-check-circle",
    failed: "fa-exclamation-circle",
}

const STATE_NOTES = {
    stalled: "No recent updates",
    failed: "Failed",
}

export function createBackgroundTasksStore() {
    let completionTimer = null

    // The tasks that finished since nothing was last under way
    let finished = []

    return {
        // The feed's latest message, or null while nothing is known
        message: null,

        shownId: null,

        // "All done" or "Scanned {name}" while it shows
        completion: "",

        receive(message) {
            const before = listedIn(this.message)
            const now = listedIn(message)

            const turns = turnsOf(now)
            if (!turns.includes(this.shownId)) {
                // The new message may not list the task shown, so the one before gives the order
                this.shownId = nextAfter(this.shownId, idsOf(before), turns)
            }
            this.message = message

            const wereUnderWay = idsOf(before.filter(isUnderWay))
            const justFinished = now.filter(
                ({ id, state }) =>
                    state === "finished" && wereUnderWay.includes(id),
            )
            finished.push(...justFinished)

            if (now.some(isUnderWay)) {
                clearTimeout(completionTimer)
                this.completion = ""
                return
            }

            // Beside a failure nothing is "All done", even once the failure leaves the list
            if (justFinished.length && !this.failed) {
                this.completion = completionOf(finished)
                completionTimer = setTimeout(() => {
                    this.completion = ""
                }, COMPLETION_MS)
            }
            finished = []
        },

        /** For a lost connection, as what is known may be out of date */
        forget() {
            clearTimeout(completionTimer)
            finished = []
            this.message = null
            this.shownId = null
            this.completion = ""
        },

        /** Puts the next task on the line */
        turn() {
            const listed = listedIn(this.message)
            this.shownId = nextAfter(
                this.shownId,
                idsOf(listed),
                turnsOf(listed),
            )
        },

        /** The panel's rows. The work that a finished scan or check found is a task of its own */
        get tasks() {
            return listedIn(this.message).filter(
                (task) => task.state !== "finished" || !looksForWork(task),
            )
        },

        /** The task on the line, as a list of one or none for `x-for` */
        get shown() {
            return this.tasks.filter(({ id }) => id === this.shownId)
        },

        get failed() {
            return this.tasks.filter(({ state }) => state === "failed").length
        },

        /** How the work ended, or "" while a task is under way or there is nothing to say */
        get outcome() {
            return this.failed && !this.shown.length
                ? this.failedLabel
                : this.completion
        },

        /** Whether the line has no task and no outcome to show */
        get isIdle() {
            return !this.shown.length && !this.outcome
        },

        // Template bindings, so its expressions stay single calls
        get outcomeIcon() {
            return this.failed ? END_ICONS.failed : END_ICONS.finished
        },

        get failedLabel() {
            return this.failed === 1
                ? "1 task failed"
                : `${this.failed.toLocaleString()} tasks failed`
        },

        get othersLabel() {
            const others =
                this.tasks.filter(isUnderWay).length - this.shown.length
            return others ? `+${others.toLocaleString()} more` : ""
        },

        nameOf({ phase, label }) {
            return `${VERBS[phase]} ${label ?? UNNAMED[phase] ?? "files"}`
        },

        iconOf(task) {
            const isLooseFiles = task.class === "upload" && task.label === null
            return (
                END_ICONS[task.state] ??
                (isLooseFiles ? "fa-file" : CLASS_ICONS[task.class])
            )
        },

        /** The percentage done, for the text and the bar's width, or "" without a total */
        shareOf(task) {
            if (!hasTotal(task)) {
                return ""
            }
            // `done` can equal `total` before the task ends
            const percent = Math.floor((100 * task.done) / task.total)
            return `${Math.min(99, percent)}%`
        },

        lineProgressOf(task) {
            return task.state === "stalled"
                ? STATE_NOTES.stalled
                : this.shareOf(task) || countOf(task)
        },

        rowProgressOf(task) {
            return [STATE_NOTES[task.state], countOf(task)]
                .filter(Boolean)
                .join(" · ")
        },
    }
}

/** Every task that a message lists, each with its class */
function listedIn(message) {
    return (message?.classes ?? []).flatMap((group) =>
        group.tasks.map((task) => ({ ...task, class: group.class })),
    )
}

function idsOf(tasks) {
    return tasks.map(({ id }) => id)
}

function isUnderWay({ state }) {
    return state === "running" || state === "stalled"
}

function looksForWork({ phase }) {
    return phase === "scanning" || phase === "checking"
}

// A total can be 0 while the task runs
function hasTotal({ total }) {
    return total > 0
}

function countOf(task) {
    const done = task.done.toLocaleString()
    if (hasTotal(task)) {
        return `${done} of ${task.total.toLocaleString()}`
    }
    // A backup knows its total once it has copied the database
    if (task.phase === "backing_up" && task.total === null) {
        return isUnderWay(task) ? "Copying the database" : ""
    }
    return task.phase === "scanning" ? `${done} found` : `${done} processed`
}

/** The IDs of the tasks that take turns on the line: stalled ones only if nothing else is under way */
function turnsOf(tasks) {
    const running = tasks.filter(({ state }) => state === "running")
    return idsOf(running.length ? running : tasks.filter(isUnderWay))
}

/** The ID in `turns` that follows `id` in `order`, which wraps around, or else the first of `turns` */
function nextAfter(id, order, turns) {
    const next = order.indexOf(id) + 1
    const inTurn = [...order.slice(next), ...order.slice(0, next)]
    return inTurn.find((other) => turns.includes(other)) ?? turns[0]
}

function completionOf(finished) {
    return finished.every(looksForWork)
        ? `Scanned ${finished.at(-1).label}`
        : ALL_DONE
}
