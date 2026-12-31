import { isSameVersion } from "../common/same-version.js"
import { isIdentity, normalize, sameRecipe } from "./recipe.js"

export const SaveStatus = Object.freeze({
    idle: "idle",
    saving: "saving",
    saved: "saved",
    conflict: "conflict",
})

export function createEditSession({
    assetId,
    latest,
    save,
    onLatest = () => {},
    onConflict = () => {},
    onFailure = () => {},
    isRefusal = () => true,
}) {
    let base = latest
    let recipe = normalize(null)
    let past = []
    let future = []
    let status = SaveStatus.idle
    let otherChange = null
    let mayBeSaved = false
    const listeners = new Set()

    function isSaving() {
        return status === SaveStatus.saving
    }

    function isLocked() {
        return isSaving() || otherChange !== null
    }

    function pending() {
        return !isIdentity(recipe)
    }

    function hasUnsaved() {
        return isSaving() || pending()
    }

    function snapshot() {
        return {
            assetId,
            recipe,
            version: base.version,
            heldCount: pending() ? Math.max(1, past.length) : 0,
            status,
            locked: isLocked(),
            otherChange,
            canUndo: !isLocked() && past.length > 0,
            canRedo: !isLocked() && future.length > 0,
        }
    }

    function notify() {
        const shown = snapshot()
        listeners.forEach((listener) => listener(shown))
    }

    function subscribe(listener) {
        listeners.add(listener)
        listener(snapshot())
        return () => listeners.delete(listener)
    }

    function show(edit, onto) {
        onto.push(recipe)
        recipe = edit
        notify()
    }

    function commit(next) {
        const edit = normalize(next)
        if (isLocked() || sameRecipe(edit, recipe)) {
            return false
        }
        status = SaveStatus.idle
        future = []
        show(edit, past)
        return true
    }

    function undo() {
        if (isLocked() || past.length === 0) {
            return false
        }
        show(past.pop(), future)
        return true
    }

    function redo() {
        if (isLocked() || future.length === 0) {
            return false
        }
        show(future.pop(), past)
        return true
    }

    function startFrom(version, statusThere) {
        const report = { mayBeSaved }
        mayBeSaved = mayBeSaved && isSameVersion(version, base)
        base = version
        recipe = normalize(null)
        past = []
        future = []
        status = statusThere
        return report
    }

    function cancel() {
        if (!isLocked()) {
            startFrom(base, SaveStatus.idle)
            notify()
        }
    }

    async function done() {
        if (isLocked() || !pending()) {
            return
        }
        const seen = base
        status = SaveStatus.saving
        notify()

        let answer
        try {
            answer = await save({ seen, recipe })
        } catch (error) {
            mayBeSaved ||= !isRefusal(error)
            if (isSameVersion(base, seen)) {
                status = SaveStatus.idle
                onFailure(error, base)
                notify()
                return
            }
            answer = { latest: base, isConflict: true }
        }

        const next = isSameVersion(base, seen) ? answer.latest : base
        const isNew = !isSameVersion(next, seen)
        const saved = isNew ? SaveStatus.saved : SaveStatus.idle
        const report = startFrom(
            next,
            answer.isConflict ? SaveStatus.conflict : saved,
        )
        if (isNew) {
            onLatest(next)
        }
        if (answer.isConflict) {
            onConflict(base, report)
        }
        notify()
    }

    function lock(change) {
        otherChange = change
        notify()
        return () => {
            otherChange = null
            notify()
        }
    }

    function moveTo(version) {
        if (isSameVersion(version, base)) {
            return
        }
        const isDropping = pending() && !isSaving()
        const kept = isSaving() ? SaveStatus.saving : SaveStatus.idle
        const report = startFrom(
            version,
            isDropping ? SaveStatus.conflict : kept,
        )
        if (isDropping) {
            onConflict(base, report)
        }
        notify()
    }

    return {
        assetId,
        subscribe,
        snapshot,
        commit,
        undo,
        redo,
        done,
        cancel,
        moveTo,
        lock,
        isLocked,
        hasUnsaved,
    }
}
