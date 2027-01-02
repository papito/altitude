import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { ensureChoiceMenus } from "../common/choice-menus.js"
import { createDock } from "../common/dock.js"
import { focusBack, keepFocusWithin } from "../common/focus.js"
import { getActiveModalHost, ModalHost } from "../common/modal.js"
import { Shortcut, shortcutText } from "../common/shortcuts.js"
import {
    showErrorSnackBar,
    showSuccessSnackBar,
    showWarningSnackBar,
} from "../common/snackbar.js"
import { FIELDS } from "../assets/after-change.js"
import { readStoredObject, writeStoredFields } from "../common/stored-state.js"
import { http } from "../http/client.js"
import { uprightOf } from "../edit/edit-stage.js"
import { mapBox } from "../edit/geometry.js"
import { removeAssetsFromGrid } from "./cell-removal.js"
import { createDetailEditing } from "./detail-editing.js"
import { createDetailFields } from "./detail-fields.js"
import { createFaceCorrections } from "./face-corrections.js"
import {
    createFaceHighlights,
    FRAME_TIME_TOLERANCE_MS,
    LAYER_ID,
} from "./face-highlights.js"
import { showsPersonChip } from "./filtered-title.js"
import { reloadPersonTitle } from "./person-title.js"
import { runSearch } from "./search.js"
import { versionComments } from "./version-comments.js"

export const DEFAULT_WIDTH_SHARE = 30
export const DEFAULT_HEIGHT_SHARE = 35

const VIEW_ID = "imageDetailView"
const STAGE_ID = "imageDetailStage"
const TITLE_ID = "detailPanelTitle"
const CONTENT_ID = "detailPanelContent"
const PEOPLE_ID = "detailPanelPeople"
const DIVIDER_ID = "detailPanelDivider"
const HIGHLIGHTS_REFUSAL =
    "Face highlights are shown on the latest version only"
const ALL_DETAILS = `[${Const.attributes.allDetails}]`

