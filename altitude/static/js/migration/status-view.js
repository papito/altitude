/**
 * What the migration page shows of a status, the message of the migration feed. Its times are the server's, so they are
 * compared with its own `now` and never with the browser's clock. DOM-free, so the tests run it under Node.
 */

// Before this the speed of a step says little
const MEASURED_AFTER_MS = 10_000

const TAB_TITLES = {
    waiting: "Upgrade needed",
    failed: "Upgrade stopped",
    starting: "Starting",
}

const MARKS = {
    finished: { icon: "fa-check", iconLabel: "Finished" },
    running: { icon: "fa-circle-notch", iconLabel: "In progress" },
    lost: { icon: "fa-plug", iconLabel: "Connection lost" },
    failed: { icon: "fa-exclamation-circle", iconLabel: "Failed" },
}

/** `waited` is how long ago the status came, in ms */
export function viewOf(status, { isLost = false, waited = 0 } = {}) {
    const { state, now, steps } = status
    // The steps run in order. None is left once the app starts, though the last message may have been missed
    const next =
        state === "starting"
            ? -1
            : steps.findIndex((step) => step.state !== "finished")
    const rows = steps.map((step, i) =>
        rowOf(step, i, markOf(step, i, next, state, isLost), now, waited),
    )
    const position = positionOf(state, next, steps.length)
    const failure = failureOf(rows, steps)

    return {
        state,
        groups: groupsOf(rows),
        position,
        times: timesOf(status),
        failure,
        snapshot: status.snapshot,
        // Nothing of the database is changed before it is copied
        isUntouched: rows.some(
            ({ version, mark }) => version === null && mark !== "finished",
        ),
        tabTitle: `${isLost ? "Reconnecting" : tabTitleOf(state, rows[next], position)} · Altitude`,
        // Changes with a step or a state, never with a count
        announcement: isLost
            ? "Connection lost. Reconnecting…"
            : announcementOf(state, rows[next], position, failure),
    }
}

/** "41 s", "1 min 20 s", "12 min" or "1 h 5 min" */
function durationText(ms) {
    const seconds = Math.max(1, Math.round(ms / 1000))
    const minutes = Math.floor(seconds / 60)
    const hours = Math.floor(minutes / 60)
    return [
        [hours, "h"],
        [minutes % 60, "min"],
        [minutes < 10 ? seconds % 60 : 0, "s"],
    ]
        .filter(([count]) => count)
        .map(([count, unit]) => `${count} ${unit}`)
        .join(" ")
}

/** The next step is the current one whatever its own state: it can be about to begin, or to go on after a failure */
function markOf(step, i, next, state, isLost) {
    if (next === -1 || i < next) {
        return "finished"
    }
    if (i > next) {
        return "waiting"
    }
    if (state === "running") {
        return isLost ? "lost" : "running"
    }
    return step.state === "failed" ? "failed" : "waiting"
}

function rowOf(step, i, mark, now, waited) {
    // A step can find more items than it had counted
    const total = Math.max(step.total, step.done)
    const isCurrent = ["running", "lost", "failed"].includes(mark)
    const isCounted = isCurrent && total > 0
    // False while a failed step is about to go on
    const isUnderWay = isCurrent && step.state === "running"

    return {
        key: step.key,
        number: i + 1,
        version: step.version,
        title: step.message.title,
        detail: mark === "finished" ? null : step.message.detail,
        mark,
        isCurrent,
        ...MARKS[mark],
        time: timeOf(step, mark, isUnderWay && !isCounted, now + waited),
        count: isCounted
            ? `${step.done.toLocaleString()} of ${total.toLocaleString()}`
            : "",
        percent: isCounted ? `${Math.floor((100 * step.done) / total)}%` : "",
        timeLeft:
            isUnderWay && isCounted && mark === "running"
                ? timeLeftOf(step, total, now)
                : "",
    }
}

/** How long the step took or, if it has no count to show, has taken so far */
function timeOf({ started_at, ended_at }, mark, isTicking, now) {
    if (mark === "failed") {
        return "Failed"
    }
    const until = isTicking ? now : ended_at
    return started_at && until ? durationText(until - started_at) : ""
}

/** By the step's average speed since it began or last resumed */
function timeLeftOf(step, total, now) {
    const elapsed = now - (step.resumed_at ?? step.started_at)
    const saved = step.done - (step.resumed_from ?? 0)
    if (elapsed < MEASURED_AFTER_MS || saved <= 0) {
        return ""
    }

    const minutes = ((total - step.done) * elapsed) / saved / 60_000
    if (minutes < 1) {
        return "Less than a minute left in this step"
    }
    if (Math.round(minutes) < 60) {
        return `About ${counted(Math.round(minutes), "minute")} left in this step`
    }
    const tens = Math.round(minutes / 10) * 10
    const rest = tens % 60 ? ` ${tens % 60} minutes` : ""
    return `About ${counted(Math.floor(tens / 60), "hour")}${rest} left in this step`
}

function groupsOf(rows) {
    return [...Map.groupBy(rows, ({ version }) => version)].map(
        ([version, steps]) => ({
            title:
                version === null
                    ? "Preparation"
                    : `Database version ${version}`,
            steps,
        }),
    )
}

function positionOf(state, next, count) {
    if (!count) {
        return ""
    }
    if (state === "waiting") {
        return `· ${counted(count, "step")}`
    }
    return next === -1
        ? `${counted(count, "step")} finished`
        : `Step ${next + 1} of ${count}`
}

function timesOf({ state, steps, now }) {
    const startedAt = steps.find((step) => step.started_at)?.started_at
    if (!startedAt) {
        return ""
    }
    const isToday =
        new Date(startedAt).toDateString() === new Date(now).toDateString()
    const time = new Intl.DateTimeFormat(undefined, {
        dateStyle: isToday ? undefined : "medium",
        timeStyle: "short",
    }).format(startedAt)
    const started = `Started ${isToday ? "at" : "on"} ${time}`

    if (
        state !== "starting" ||
        steps.some((step) => step.state !== "finished")
    ) {
        return started
    }
    const took = steps.reduce(
        (sum, step) => sum + (step.ended_at - step.started_at),
        0,
    )
    return `${started} · Took ${durationText(took)}`
}

function failureOf(rows, steps) {
    // There is none if the upgrade stopped between two steps
    const failed = rows.find(({ mark }) => mark === "failed")
    return [
        failed && `Step ${failed.number}, “${failed.title}”, failed.`,
        steps.some(({ state, done }) => state === "finished" || done) &&
            "Finished work is saved.",
        "See the server log for the reason.",
    ]
        .filter(Boolean)
        .join(" ")
}

function tabTitleOf(state, step, position) {
    if (state !== "running") {
        return TAB_TITLES[state]
    }
    return [step?.percent, position || "Database upgrade"]
        .filter(Boolean)
        .join(" · ")
}

function announcementOf(state, step, position, failure) {
    return {
        waiting: "",
        running: step ? `${position}: ${step.title}` : "",
        failed: `The upgrade stopped. ${failure}`,
        starting: "The upgrade is done. Altitude is starting.",
    }[state]
}

function counted(count, one) {
    return `${count.toLocaleString()} ${count === 1 ? one : `${one}s`}`
}
