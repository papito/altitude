import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { clippingMask, readClipping } from "../common/clipping.js"
import { createDock } from "../common/dock.js"
import { getActiveModalHost, ModalHost } from "../common/modal.js"
import { showErrorSnackBar, showWarningSnackBar } from "../common/snackbar.js"
import { readStoredObject, writeStoredFields } from "../common/stored-state.js"
import { http } from "../http/client.js"
import {
    flipped,
    resetAll,
    resetSection,
    rotated,
    sliderDrag,
    swappedOrientation,
    withAspect,
    withKeepInside,
    withSlider,
} from "./adjust.js"
import { registerEditKeys } from "../common/edit-keys.js"
import { Shortcut, shortcutText } from "../common/shortcuts.js"
import { createCropTool, isCropToolOpen } from "./crop-tool.js"
import { createEditSession, isNewerEditState } from "./edit-session.js"
import {
    askToLeave,
    closeLeaveDialog,
    isLeaveDialogOpen,
    LeaveChoice,
} from "../search-results/leave-dialog.js"
import { isIdentity, normalize, sameRecipe } from "./recipe.js"
import { refreshAfterRender, swapGridPreviews } from "./render-status.js"
import { isRendererSupported } from "./renderer.js"

export const DEFAULT_WIDTH_SHARE = 28
export const DEFAULT_HEIGHT_SHARE = 42

const VIEW_ID = "imageDetailView"
const PANEL_ID = "editPanel"
const DIVIDER_ID = "editPanelDivider"
const CANVAS_ID = "editCanvas"
const CLIPPING_ID = "editClipping"
const SPLIT_ID = "editSplit"
const SPLIT_HANDLE_ID = "editSplitHandle"

const OPPOSITE = Object.freeze({
    left: "right",
    right: "left",
    top: "bottom",
    bottom: "top",
})

const CLIPPING_READ_DELAY_MS = 150
const SPLIT_START = 0.5
const SPLIT_MARGIN = 0.02
const SPLIT_KEY_STEP = 0.05

const CONFLICT_MESSAGE =
    "This photo was changed elsewhere; showing its latest Edit"
const SAVE_FAILED_MESSAGE = "Could not save the Edit"
const LOAD_FAILED_MESSAGE = "Could not read the Edit"
const UNRENDERABLE_MESSAGE =
    "Could not render the Edit of this photo, so it shows its original"
const HELD_MESSAGE = "Save your changes to this photo?"
const SAVE_PENDING_MESSAGE = "Save the last change to this photo?"
const BAR_ID = "editBar"
const SAVE_SETTLE_MS = 1000
const NOTHING_TO_LEVEL_MESSAGE = "Auto-straighten found no usable lines."
const AUTO_FAILED_MESSAGE = "Could not level the image"

const KEY_COMMIT_DELAY_MS = 400
const CLICK_COMMIT_DELAY_MS = 300
const NO_WEBGL_REFUSAL = "Editing requires WebGL2."
const UNDECODABLE_REFUSAL = "The browser could not decode this image"

let controller = null

export function connectEditPanelView(view) {
    return controller?.connect(view) ?? null
}

function uprightOf(state) {
    return state?.uprightWidth > 0 && state?.uprightHeight > 0
        ? { width: state.uprightWidth, height: state.uprightHeight }
        : null
}

function nextFrame(fn) {
    // A hidden tab runs no animation frames.
    if (document.visibilityState === "visible") {
        requestAnimationFrame(fn)
    } else {
        setTimeout(fn, 0)
    }
}

