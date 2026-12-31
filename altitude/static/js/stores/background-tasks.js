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
    finding_near_duplicates: "Finding duplicates in",
}

const UNNAMED = {
    purging: "assets",
    backing_up: "the server",
    finding_faces: "assets",
    finding_near_duplicates: "assets",
}

const CLASS_ICONS = {
    upload: "fa-folder",
    watch_folder: "fa-binoculars",
    external_folder: "fa-eye",
    purge: "fa-fire",
    preview: "fa-image",
    backup: "fa-hdd",
    people: "fa-users",
    near_duplicate: "fa-clone",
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

    let finished = []

    return {
        message: null,

        shownId: null,

        completion: "",

        receive(message) {
            const before = listedIn(this.message)
            const now = listedIn(message)

            const turns = turnsOf(now)
            if (!turns.includes(this.shownId)) {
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

            if (justFinished.length && !this.failed) {
                this.completion = completionOf(finished)
                completionTimer = setTimeout(() => {
                    this.completion = ""
                }, COMPLETION_MS)
            }
            finished = []
        },

        forget() {
            clearTimeout(completionTimer)
            finished = []
            this.message = null
            this.shownId = null
            this.completion = ""
        },

        turn() {
            const listed = listedIn(this.message)
            this.shownId = nextAfter(
                this.shownId,
                idsOf(listed),
                turnsOf(listed),
            )
        },

        get tasks() {
            return listedIn(this.message).filter(
                (task) => task.state !== "finished" || !looksForWork(task),
            )
        },

        get shown() {
            return this.tasks.filter(({ id }) => id === this.shownId)
        },

        get failed() {
            return this.tasks.filter(({ state }) => state === "failed").length
        },

        get outcome() {
            return this.failed && !this.shown.length
                ? this.failedLabel
                : this.completion
        },

        get isIdle() {
            return !this.shown.length && !this.outcome
        },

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

        shareOf(task) {
            if (!hasTotal(task)) {
                return ""
            }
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

function hasTotal({ total }) {
    return total > 0
}

function countOf(task) {
    const done = task.done.toLocaleString()
    if (hasTotal(task)) {
        return `${done} of ${task.total.toLocaleString()}`
    }
    if (task.phase === "backing_up" && task.total === null) {
        return isUnderWay(task) ? "Copying the database" : ""
    }
    return task.phase === "scanning" ? `${done} found` : `${done} processed`
}

function turnsOf(tasks) {
    const running = tasks.filter(({ state }) => state === "running")
    return idsOf(running.length ? running : tasks.filter(isUnderWay))
}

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