export function createDetailPanel({ context, detailUrl, afterChange }) {
    const state = rememberedState()

    let subject = null
    let shownSize = null
    let shownEdit = null
    let highlightsShown = true
    let loadedAssetId = null
    let isContentDue = true
    let lastLoad = 0
    let selectedFaceId = null
    let leaving = null
    let mergedInto = null
    let hasStaleChip = false
    const layoutListeners = new Set()
    const loadedListeners = new Set()
    const lineListeners = new Set()

    const highlights = createFaceHighlights()
    const corrections = createFaceCorrections({
        context,
        sectionEl,
        afterEdit,
        reloadSection,
        cancelChange,
    })
    const editing = createDetailEditing({ reload })
    const fields = createDetailFields({
        editing,
        onSaved: () => afterChange({ only: FIELDS }),
    })

    const dock = createDock({
        storage: { key: Const.localStore.assetDetailView, field: "dock" },
        pickAttribute: Const.attributes.detailDockSide,
        layout: {
            sideAttribute: "data-detail-dock-side",
            shareProperty: "--detail-panel-share",
        },
        container: viewEl,
        sizeEl: viewEl,
        divider: () => document.getElementById(DIVIDER_ID),
        defaults: {
            side: () => Const.dockSides.right,
            widthShare: DEFAULT_WIDTH_SHARE,
            heightShare: DEFAULT_HEIGHT_SHARE,
        },
        minimums: panelMinimums,
        orientsDivider: true,
        onSideChange: announceLayout,
    })

    function announceLayout() {
        layoutListeners.forEach((listener) => listener())
    }

    function viewEl() {
        return document.getElementById(VIEW_ID)
    }

    function contentEl() {
        return document.getElementById(CONTENT_ID)
    }

    function shownVideoEl() {
        const videoEl = document.querySelector(`#${STAGE_ID} video`)
        return videoEl && !videoEl.closest("media-controller").hidden
            ? videoEl
            : null
    }

    function start() {
        dock.start()
        corrections.bind()
        editing.start()
        editing.addKind(versionComments)
        fields.start()
        loadedListeners.add(fields.onLoaded)

        Alpine.effect(() => {
            if (getActiveModalHost() !== ModalHost.assetDetail) {
                // Called directly, the stores it reads would rerun the effect
                queueMicrotask(() => flushLeaving({ closing: true }))
            }
        })

        document.addEventListener("click", (event) => {
            const target = event.target
            if (!(target instanceof Element)) {
                return
            }

            if (target.closest(`[${Const.attributes.detailPanelToggle}]`)) {
                toggle()
            } else if (
                target.closest(`[${Const.attributes.faceHighlightsToggle}]`)
            ) {
                toggleHighlights()
            } else if (target.closest(`[${Const.attributes.detailMember}]`)) {
                showMember(target.closest(`[${Const.attributes.detailMember}]`))
            } else if (target.closest(`[${Const.attributes.faceRow}]`)) {
                selectFace(
                    target
                        .closest(`[${Const.attributes.faceId}]`)
                        .getAttribute(Const.attributes.faceId),
                )
            } else if (
                target.closest(`#${LAYER_ID} [${Const.attributes.faceId}]`)
            ) {
                selectFromHighlight(
                    target
                        .closest(`[${Const.attributes.faceId}]`)
                        .getAttribute(Const.attributes.faceId),
                )
            }
        })

        // `toggle` does not bubble
        document.addEventListener(
            "toggle",
            (event) => {
                if (event.target.matches?.(ALL_DETAILS)) {
                    remember({ allDetails: event.target.open })
                }
            },
            true,
        )

        syncToggleButtons()
    }

    function attach(fragmentEl) {
        ensureChoiceMenus(fragmentEl)
        loadedAssetId = null
        fields.resetVisibility()
        state.panelOpen =
            detailUrl.panelOpenInLocation() ?? rememberedState().panelOpen
        applyOpenState()
        dock.layOut()
        dock.bindDivider(fragmentEl.querySelector(`#${DIVIDER_ID}`))

        const videoEl = fragmentEl.querySelector("video")
        for (const type of ["pause", "play", "seeked"]) {
            videoEl?.addEventListener(type, drawHighlights)
        }
    }

    function showAsset({
        assetId,
        isCurrent,
        title = "",
        latestVersion = null,
        isOlderVersion = false,
        load = true,
    }) {
        if (leaving && leaving.assetId !== assetId) {
            flushLeaving()
        }

        if (subject?.assetId !== assetId) {
            fields.resetVisibility()
        }
        subject = { assetId, isCurrent, isOlderVersion }
        const titleEl = document.getElementById(TITLE_ID)
        titleEl.textContent = title
        titleEl.title = title
        shownSize = isOlderVersion ? uprightOf(latestVersion) : null
        shownEdit = null
        highlightsShown = true
        selectedFaceId = null
        corrections.selectionChanged()
        highlights.clear()
        if (loadedAssetId !== assetId) {
            loadedAssetId = null
            isContentDue = true
            contentEl()?.replaceChildren()
        } else {
            paintRows()
            writeDimensions()
        }
        syncToggleButtons()
        if (load) {
            detailUrl.show({ assetId, panelOpen: state.panelOpen })
            loadIfWanted()
        }
    }

    function setShownSize({ width, height, edit = null, highlights = true }) {
        if (subject?.isOlderVersion) {
            return
        }
        shownSize = { width, height }
        shownEdit = edit
        highlightsShown = highlights
        writeDimensions()
        drawHighlights()
    }

    async function toggle() {
        if (state.panelOpen && !(await editing.beforeLeave())) {
            return
        }
        state.panelOpen = !state.panelOpen
        remember({ panelOpen: state.panelOpen })
        applyOpenState()
        if (subject) {
            detailUrl.show({
                assetId: subject.assetId,
                panelOpen: state.panelOpen,
            })
        }

        if (state.panelOpen) {
            dock.layOut()
            centerShownMember()
            loadIfWanted()
        }
        announceLayout()
    }

    function showMember(memberEl) {
        const assetId = memberEl.getAttribute(Const.attributes.detailMember)
        if (assetId !== subject?.assetId) {
            document.body.dispatchEvent(
                new CustomEvent(Const.events.showDetailMember, {
                    detail: { assetId },
                }),
            )
        }
    }

    function centerShownMember() {
        const listEl = contentEl()?.querySelector(
            `[${Const.attributes.detailMembers}]`,
        )
        const shownEl = listEl?.querySelector("[aria-current]")
        if (shownEl) {
            listEl.scrollLeft =
                shownEl.offsetLeft -
                (listEl.clientWidth - shownEl.offsetWidth) / 2
        }
    }

    function toggleHighlights({ fromKey = false } = {}) {
        if (subject?.isOlderVersion) {
            if (fromKey) {
                showWarningSnackBar(HIGHLIGHTS_REFUSAL)
            }
            return
        }
        state.highlightsOn = !state.highlightsOn
        selectedFaceId = null
        corrections.selectionChanged()
        remember({ highlightsOn: state.highlightsOn })
        syncToggleButtons()
        paintRows()
        loadIfWanted()
        drawHighlights()
    }

    function selectFace(faceId) {
        selectedFaceId = selectedFaceId === faceId ? null : faceId
        corrections.selectionChanged()
        paintRows()

        const face = selectedFaceId && faces().find((f) => f.faceId === faceId)
        const videoEl = shownVideoEl()
        if (
            face &&
            videoEl &&
            face.frameTimeMs !== null &&
            !subject.isOlderVersion
        ) {
            videoEl.currentTime = face.frameTimeMs / 1000
            videoEl.pause()
        }

        drawHighlights()
    }

    function selectFromHighlight(faceId) {
        selectFace(faceId)

        if (selectedFaceId !== faceId) {
            return
        }

        if (!state.panelOpen) {
            toggle()
        }
        rowOf(faceId)?.scrollIntoView({ block: "nearest" })
    }

    function wantsFragment() {
        return (
            state.panelOpen ||
            (state.highlightsOn && context.hasFeature(Const.features.people))
        )
    }

    async function loadIfWanted() {
        const hostEl = contentEl()
        if (
            !subject ||
            !hostEl ||
            !wantsFragment() ||
            loadedAssetId === subject.assetId
        ) {
            return
        }

        const { assetId, isCurrent } = subject
        const load = ++lastLoad
        const isWanted = () =>
            load === lastLoad && isCurrent() && subject.assetId === assetId
        loadedAssetId = assetId

        try {
            const response = await http.get(
                `/htmx/asset/r/${context.getRepoId()}/detail-panel/${assetId}`,
                { params: context.triagedVals() },
            )

            if (!isWanted()) {
                return
            }

            if (isContentDue) {
                isContentDue = false
                showContent(hostEl, response.data)
            } else {
                showLines(response.data)
            }
        } catch (error) {
            if (!isWanted()) {
                return
            }

            loadedAssetId = null
            console.error("Error loading the Detail panel", error)
            showErrorSnackBar("Could not load the asset's details")
        }
    }

    function showContent(hostEl, html) {
        const putTypedBack = editing.keepTyped()
        const putFocusBack = keepFocusWithin(hostEl)
        hostEl.innerHTML = html
        putTypedBack()
        putFocusBack({ preventScroll: true })
        htmx.process(hostEl)
        hostEl.querySelector(ALL_DETAILS).open = rememberedState().allDetails
        centerShownMember()
        loadedListeners.forEach((listener) => listener())
        writeDimensions()
        paintRows()
        drawHighlights()
    }

    function showLines(html) {
        const newPanelEl = new DOMParser().parseFromString(html, "text/html")
        lineListeners.forEach((listener) => listener(newPanelEl))
    }

    function sectionEl() {
        return contentEl()?.querySelector(`#${PEOPLE_ID}`) ?? null
    }

    function afterEdit({
        sectionEl: newSectionEl,
        message,
        deletedPersonId,
        deletedPersonMessage,
        mergedPersonId,
        mergedIntoId,
        namedPersonId,
        byPointer,
    }) {
        showSuccessSnackBar(
            deletedPersonMessage
                ? `${message.replace(/\.?$/, ".")} ${deletedPersonMessage}`
                : message,
        )
        document.body.dispatchEvent(
            new CustomEvent(Const.events.peopleChanged, {
                detail: { personId: deletedPersonId },
            }),
        )

        const searchedPersonId = Alpine.store(
            Const.state.searchParams,
        ).viewedPersonId()
        if (namedPersonId && namedPersonId === searchedPersonId) {
            reloadPersonTitle(context.getRepoId(), namedPersonId)
        }
        if (namedPersonId && showsPersonChip(namedPersonId)) {
            hasStaleChip = true
            if (getActiveModalHost() !== ModalHost.assetDetail) {
                flushLeaving({ closing: true })
            }
        }
        if (
            mergedPersonId &&
            [mergedPersonId, mergedIntoId].includes(searchedPersonId)
        ) {
            mergedInto = mergedIntoId
            if (getActiveModalHost() !== ModalHost.assetDetail) {
                flushLeaving({ closing: true })
            }
        }

        const shownSectionEl = sectionEl()
        if (
            !shownSectionEl ||
            newSectionEl.getAttribute(Const.attributes.appAssetId) !==
                subject?.assetId
        ) {
            return
        }

        shownSectionEl.replaceWith(newSectionEl)
        selectedFaceId = null
        corrections.selectionChanged()
        paintRows()
        drawHighlights()
        noteViewedPerson(newSectionEl, deletedPersonId)
        focusBack(
            newSectionEl.querySelector(`[${Const.attributes.faceRow}]`),
            byPointer,
            { preventScroll: true },
        )
    }

    function reloadSection(message) {
        showErrorSnackBar(message)
        selectedFaceId = null
        corrections.selectionChanged()
        reload()
    }

    function reload() {
        isContentDue = true
        return reloadLines()
    }

    function reloadLines() {
        loadedAssetId = null
        return loadIfWanted()
    }

    function cancelChange({ faceId, byPointer }) {
        if (selectedFaceId === faceId) {
            selectFace(faceId)
        }
        focusBack(
            rowOf(faceId)?.querySelector(`[${Const.attributes.faceRow}]`),
            byPointer,
            { preventScroll: true },
        )
    }

    function noteViewedPerson(newSectionEl, deletedPersonId) {
        const personId =
            mergedInto ??
            Alpine.store(Const.state.searchParams).viewedPersonId()
        if (!personId) {
            leaving = null
            return
        }

        const deleted = leaving?.deleted || deletedPersonId === personId
        const hasFace = newSectionEl.querySelector(
            `[${Const.attributes.faceId}][${Const.attributes.personId}="${CSS.escape(personId)}"]`,
        )

        leaving =
            deleted || !hasFace
                ? { assetId: subject.assetId, personId, deleted }
                : null
    }

    function flushLeaving({ closing = false } = {}) {
        const left = leaving
        const destinationId = closing ? mergedInto : null
        const namedInTitle = closing && hasStaleChip
        leaving = null
        if (closing) {
            mergedInto = null
            hasStaleChip = false
        }

        if (left) {
            removeAssetsFromGrid([left.assetId])
        }

        const searchParams = Alpine.store(Const.state.searchParams)
        if (left?.deleted) {
            mergedInto = null
            searchParams.replaceId(
                "personId",
                searchParams.viewedPersonId(),
                null,
            )
            runSearch()
        } else if (destinationId) {
            searchParams.replaceId(
                "personId",
                searchParams.viewedPersonId(),
                destinationId,
            )
            runSearch()
        } else if (namedInTitle) {
            runSearch()
        } else if (left && !mergedInto) {
            reloadPersonTitle(context.getRepoId(), left.personId)
        }
    }

    function applyOpenState() {
        viewEl()?.toggleAttribute(
            Const.attributes.detailPanelOpen,
            state.panelOpen,
        )
        syncToggleButtons()
    }

    function syncToggleButtons() {
        const isOlderVersion = Boolean(subject?.isOlderVersion)
        const pressed = {
            [Const.attributes.detailPanelToggle]: state.panelOpen,
            [Const.attributes.faceHighlightsToggle]:
                state.highlightsOn && !isOlderVersion,
        }
        for (const [attribute, value] of Object.entries(pressed)) {
            document
                .querySelectorAll(`[${attribute}]`)
                .forEach((buttonEl) =>
                    buttonEl.setAttribute("aria-pressed", String(value)),
                )
        }
        document
            .querySelectorAll(`[${Const.attributes.faceHighlightsToggle}]`)
            .forEach((buttonEl) => {
                buttonEl.setAttribute("aria-disabled", String(isOlderVersion))
                buttonEl.title = isOlderVersion
                    ? HIGHLIGHTS_REFUSAL
                    : `Face highlights (${shortcutText(Shortcut.faceHighlights)})`
            })
    }

    function writeDimensions() {
        const dimensionsEl = contentEl()?.querySelector(
            `[${Const.attributes.detailDimensions}]`,
        )
        if (dimensionsEl && shownSize) {
            const edited = shownEdit
                ? ` · edited ${shownEdit.width} × ${shownEdit.height}`
                : ""
            dimensionsEl.textContent = `${shownSize.width} × ${shownSize.height} px${edited}`
        }
    }

    function rowEls() {
        return [
            ...(contentEl()?.querySelectorAll(
                `#${PEOPLE_ID} [${Const.attributes.faceId}]`,
            ) ?? []),
        ]
    }

    function rowOf(faceId) {
        return rowEls().find(
            (rowEl) => rowEl.getAttribute(Const.attributes.faceId) === faceId,
        )
    }

    function faces() {
        return rowEls().map((rowEl) => {
            const [x, y, width, height] = rowEl.dataset.faceBox
                .split(",")
                .map(Number)
            const frameTime = rowEl.dataset.frameTimeMs
            return {
                faceId: rowEl.getAttribute(Const.attributes.faceId),
                name: rowEl.dataset.personName,
                hidden: rowEl.dataset.personHidden === "true",
                box: { x, y, width, height },
                frameTimeMs: frameTime === undefined ? null : Number(frameTime),
            }
        })
    }

    function paintRows() {
        rowEls().forEach((rowEl) =>
            rowEl
                .querySelector(`[${Const.attributes.faceRow}]`)
                ?.setAttribute(
                    "aria-pressed",
                    String(
                        rowEl.getAttribute(Const.attributes.faceId) ===
                            selectedFaceId,
                    ),
                ),
        )
    }

    function isOnShownFrame(face, videoEl) {
        if (!videoEl) {
            return true
        }
        return (
            videoEl.paused &&
            face.frameTimeMs !== null &&
            Math.abs(videoEl.currentTime * 1000 - face.frameTimeMs) <=
                FRAME_TIME_TOLERANCE_MS
        )
    }

    function drawHighlights() {
        if (
            !shownSize ||
            !highlightsShown ||
            isContentDue ||
            subject?.isOlderVersion
        ) {
            highlights.clear()
            return
        }

        const videoEl = shownVideoEl()
        highlights.show({
            faces: faces()
                .filter(
                    (face) =>
                        (state.highlightsOn ||
                            face.faceId === selectedFaceId) &&
                        isOnShownFrame(face, videoEl),
                )
                .map((face) => ({ ...face, box: shownBoxOf(face.box) }))
                .filter((face) => face.box !== null),
            selectedFaceId,
        })
    }

    function shownBoxOf(box) {
        if (shownEdit) {
            return mapBox(
                box,
                shownEdit.recipe,
                shownSize.width,
                shownSize.height,
            )
        }
        return {
            x: box.x / shownSize.width,
            y: box.y / shownSize.height,
            width: box.width / shownSize.width,
            height: box.height / shownSize.height,
        }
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
                vertical
                    ? "--detail-panel-min-height"
                    : "--detail-panel-min-width",
            ),
            content:
                token(
                    vertical
                        ? "--detail-stage-min-height"
                        : "--detail-stage-min-width",
                ) +
                sizeOf("editPanel") +
                sizeOf("editPanelDivider"),
        }
    }

    function rememberedState() {
        const saved = readStoredObject(Const.localStore.assetDetailView)

        return {
            panelOpen: saved.panelOpen === true,
            highlightsOn: saved.highlightsOn === true,
            allDetails: saved.allDetails === true,
        }
    }

    function remember(fields) {
        writeStoredFields(Const.localStore.assetDetailView, fields)
    }

    return {
        start,
        attach,
        showAsset,
        reload,
        reloadLines,
        setShownSize,
        toggle,
        toggleHighlights,
        beforeLeave: editing.beforeLeave,
        hasUnsaved: editing.hasUnsaved,
        addForm: editing.addForm,
        saveForm: editing.saveForm,
        dockSide: () => dock.side(),
        isOpen: () => state.panelOpen,
        onLayoutChange: (listener) => layoutListeners.add(listener),
        onLoaded: (listener) => loadedListeners.add(listener),
        onLinesRead: (listener) => lineListeners.add(listener),
        layOut: () => dock.layOut(),
    }
}