export function createEditPanel({ context, editStage, detailPanel }) {
    let open =
        readStoredObject(Const.localStore.assetDetailView).editOpen === true
    let subject = null
    let session = null
    let unsubscribe = null
    const sessions = new Map()
    let working = null
    let sessionRecipe = null
    let sessionSnapshot = null
    let upright = null
    let commitTimer = 0
    let commitWaiting = false
    let previewing = false
    let splitOn = false
    let splitAt = SPLIT_START
    let clippingBlink = false
    let histogram = null
    let fractions = null
    let clippingTimer = 0
    let clippingToken = 0
    let drawScheduled = false
    let autoBusy = false
    const latestEdit = new Map()
    const renderTokens = new Map()
    let renderFollows = 0
    let view = null
    let leaving = null

    const cropTool = createCropTool({
        recipe: () => working,
        upright: () => upright,
        preview,
        commit,
        commitSoon: (recipe) => commitSoon(recipe, "key"),
        changed: push,
    })

    const dock = createDock({
        storage: { key: Const.localStore.assetDetailView, field: "editDock" },
        followSide: () => OPPOSITE[detailPanel.dockSide()],
        layout: {
            sideAttribute: "data-edit-dock-side",
            shareProperty: "--edit-panel-share",
        },
        container: viewEl,
        sizeEl: viewEl,
        divider: () => document.getElementById(DIVIDER_ID),
        defaults: {
            side: () => OPPOSITE[detailPanel.dockSide()],
            widthShare: DEFAULT_WIDTH_SHARE,
            heightShare: DEFAULT_HEIGHT_SHARE,
        },
        minimums: panelMinimums,
        orientsDivider: true,
    })

    function viewEl() {
        return document.getElementById(VIEW_ID)
    }

    function panelEl() {
        return document.getElementById(PANEL_ID)
    }

    function canvasEl() {
        return document.getElementById(CANVAS_ID)
    }

    function start() {
        controller = { connect }
        registerEditKeys({
            isLeaveDialogOpen,
            closeLeaveDialog,
            isCropToolOpen,
            hasHeldEdit: () => drawsAsset(subject?.assetId) && held(),
            escapeEdit,
        })
        dock.start()
        cropTool.start()
        detailPanel.onLayoutChange(() => {
            if (panelEl()) {
                dock.layOut()
            }
        })

        document.addEventListener("click", (event) => {
            if (!(event.target instanceof Element)) {
                return
            }
            if (event.target.closest(`[${Const.attributes.editPanelToggle}]`)) {
                toggle()
            } else if (event.target.closest(`[${Const.attributes.editDone}]`)) {
                done()
            } else if (
                event.target.closest(`[${Const.attributes.editCancel}]`)
            ) {
                cancel()
            }
        })

        window.addEventListener("beforeunload", (event) => {
            if (
                hasPending() ||
                [...sessions.values()].some((kept) => kept.hasUnsaved())
            ) {
                event.preventDefault()
                event.returnValue = ""
            }
        })
        window.addEventListener("pageshow", reloadSessionsOnShow)
        let wasActive = false
        Alpine.effect(() => {
            const active = getActiveModalHost() === ModalHost.assetDetail
            if (wasActive && !active) {
                queueMicrotask(leaveAsset)
            }
            wasActive = active
        })
        syncToggle()
    }

    function attach(fragmentEl) {
        cropTool.attach(fragmentEl)
        splitOn = false
        clippingBlink = false
        if (!panelEl()) {
            return
        }
        applyOpenState()
        dock.layOut()
        dock.bindDivider(fragmentEl.querySelector(`#${DIVIDER_ID}`))
        bindSplit(fragmentEl)
    }

    function showAsset({ assetId, mediaType, edit, editable, refusal }) {
        if (subject && subject.assetId !== assetId) {
            leaveAsset()
        }
        const known = latestEdit.get(assetId)
        if (known && edit && !isNewerEditState(known, edit)) {
            latestEdit.delete(assetId)
        }
        const undrawable =
            subject?.assetId === assetId ? subject.undrawable : null
        subject = { assetId, mediaType, edit, editable, refusal, undrawable }
        upright = uprightOf(edit)
        syncToggle()
        if (!panelEl()) {
            return
        }
        const edits = open && canEdit()
        editStage.setEditing(edits, { present: false })
        if (edits) {
            startSession()
        } else {
            stopSession()
        }
        push()
    }

    function afterShown(assetId) {
        if (subject?.assetId !== assetId) {
            return
        }
        const known = latestEdit.get(assetId)
        if (known && isNewerEditState(known, editStage.current()?.edit)) {
            subject.edit = known
            editStage.adoptEdit(assetId, known, {
                present: !drawsAsset(assetId),
            })
        }
        if (!open || !canEdit()) {
            return
        }
        const shown = editStage.current()
        if (refuseIfUndrawable(assetId)) {
            return
        }
        if (shown?.source === "canvas" && shown.upright) {
            upright = shown.upright
        } else if (!upright && shown?.upright && !shown.showsOriginal) {
            upright = shown.upright
        }
        if (working && shown?.recipe && !sameRecipe(working, shown.recipe)) {
            present()
        } else {
            afterDraw()
        }
        cropTool.sync()
        push()
    }

    function refuseIfUndrawable(assetId) {
        const shown = editStage.current()
        if (subject?.assetId !== assetId || !shown?.drawFailed) {
            return false
        }
        subject.undrawable =
            shown.drawRefusal ??
            (isRendererSupported() ? UNDECODABLE_REFUSAL : NO_WEBGL_REFUSAL)
        editStage.setEditing(false)
        stopSession()
        syncToggle()
        push()
        return true
    }

    function leaveAsset() {
        done()
        cropTool.close()
        session?.clearUndo()
        splitOn = false
        syncSplit()
        clippingBlink = false
        hideClipping()
        histogram = null
        fractions = null
        upright = null
        if (getActiveModalHost() !== ModalHost.assetDetail) {
            subject = null
            stopSession()
            syncToggle()
        }
        push()
    }

    function canEdit() {
        return Boolean(
            subject?.editable && !subject.undrawable && isRendererSupported(),
        )
    }

    function refusalOf() {
        if (!subject || canEdit()) {
            return ""
        }
        if (!isRendererSupported()) {
            return NO_WEBGL_REFUSAL
        }
        return subject.undrawable ?? subject.refusal ?? ""
    }

    function syncToggle() {
        const refusal = refusalOf()
        document
            .querySelectorAll(`[${Const.attributes.editPanelToggle}]`)
            .forEach((buttonEl) => {
                buttonEl.setAttribute("aria-pressed", String(open))
                // `disabled` would keep keyboard and screen reader users from
                // reaching the title, which gives the reason.
                buttonEl.setAttribute(
                    "aria-disabled",
                    String(Boolean(refusal) && !open),
                )
                buttonEl.title =
                    refusal || `Edit (${shortcutText(Shortcut.editPanel)})`
            })
    }

    function applyOpenState() {
        viewEl()?.toggleAttribute(Const.attributes.editPanelOpen, open)
        syncToggle()
    }

    function toggle({ fromKey = false } = {}) {
        if (
            !panelEl() ||
            getActiveModalHost() !== ModalHost.assetDetail ||
            !subject
        ) {
            return
        }
        if (!open && !canEdit()) {
            if (fromKey && refusalOf()) {
                showWarningSnackBar(refusalOf())
            }
            return
        }
        if (open) {
            beforeLeave().then((ok) => ok && open && setOpen(false))
        } else {
            setOpen(true)
        }
    }

    function setOpen(value) {
        if (!value) {
            leaveAsset()
            if (panelEl()?.contains(document.activeElement)) {
                document
                    .querySelector(`[${Const.attributes.editPanelToggle}]`)
                    ?.focus({ preventScroll: true })
            }
        }
        open = value
        writeStoredFields(Const.localStore.assetDetailView, { editOpen: open })
        applyOpenState()
        dock.layOut()
        detailPanel.layOut()
        if (open && canEdit()) {
            editStage.releaseShowOriginal()
            startSession()
            const { assetId } = subject
            editStage
                .setEditing(true)
                .then((shown) => shown && afterShown(assetId))
        } else {
            const latest = subject && latestEdit.get(subject.assetId)
            if (latest && isNewerEditState(latest, editStage.current()?.edit)) {
                editStage.adoptEdit(subject.assetId, latest, { present: false })
            }
            editStage.setEditing(false)
            stopSession()
        }
        push()
    }

    function startSession() {
        const { assetId, edit } = subject
        if (session?.assetId === assetId) {
            return
        }
        stopSession()
        session = sessions.get(assetId) ?? createSession(assetId, edit)
        sessions.set(assetId, session)
        const snapshot = session.snapshot()
        previewing = false
        working = snapshot.recipe
        sessionRecipe = snapshot.recipe
        upright = upright ?? uprightOf(snapshot.state)
        unsubscribe = session.subscribe(onSessionChange)
        if (!snapshot.busy) {
            session.load()
        }
    }

    function stopSession() {
        unsubscribe?.()
        unsubscribe = null
        const left = session
        session = null
        sessionSnapshot = null
        working = null
        sessionRecipe = null
        if (left) {
            forgetWhenIdle(left.assetId)
        }
    }

    function forgetWhenIdle(assetId) {
        const kept = sessions.get(assetId)
        if (
            kept &&
            kept !== session &&
            !kept.isBusy() &&
            !renderTokens.has(assetId)
        ) {
            sessions.delete(assetId)
        }
    }

    function createSession(assetId, edit) {
        const created = createEditSession({
            assetId,
            initial: edit,
            api: apiFor(assetId),
            onConflict: () => showWarningSnackBar(CONFLICT_MESSAGE),
            onFailure: (error, kind) => {
                const reading = kind === "load"
                console.error(
                    `Could not ${reading ? "read" : "save"} the Edit of ${assetId}`,
                    error,
                )
                showErrorSnackBar(
                    reading ? LOAD_FAILED_MESSAGE : SAVE_FAILED_MESSAGE,
                )
            },
            onAdopted: (state) => adopted(assetId, state),
        })
        created.subscribe((snapshot) => {
            if (!snapshot.busy) {
                forgetWhenIdle(assetId)
            }
        })
        return created
    }

    function apiFor(assetId) {
        const url = `/api/edit/r/${context.getRepoId()}/asset/${assetId}`
        const answer = (request) =>
            request
                .then((response) => response.data)
                .catch((error) => {
                    const state = error.response?.data?.state
                    if (error.response?.status === 409 && state) {
                        const conflict = new Error(
                            error.response.data.error ?? "Conflict",
                        )
                        conflict.conflictState = state
                        throw conflict
                    }
                    throw error
                })
        return {
            load: () => answer(http.get(url)),
            save: ({ base, recipe }) => answer(http.put(url, { base, recipe })),
        }
    }

    function adopted(assetId, state) {
        if (isNewerEditState(latestEdit.get(assetId) ?? state, state)) {
            return
        }
        latestEdit.set(assetId, state)
        if (subject?.assetId === assetId) {
            subject.edit = state
        }
        editStage
            .adoptEdit(assetId, state, { present: !drawsAsset(assetId) })
            .then(() => drawsAsset(assetId) && refuseIfUndrawable(assetId))
        followRender(assetId, state)
    }

    function followRender(assetId, state) {
        const followed = renderTokens.get(assetId)
        if (state.renderedVersion === state.editVersion) {
            if (followed) {
                renderTokens.delete(assetId)
                forgetWhenIdle(assetId)
            }
            swapGridPreviews({
                repoId: context.getRepoId(),
                assetId,
                rev: state.rev,
            })
            return
        }
        if (
            state.editVersion === 0 ||
            followed?.editVersion === state.editVersion
        ) {
            return
        }
        const token = ++renderFollows
        renderTokens.set(assetId, { token, editVersion: state.editVersion })
        refreshAfterRender({
            repoId: context.getRepoId(),
            assetId,
            editVersion: state.editVersion,
            isCancelled: () => renderTokens.get(assetId)?.token !== token,
        })
            .then((status) => {
                if (!status || renderTokens.get(assetId)?.token !== token) {
                    return
                }
                const rendered = {
                    ...latestEdit.get(assetId),
                    renderedVersion: status.renderedVersion,
                    rev: status.rev,
                }
                latestEdit.set(assetId, rendered)
                if (subject?.assetId === assetId) {
                    subject.edit = rendered
                    if (rendered.edited && rendered.rev === 0) {
                        showErrorSnackBar(UNRENDERABLE_MESSAGE)
                    }
                }
                editStage.adoptEdit(assetId, rendered, {
                    present: !drawsAsset(assetId),
                })
            })
            .finally(() => {
                if (renderTokens.get(assetId)?.token === token) {
                    renderTokens.delete(assetId)
                    forgetWhenIdle(assetId)
                }
            })
    }

    function drawsAsset(assetId) {
        return open && subject?.assetId === assetId && canEdit()
    }

    function onSessionChange(snapshot) {
        sessionSnapshot = snapshot
        if (snapshot.assetId !== subject?.assetId) {
            return
        }
        if (!upright) {
            upright = uprightOf(snapshot.state)
        }
        if (!sameRecipe(snapshot.recipe, sessionRecipe)) {
            sessionRecipe = snapshot.recipe
            if (!sameRecipe(snapshot.recipe, working)) {
                cancelWaitingCommit()
                working = snapshot.recipe
                previewing = false
                cropTool.sync()
                present()
            }
        }
        push()
    }

    function liveOptions() {
        return {
            wholeFrame: cropTool.isOpen(),
            split: splitOn && !toolOpen() ? splitAt : null,
            changing: previewing,
        }
    }

    function toolOpen() {
        return cropTool.isOpen() || cropTool.levelOn()
    }

    function held() {
        return Boolean(
            session &&
            working &&
            sessionSnapshot &&
            (commitWaiting || !sameRecipe(working, sessionSnapshot.saved)),
        )
    }

    function present() {
        if (!working || !drawsAsset(subject?.assetId)) {
            return
        }
        const { assetId } = subject
        editStage
            .setLive(working, liveOptions())
            .then(
                (shown) => shown && subject?.assetId === assetId && afterDraw(),
            )
    }

    function requestDraw() {
        if (drawScheduled) {
            return
        }
        drawScheduled = true
        nextFrame(() => {
            drawScheduled = false
            present()
        })
    }

    function afterDraw() {
        const renderer = editStage.renderer()
        if (!renderer || editStage.current()?.source !== "canvas") {
            return
        }
        histogram = renderer.readHistogram()
        push()
        clearTimeout(clippingTimer)
        clippingTimer = setTimeout(readClippingNow, CLIPPING_READ_DELAY_MS)
    }

    function clippingLevels() {
        const dataset = viewEl()?.dataset ?? {}
        return {
            fitBox: Number(dataset.measurementBox),
            clippedLevel: Number(dataset.clippedLevel),
            crushedLevel: Number(dataset.crushedLevel),
        }
    }

    async function readClippingNow() {
        const canvas = canvasEl()
        if (
            !canvas ||
            canvas.hidden ||
            splitOn ||
            cropTool.isOpen() ||
            !drawsAsset(subject?.assetId)
        ) {
            return
        }
        const token = ++clippingToken
        let read
        try {
            read = await readClipping(canvas, clippingLevels())
        } catch (error) {
            console.warn(`Could not read the Edit's clipping: ${error.message}`)
            return
        }
        if (token !== clippingToken) {
            return
        }
        fractions = { blown: read.blown, crushed: read.crushed }
        if (clippingBlink) {
            paintClipping(read)
        }
        push()
    }

    function paintClipping(read) {
        const clippingEl = document.getElementById(CLIPPING_ID)
        if (!clippingEl) {
            return
        }
        const style = getComputedStyle(clippingEl)
        clippingEl.width = read.width
        clippingEl.height = read.height
        clippingEl.getContext("2d").putImageData(
            clippingMask(read, {
                blownColor: style.color,
                crushedColor: style.borderColor,
            }),
            0,
            0,
        )
        clippingEl.hidden = false
    }

    function hideClipping() {
        clearTimeout(clippingTimer)
        clippingToken++
        const clippingEl = document.getElementById(CLIPPING_ID)
        if (clippingEl) {
            clippingEl.hidden = true
        }
    }

    function toggleClippingBlink() {
        if (!drawsAsset(subject?.assetId)) {
            return
        }
        clippingBlink = !clippingBlink
        if (clippingBlink) {
            readClippingNow()
        } else {
            hideClipping()
        }
        push()
    }

    function changeable() {
        return Boolean(working)
    }

    function preview(recipe) {
        if (!changeable()) {
            return
        }
        previewing = true
        working = normalize(recipe)
        cropTool.sync()
        requestDraw()
        push()
    }

    function commit(recipe) {
        if (!changeable() || !session) {
            return
        }
        cancelWaitingCommit()
        preview(recipe)
        previewing = false
        session.commit(working)
        push()
    }

    function commitSoon(recipe, via) {
        if (!changeable() || !session) {
            return
        }
        preview(recipe)
        commitWaiting = true
        clearTimeout(commitTimer)
        commitTimer = setTimeout(
            flushCommit,
            via === "key" ? KEY_COMMIT_DELAY_MS : CLICK_COMMIT_DELAY_MS,
        )
    }

    function flushCommit() {
        clearTimeout(commitTimer)
        if (commitWaiting) {
            commitWaiting = false
            commit(working)
        }
    }

    function cancelWaitingCommit() {
        clearTimeout(commitTimer)
        commitWaiting = false
    }

    const changes = {
        slider: (key, value) => withSlider(working, key, value, upright),
        aspect: (aspect) => withAspect(working, aspect, upright),
        swap: () => swappedOrientation(working, upright),
        rotate: (direction) => rotated(working, direction, upright),
        flip: (axis) => flipped(working, axis, upright),
        keepInside: (on) => withKeepInside(working, on, upright),
        resetSection: (id) => resetSection(working, id, upright),
        resetAll: () => resetAll(working, upright),
    }

    function changeOf(kind, ...args) {
        return working && upright ? changes[kind](...args) : working
    }

    function dragOf(key) {
        return working && upright ? sliderDrag(working, key, upright) : null
    }

    function change(kind, ...args) {
        if (working && upright) {
            commit(changes[kind](...args))
        }
    }

    function undo() {
        if (session) {
            flushCommit()
            session.undo()
        }
    }

    function redo() {
        if (session) {
            flushCommit()
            session.redo()
        }
    }

    function revert() {
        if (working) {
            commit(normalize(null))
        }
    }

    function toggleCropTool() {
        if (!drawsAsset(subject?.assetId) || !upright) {
            return
        }
        if (cropTool.isOpen()) {
            cropTool.close()
        } else if (changeable()) {
            closeSplit()
            cropTool.open()
        }
        present()
        push()
    }

    function closeSplit() {
        splitOn = false
        syncSplit()
        hideClipping()
    }

    function done() {
        if (!session) {
            return
        }
        flushCommit()
        const toolWasOpen = toolOpen()
        cropTool.close()
        previewing = false
        session.done()
        if (toolWasOpen) {
            present()
        }
        push()
    }

    function cancel() {
        cancelWaitingCommit()
        cropTool.close()
        previewing = false
        session?.cancel()
        const shown = session?.snapshot().recipe
        if (shown) {
            working = shown
            sessionRecipe = shown
        }
        present()
        push()
    }

    function escapeEdit() {
        if (!drawsAsset(subject?.assetId)) {
            return false
        }
        if (cropTool.levelOn()) {
            cropTool.setLevel(false)
            push()
            return true
        }
        if (held()) {
            if (!leaving) {
                leaving = ask(HELD_MESSAGE)
                    .then((choice) => {
                        if (choice === LeaveChoice.save) {
                            done()
                        } else if (choice === LeaveChoice.discard) {
                            cancel()
                        }
                        return false
                    })
                    .finally(() => (leaving = null))
            }
            return true
        }
        if (cropTool.isOpen()) {
            toggleCropTool()
            return true
        }
        return false
    }

    function hasPending() {
        return held() || Boolean(session?.hasUnsaved())
    }

    function beforeLeave() {
        if (leaving) {
            return Promise.resolve(false)
        }
        if (!hasPending()) {
            return Promise.resolve(true)
        }
        leaving = decideLeave().finally(() => (leaving = null))
        return leaving
    }

    async function decideLeave() {
        if (!held()) {
            await Promise.race([
                session.settled(),
                new Promise((resolve) => setTimeout(resolve, SAVE_SETTLE_MS)),
            ])
            if (!hasPending()) {
                return true
            }
        }
        const holding = held()
        const choice = await ask(holding ? HELD_MESSAGE : SAVE_PENDING_MESSAGE)
        if (choice === LeaveChoice.stay) {
            return false
        }
        if (choice === LeaveChoice.save) {
            done()
        } else if (holding) {
            cancel()
        } else {
            cancelWaitingCommit()
            session?.discard()
            working = session?.snapshot().recipe ?? working
            sessionRecipe = working
            previewing = false
        }
        return true
    }

    async function ask(message) {
        clearTimeout(commitTimer)
        const choice = await askToLeave({ message })
        if (choice === LeaveChoice.stay && commitWaiting) {
            commitTimer = setTimeout(flushCommit, KEY_COMMIT_DELAY_MS)
        }
        return choice
    }

    function reloadSessionsOnShow(event) {
        if (event.persisted) {
            sessions.forEach((kept) => kept.load())
        }
    }

    function toggleLevel() {
        if (!drawsAsset(subject?.assetId) || !upright || !changeable()) {
            return
        }
        const on = !cropTool.levelOn()
        if (on) {
            closeSplit()
        }
        cropTool.setLevel(on)
        present()
        push()
    }

    function cycleCropGuide() {
        if (cropTool.isOpen()) {
            cropTool.cycleGuide()
        }
    }

    function swapCropAspect() {
        if (cropTool.isOpen() && working && upright) {
            commit(swappedOrientation(working, upright))
        }
    }

    async function autoStraighten() {
        if (!drawsAsset(subject?.assetId) || autoBusy || !changeable()) {
            return
        }
        flushCommit()
        const { assetId } = subject
        autoBusy = true
        push()
        try {
            const response = await http.get(
                `/api/edit/r/${context.getRepoId()}/asset/${assetId}/auto-straighten`,
                { params: { recipe: JSON.stringify(working) } },
            )
            if (subject?.assetId !== assetId || !working) {
                return
            }
            if (response.data.angle === null) {
                showWarningSnackBar(NOTHING_TO_LEVEL_MESSAGE)
            } else {
                commit(
                    withSlider(
                        working,
                        "straighten",
                        response.data.angle,
                        upright,
                    ),
                )
            }
        } catch (error) {
            console.error(`Could not level ${assetId}`, error)
            const status = error?.response?.status
            const reason = error?.response?.data?.error
            if (status === 503 && reason) {
                showWarningSnackBar(reason)
            } else {
                showErrorSnackBar(
                    status === 400 && reason ? reason : AUTO_FAILED_MESSAGE,
                )
            }
        } finally {
            autoBusy = false
            push()
        }
    }

    function toggleSplit() {
        if (!drawsAsset(subject?.assetId) || toolOpen()) {
            return
        }
        splitOn = !splitOn
        if (splitOn) {
            hideClipping()
        } else if (clippingBlink) {
            readClippingNow()
        }
        syncSplit()
        present()
        push()
    }

    function syncSplit() {
        const splitEl = document.getElementById(SPLIT_ID)
        if (!splitEl) {
            return
        }
        splitEl.hidden = !splitOn
        splitEl.style.setProperty("--edit-split", `${splitAt * 100}%`)
        document
            .getElementById(SPLIT_HANDLE_ID)
            ?.setAttribute("aria-valuenow", String(Math.round(splitAt * 100)))
    }

    function moveSplit(at) {
        splitAt = Math.min(1 - SPLIT_MARGIN, Math.max(SPLIT_MARGIN, at))
        syncSplit()
        requestDraw()
    }

    function bindSplit(fragmentEl) {
        const handleEl = fragmentEl.querySelector(`#${SPLIT_HANDLE_ID}`)
        const splitEl = fragmentEl.querySelector(`#${SPLIT_ID}`)
        if (!handleEl || !splitEl) {
            return
        }
        let dragging = false
        handleEl.addEventListener("pointerdown", (event) => {
            if (event.button !== 0) {
                return
            }
            dragging = true
            handleEl.setPointerCapture(event.pointerId)
            event.preventDefault()
        })
        handleEl.addEventListener("pointermove", (event) => {
            if (!dragging) {
                return
            }
            const box = splitEl.getBoundingClientRect()
            moveSplit((event.clientX - box.left) / box.width)
        })
        const end = () => (dragging = false)
        handleEl.addEventListener("pointerup", end)
        handleEl.addEventListener("pointercancel", end)
        handleEl.addEventListener("keydown", (event) => {
            const step = {
                ArrowLeft: -SPLIT_KEY_STEP,
                ArrowRight: SPLIT_KEY_STEP,
            }[event.key]
            if (step) {
                event.preventDefault()
                moveSplit(splitAt + step)
            }
        })
    }

    function panelMinimums(vertical) {
        const styles = getComputedStyle(viewEl() ?? document.documentElement)
        const token = (name) => parseFloat(styles.getPropertyValue(name))
        const sizeOf = (id) => {
            const el = document.getElementById(id)
            return el ? (vertical ? el.offsetHeight : el.offsetWidth) : 0
        }
        return {
            panel: token(
                vertical ? "--edit-panel-min-height" : "--edit-panel-min-width",
            ),
            content:
                token(
                    vertical
                        ? "--detail-stage-min-height"
                        : "--detail-stage-min-width",
                ) +
                sizeOf("detailPanel") +
                sizeOf("detailPanelDivider"),
        }
    }

    function snapshot() {
        const state = sessionSnapshot
        const ready = Boolean(
            open && canEdit() && working && upright && session,
        )
        return {
            open,
            ready,
            refusal: open ? refusalOf() : "",
            recipe: working,
            upright,
            status: state?.status ?? "idle",
            canUndo: ready && Boolean(state?.canUndo),
            canRedo: ready && Boolean(state?.canRedo),
            held: ready && held(),
            heldCount: ready ? heldCountNow() : 0,
            edited: Boolean(working) && !isIdentity(working),
            cropToolOpen: cropTool.isOpen(),
            levelOn: cropTool.levelOn(),
            splitOn,
            clippingBlink,
            histogram,
            fractions,
            autoBusy,
        }
    }

    function push() {
        const shown = snapshot()
        view?.sync(shown)
        syncBar(shown)
    }

    function syncBar({ ready, held: holding, heldCount, cropToolOpen }) {
        const barEl = document.getElementById(BAR_ID)
        if (!barEl) {
            return
        }
        barEl.hidden = !ready || (!holding && !cropToolOpen)
        barEl.toggleAttribute("data-crop", cropToolOpen)
        const doneEl = barEl.querySelector(`[${Const.attributes.editDone}]`)
        if (doneEl) {
            doneEl.disabled = !holding
        }
        const countEl = barEl.querySelector(
            `[${Const.attributes.editHeldCount}]`,
        )
        if (countEl) {
            countEl.hidden = !holding
            countEl.textContent = `${heldCount} ${heldCount === 1 ? "edit" : "edits"} pending`
        }
    }

    function heldCountNow() {
        if (!held()) {
            return 0
        }
        const counted = sessionSnapshot?.heldCount ?? 0
        const onItsWay =
            commitWaiting ||
            (previewing && !sameRecipe(working, sessionSnapshot?.recipe))
        return Math.max(1, counted + (onItsWay ? 1 : 0))
    }

    function connect(connected) {
        view = connected
        push()
        return {
            disconnect: () => {
                if (view === connected) {
                    view = null
                }
            },
            preview,
            commit,
            commitSoon,
            done,
            cancel,
            change,
            changeOf,
            dragOf,
            undo,
            redo,
            revert,
            toggleCropTool,
            toggleLevel,
            toggleSplit,
            toggleClippingBlink,
            autoStraighten,
            recipe: () => working,
        }
    }

    return {
        start,
        attach,
        showAsset,
        afterShown,
        toggle,
        toggleCropTool,
        cycleCropGuide,
        swapCropAspect,
        done,
        undo,
        redo,
        beforeLeave,
        hasUnsaved: hasPending,
        isOpen: () => open,
    }
}
