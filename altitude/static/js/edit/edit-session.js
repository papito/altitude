import { normalize, sameRecipe } from "./recipe.js"

export function isNewerEditState(a, b) {
    const version = b?.editVersion ?? 0
    return (
        a.editVersion > version ||
        (a.editVersion === version &&
            a.renderedVersion === a.editVersion &&
            b?.renderedVersion !== version)
    )
}

export const SaveStatus = Object.freeze({
    idle: "idle",
    saving: "saving",
    saved: "saved",
    failed: "failed",
    conflict: "conflict",
})

export function createEditSession({
    assetId,
    initial = null,
    api,
    onConflict = () => {},
    onFailure = () => {},
    onAdopted = () => {},
}) {
    let server = {
        editVersion: initial?.editVersion ?? 0,
        ...(initial ?? {}),
        recipe: normalize(initial?.recipe ?? null),
    }
    let recipe = server.recipe
    let saved = server.recipe
    let past = []
    let future = []
    let savedPast = []
    let status = SaveStatus.idle
    const queue = []
    let running = false
    let current = null
    let loaded = false
    let idleWaiters = []
    const listeners = new Set()

    function busy() {
        return running || queue.length > 0
    }

    function hasUnsaved() {
        return (
            current?.kind === "save" || queue.some((op) => op.kind === "save")
        )
    }

    function pending() {
        return !sameRecipe(recipe, saved)
    }

    function heldCount() {
        return pending()
            ? Math.max(1, Math.abs(past.length - savedPast.length))
            : 0
    }

    function snapshot() {
        return {
            assetId,
            recipe,
            saved,
            pending: pending(),
            heldCount: heldCount(),
            editVersion: server.editVersion,
            state: server,
            status,
            loaded,
            busy: busy(),
            unsaved: hasUnsaved(),
            canUndo: past.length > 0,
            canRedo: future.length > 0,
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

    function enqueueSave(edit) {
        const waiting = queue.find((op) => op.kind === "save")
        if (waiting) {
            waiting.recipe = edit
        } else {
            queue.push({ kind: "save", recipe: edit })
        }
        status = SaveStatus.saving
        notify()
        drain()
    }

    async function drain() {
        if (running) {
            return
        }
        running = true
        while (queue.length > 0) {
            const op = queue.shift()
            current = op
            try {
                const answered = await run(op)
                current = null
                adopt(answered, { whole: !hasUnsaved() })
            } catch (error) {
                current = null
                await recover(error, op.kind)
                running = false
                if (queue.length > 0) {
                    drain()
                } else {
                    becameIdle()
                }
                return
            }
        }
        running = false
        if (status === SaveStatus.saving) {
            status = SaveStatus.saved
        }
        becameIdle()
    }

    function becameIdle() {
        notify()
        const waiters = idleWaiters
        idleWaiters = []
        waiters.forEach((resolve) => resolve())
    }

    function run(op) {
        return op.kind === "load"
            ? api.load()
            : api.save({ base: server.editVersion, recipe: op.recipe })
    }

    function adopt(state, { whole, drop = false }) {
        server = { ...state, recipe: normalize(state.recipe) }
        loaded = true
        if (whole) {
            if (drop || !pending()) {
                recipe = server.recipe
            }
            saved = server.recipe
        }
        notify()
        onAdopted(server)
    }

    async function recover(error, kind) {
        queue.length = 0
        clearUndo()
        if (error?.conflictState) {
            status = SaveStatus.conflict
            adopt(error.conflictState, { whole: true, drop: true })
            onConflict()
            return
        }

        if (kind !== "load") {
            status = SaveStatus.failed
        } else if (status === SaveStatus.saving) {
            status = SaveStatus.idle
        }
        onFailure(error, kind)
        if (kind === "load") {
            notify()
            return
        }
        try {
            adopt(await api.load(), { whole: !hasUnsaved(), drop: true })
        } catch {
            recipe = server.recipe
            saved = server.recipe
            notify()
        }
    }

    function load() {
        queue.push({ kind: "load" })
        drain()
    }

    function show(edit, onto) {
        onto.push(recipe)
        recipe = edit
        notify()
    }

    function commit(next) {
        const edit = normalize(next)
        if (sameRecipe(edit, recipe)) {
            return false
        }
        future = []
        show(edit, past)
        return true
    }

    function undo() {
        if (past.length === 0) {
            return false
        }
        show(past.pop(), future)
        return true
    }

    function redo() {
        if (future.length === 0) {
            return false
        }
        show(future.pop(), past)
        return true
    }

    function done() {
        if (!pending()) {
            return false
        }
        past = [...savedPast, saved]
        future = []
        savedPast = [...past]
        saved = recipe
        enqueueSave(recipe)
        return true
    }

    function cancel() {
        if (!pending()) {
            return false
        }
        recipe = saved
        past = [...savedPast]
        future = []
        notify()
        return true
    }

    function clearUndo() {
        if (past.length > 0 || future.length > 0 || savedPast.length > 0) {
            past = []
            future = []
            savedPast = []
            notify()
        }
    }

    function discard() {
        const confirmed = server.recipe
        const waiting = queue.findIndex((op) => op.kind === "save")
        if (waiting >= 0) {
            queue.splice(waiting, 1)
        }
        if (current?.kind === "save") {
            queue.push({ kind: "save", recipe: confirmed })
        }
        recipe = confirmed
        saved = confirmed
        clearUndo()
        if (!busy() && status === SaveStatus.saving) {
            status = SaveStatus.idle
        }
        notify()
    }

    function settled() {
        return busy()
            ? new Promise((resolve) => idleWaiters.push(resolve))
            : Promise.resolve()
    }

    return {
        assetId,
        subscribe,
        snapshot,
        load,
        commit,
        undo,
        redo,
        done,
        cancel,
        pending,
        clearUndo,
        discard,
        settled,
        isBusy: busy,
        hasUnsaved,
    }
}
