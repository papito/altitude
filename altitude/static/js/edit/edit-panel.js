import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { clippingMask, readClipping } from "../common/clipping.js"
import { createDock } from "../common/dock.js"
import { getActiveModalHost, ModalHost } from "../common/modal.js"
import { showErrorSnackBar, showWarningSnackBar } from "../common/snackbar.js"
import { readStoredObject, writeStoredFields } from "../common/stored-state.js"
import { getHttpErrorMessage, http, isRefusal } from "../http/client.js"
import {
    flipped,
    resetSection,
    rotated,
    sliderDrag,
    withKeepInside,
    withSlider,
} from "./adjust.js"
import { registerEditKeys } from "../common/edit-keys.js"
import { Shortcut, shortcutText } from "../common/shortcuts.js"
import { createCropTool } from "./crop-tool.js"
import { createEditSession } from "./edit-session.js"
import { uprightOf } from "./edit-stage.js"
import { announceLatestVersion } from "../search-results/cell-version.js"
import { askToLeave, LeaveChoice } from "../search-results/leave-dialog.js"
import { createStageSplit } from "../search-results/stage-split.js"
import { readVersionAnswer } from "../search-results/version-answer.js"
import { editedSize } from "./geometry.js"
import { isIdentity, normalize, sameRecipe } from "./recipe.js"
import { isRendererSupported } from "./renderer.js"

export const DEFAULT_WIDTH_SHARE = 28
export const DEFAULT_HEIGHT_SHARE = 42

const VIEW_ID = "imageDetailView"
const PANEL_ID = "editPanel"
const DIVIDER_ID = "editPanelDivider"
const CANVAS_ID = "editCanvas"
const CLIPPING_ID = "editClipping"
const SPLIT_ID = "editSplit"

const OPPOSITE = Object.freeze({
    left: "right",
    right: "left",
    top: "bottom",
    bottom: "top",
})

const CLIPPING_READ_DELAY_MS = 150

const HELD_MESSAGE = "Save your changes to this photo?"

const KEY_COMMIT_DELAY_MS = 400
const CLICK_COMMIT_DELAY_MS = 300
const NO_WEBGL_REFUSAL = "Editing requires WebGL2."
const OLDER_VERSION_REFUSAL = "Only the latest version can be edited"
const UNDECODABLE_REFUSAL = "The browser could not decode this image"

let controller = null

export function connectEditView(view) {
    return controller?.connect(view) ?? null
}

function nextFrame(fn) {
    // A hidden tab runs no animation frames.
    if (document.visibilityState === "visible") {
        requestAnimationFrame(fn)
    } else {
        setTimeout(fn, 0)
    }
}

export function createEditPanel({
    context,
    detailUrl,
    editStage,
    detailPanel,
    showOriginal,
}) {
    let open =
        !detailUrl.closesEditPanel() &&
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
    let tool = null
    let splitOn = false
    let clippingBlink = false
    let histogram = null
    let fractions = null
    let clippingTimer = 0
    let clippingToken = 0
    let drawScheduled = false
    const views = new Set()
    let leaving = null

    const split = createStageSplit({ id: SPLIT_ID, onMove: requestDraw })

    const cropTool = createCropTool({
        tool: () => tool,
        closeTool: closeStageTool,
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
            isCropToolOpen: () => tool === "crop",
            hasHeldEdit: () => drawsAsset(subject?.assetId) && held(),
            escapeEdit,
        })
        dock.start()
        detailPanel.onLayoutChange(() => {
            if (panelEl()) {
                dock.layOut()
            }
        })

        document.addEventListener("click", (event) => {
            if (
                event.target instanceof Element &&
                event.target.closest(`[${Const.attributes.editPanelToggle}]`)
            ) {
                toggle()
            }
        })

        window.addEventListener("beforeunload", (event) => {
            if (
                held() ||
                [...sessions.values()].some((kept) => !isAtRest(kept))
            ) {
                event.preventDefault()
                event.returnValue = ""
            }
        })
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
        if (isToolOnStage()) {
            tool = null
        }
        splitOn = false
        clippingBlink = false
        if (!panelEl()) {
            return
        }
        applyOpenState()
        dock.layOut()
        dock.bindDivider(fragmentEl.querySelector(`#${DIVIDER_ID}`))
        split.attach()
    }

    function showAsset({
        assetId,
        latestVersion,
        isOlderVersion,
        editable,
        refusal,
    }) {
        const wasOnShow = isOnShow()
        if (subject && (subject.assetId !== assetId || isOlderVersion)) {
            leaveAsset()
        }
        const undrawable =
            subject?.assetId === assetId ? subject.undrawable : null
        subject = {
            assetId,
            latestVersion,
            isOlderVersion,
            editable,
            refusal,
            undrawable,
        }
        upright = uprightOf(latestVersion)
        syncToggle()
        if (!panelEl()) {
            return
        }
        if (isOnShow() !== wasOnShow) {
            layOut()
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
        if (!open || !canEdit()) {
            return
        }
        const shown = editStage.current()
        if (refuseIfUndrawable(assetId)) {
            return
        }
        if (shown?.source === "canvas" && shown.upright) {
            upright = shown.upright
        } else if (!upright && shown?.upright) {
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
        closeStageTool()
        closeSplit()
        clippingBlink = false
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

    function isOnShow() {
        return open && !subject?.isOlderVersion
    }

    function canEdit() {
        return Boolean(
            subject?.editable &&
            !subject.isOlderVersion &&
            !subject.undrawable &&
            isRendererSupported(),
        )
    }

    function refusalOf() {
        if (!subject || canEdit()) {
            return ""
        }
        if (!isRendererSupported()) {
            return NO_WEBGL_REFUSAL
        }
        return (
            subject.undrawable ??
            subject.refusal ??
            (subject.isOlderVersion ? OLDER_VERSION_REFUSAL : "")
        )
    }

    function syncToggle() {
        const refusal = refusalOf()
        document
            .querySelectorAll(`[${Const.attributes.editPanelToggle}]`)
            .forEach((buttonEl) => {
                buttonEl.setAttribute("aria-pressed", String(isOnShow()))
                // `disabled` would keep keyboard and screen reader users from
                // reaching the title, which gives the reason.
                buttonEl.setAttribute(
                    "aria-disabled",
                    String(Boolean(refusal) && !isOnShow()),
                )
                buttonEl.title =
                    refusal || `Edit (${shortcutText(Shortcut.editPanel)})`
            })
    }

    function applyOpenState() {
        viewEl()?.toggleAttribute(Const.attributes.editPanelOpen, isOnShow())
        syncToggle()
    }

    function layOut() {
        applyOpenState()
        dock.layOut()
        detailPanel.layOut()
    }

    function toggle({ fromKey = false } = {}) {
        if (
            !panelEl() ||
            getActiveModalHost() !== ModalHost.assetDetail ||
            !subject
        ) {
            return
        }
        if (!isOnShow() && !canEdit()) {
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
        layOut()
        if (open && canEdit()) {
            showOriginal.release()
            startSession()
            const { assetId } = subject
            editStage
                .setEditing(true)
                .then((shown) => shown && afterShown(assetId))
        } else {
            editStage.setEditing(false)
            stopSession()
        }
        push()
    }

    function startSession() {
        const { assetId, latestVersion } = subject
        if (session?.assetId === assetId) {
            session.moveTo(latestVersion)
            return
        }
        stopSession()
        session = sessionOf(assetId, latestVersion)
        session.moveTo(latestVersion)
        const snapshot = session.snapshot()
        previewing = false
        working = snapshot.recipe
        sessionRecipe = snapshot.recipe
        unsubscribe = session.subscribe(onSessionChange)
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
            forgetIfSaved(left)
        }
    }

    function isAtRest(kept) {
        return !kept.hasUnsaved() && !kept.isLocked()
    }

    function forgetIfSaved(kept) {
        if (kept !== session && isAtRest(kept)) {
            sessions.delete(kept.assetId)
        }
    }

    function sessionOf(assetId, latestVersion) {
        const found =
            sessions.get(assetId) ?? createSession(assetId, latestVersion)
        sessions.set(assetId, found)
        return found
    }

    function lock({ assetId, latestVersion, change }) {
        if (subject?.assetId === assetId && isToolOnStage()) {
            closeStageTool()
            present()
        }
        return sessionOf(assetId, latestVersion).lock(change)
    }

    function createSession(assetId, latestVersion) {
        const created = createEditSession({
            assetId,
            latest: latestVersion,
            save: (edit) => saveEdit(assetId, edit),
            onLatest: (latest) => announceLatestVersion({ assetId, latest }),
            isRefusal,
            onConflict: ({ fileName }, { mayBeSaved }) =>
                showWarningSnackBar(
                    mayBeSaved
                        ? `${fileName} has a newer version, which may be your last save. The changes in the Edit panel were dropped`
                        : `${fileName} was changed elsewhere, so your changes to it were dropped`,
                ),
            onFailure: (error, { fileName }) => {
                const reason = getHttpErrorMessage(error)
                showErrorSnackBar(
                    drawsAsset(assetId)
                        ? `Could not save the Edit: ${reason}`
                        : `Your changes to ${fileName} are kept in its Edit panel, but could not be saved: ${reason}`,
                )
            },
        })
        created.subscribe(() => forgetIfSaved(created))
        return created
    }

    function saveEdit(assetId, { seen, recipe }) {
        return readVersionAnswer(
            http.post(
                `/api/version/r/${context.getRepoId()}/asset/${assetId}/edit`,
                {
                    seenVersion: seen.version,
                    seenFileKey: seen.fileKey,
                    recipe,
                },
            ),
        )
    }

    function drawsAsset(assetId) {
        return open && subject?.assetId === assetId && canEdit()
    }

    function onSessionChange(snapshot) {
        sessionSnapshot = snapshot
        if (snapshot.assetId !== subject?.assetId) {
            return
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
            wholeFrame: tool === "crop",
            split: splitOn && !isToolOnStage() ? split.at() : null,
            changing: previewing,
        }
    }

    function isToolOnStage() {
        return tool === "crop" || tool === "level"
    }

    function setTool(next) {
        tool = next
        if (isToolOnStage()) {
            closeSplit()
        }
        cropTool.toolChanged()
    }

    function closeStageTool() {
        if (isToolOnStage()) {
            setTool(null)
        }
    }

    function toggleTool(name) {
        if (!drawsAsset(subject?.assetId) || !upright || !changeable()) {
            return
        }
        setTool(tool === name ? null : name)
        present()
        push()
    }

    function held() {
        return Boolean(
            session &&
            working &&
            sessionSnapshot &&
            (commitWaiting || !isIdentity(working)),
        )
    }

    function present() {
        if (!working || !drawsAsset(subject?.assetId)) {
            return
        }
        showOriginal.release()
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
        clippingToken++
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
            tool === "crop" ||
            !drawsAsset(subject?.assetId)
        ) {
            return
        }
        const token = ++clippingToken
        let read = null
        try {
            read = await readClipping(canvas, clippingLevels())
        } catch (error) {
            console.warn(`Could not read the Edit's clipping: ${error.message}`)
        }
        if (token !== clippingToken) {
            return
        }
        fractions = read && { blown: read.blown, crushed: read.crushed }
        if (!read) {
            hideClipping()
        } else if (clippingBlink) {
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
        return Boolean(working) && !sessionSnapshot?.locked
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
        rotate: (direction) => rotated(working, direction, upright),
        flip: (axis) => flipped(working, axis, upright),
        keepInside: (on) => withKeepInside(working, on, upright),
        resetSection: (id) => resetSection(working, id, upright),
    }

    function changeOf(kind, ...args) {
        return working && upright ? changes[kind](...args) : working
    }

    function dragOf(key) {
        return changeable() && upright
            ? sliderDrag(working, key, upright)
            : null
    }

    function change(kind, ...args) {
        if (working && upright) {
            commit(changes[kind](...args))
        }
    }

    function turn(kind, way) {
        if (tool === "straighten") {
            setTool(null)
        }
        change(kind, way)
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

    function closeSplit() {
        splitOn = false
        split.show(splitOn)
        hideClipping()
    }

    function done() {
        if (!session || !changeable()) {
            return
        }
        if (commitWaiting || previewing) {
            commit(working)
        }
        const toolWasOnStage = isToolOnStage()
        closeStageTool()
        previewing = false
        session.done()
        if (toolWasOnStage) {
            present()
        }
        push()
    }

    function cancel() {
        if (!changeable()) {
            return
        }
        cancelWaitingCommit()
        closeStageTool()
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
        if (tool === "level") {
            toggleTool("level")
            return true
        }
        if (asksBeforeLeaving()) {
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
        if (tool === "crop") {
            toggleTool("crop")
            return true
        }
        return false
    }

    function asksBeforeLeaving() {
        return held() && changeable()
    }

    function beforeLeave() {
        if (leaving) {
            return Promise.resolve(false)
        }
        if (!asksBeforeLeaving()) {
            return Promise.resolve(true)
        }
        leaving = decideLeave().finally(() => (leaving = null))
        return leaving
    }

    async function decideLeave() {
        const choice = await ask(HELD_MESSAGE)
        if (choice === LeaveChoice.stay) {
            return false
        }
        if (choice === LeaveChoice.save) {
            done()
        } else {
            cancel()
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

    function cycleCropGuide() {
        if (tool === "crop") {
            cropTool.cycleGuide()
        }
    }

    function toggleSplit() {
        if (!snapshot().canSplit) {
            return
        }
        splitOn = !splitOn
        if (splitOn) {
            hideClipping()
        } else if (clippingBlink) {
            readClippingNow()
        }
        split.show(splitOn)
        present()
        push()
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
        const heldCount = ready ? heldCountNow() : 0
        const locked = ready && Boolean(state?.locked)
        const isFree = ready && !locked
        const size = ready
            ? editedSize(upright.width, upright.height, working)
            : null
        return {
            ready,
            refusal: open ? refusalOf() : "",
            recipe: working,
            status: state?.status ?? "idle",
            version: state?.version ?? null,
            locked,
            otherChange: ready ? state.otherChange : null,
            heldCount,
            canUndo: ready && Boolean(state?.canUndo),
            canRedo: ready && Boolean(state?.canRedo),
            canSplit: isFree && heldCount > 0 && !isToolOnStage(),
            canCancel: isFree && (heldCount > 0 || isToolOnStage()),
            canSave: isFree && heldCount > 0,
            tool,
            cropGuide: cropTool.guideLabel(),
            cropSize: size ? `${size.width} × ${size.height} px` : "",
            splitOn,
            clippingBlink,
            histogram,
            fractions,
        }
    }

    function push() {
        if (splitOn && !previewing && !held()) {
            closeSplit()
            requestDraw()
        }
        const shown = snapshot()
        views.forEach((view) => view.sync(shown))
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
        views.add(connected)
        connected.sync(snapshot())
        return {
            disconnect: () => views.delete(connected),
            preview,
            commit,
            commitSoon,
            done,
            cancel,
            change,
            turn,
            changeOf,
            dragOf,
            undo,
            redo,
            toggleTool,
            cycleCropGuide,
            toggleSplit,
            toggleClippingBlink,
            recipe: () => (changeable() ? working : null),
        }
    }

    return {
        start,
        attach,
        showAsset,
        afterShown,
        toggle,
        toggleCropTool: () => toggleTool("crop"),
        cycleCropGuide,
        done,
        undo,
        redo,
        beforeLeave,
        lock,
        changeUnderWay: (assetId) =>
            sessions.get(assetId)?.snapshot().otherChange ?? null,
        hasUnsaved: asksBeforeLeaving,
        keepsUnsavedOf: (assetId) =>
            Boolean(sessions.get(assetId)?.hasUnsaved()),
    }
}
