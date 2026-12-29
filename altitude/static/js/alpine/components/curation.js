import { Alpine } from "../../lib/alpine.esm.min.js"
import { reportRestore } from "../../assets/asset-actions.js"
import { keysOf } from "../../common/shortcut-keys.js"
import { pressedShortcut, Shortcut } from "../../common/shortcuts.js"
import { attachLoupe } from "../../common/loupe.js"
import { createRepeatedClickGuard } from "./curation-input.js"
import { createReadAhead, stopImages } from "./curation-read-ahead.js"
import {
    keepMarkOf,
    resolveLabelOf,
    stackLabelOf,
    stageOf,
    viewAfterUndo,
} from "./curation-stage.js"
import { hasChanged, isOutcomeUnknown } from "./curation-writes.js"
import { clippingMask, readClipping } from "../../common/clipping.js"
import {
    channelPaths,
    HISTOGRAM_CHANNELS,
    NO_PATHS,
    onSharedScale,
    percentLabel,
} from "../../common/histogram.js"
import {
    closeModal,
    getActiveModalHost,
    ModalHost,
} from "../../common/modal.js"
import {
    showErrorSnackBar,
    showInfoSnackBar,
    showSuccessSnackBar,
} from "../../common/snackbar.js"
import { isTextEditingTarget } from "../../common/text-editing.js"
import { Const } from "../../constants.js"
import { context } from "../../context.js"
import { getHttpErrorMessage, http } from "../../http/client.js"

const Phase = {
    loading: "loading",
    set: "set",
    tooFew: "tooFew",
    unread: "unread",
}

const ZOOMED_BOX_SHARE = 0.5

const LOUPE_LEVELS = [0.5, 1, 1.5, 2, 2.5, 3, 3.5, 4]

const PINNED_IMAGE_ID = "curationStagePinned"
const FOCUSED_IMAGE_ID = "curationStageFocused"
const PINNED_LOUPE_ID = "curationLoupePinned"
const FOCUSED_LOUPE_ID = "curationLoupeFocused"
const HISTOGRAM_IDS = ["curationHistogramPinned", "curationHistogramFocused"]
const PINNED_CLIPPING_ID = "curationClippingPinned"
const FOCUSED_CLIPPING_ID = "curationClippingFocused"

const CLIPPING_ID_OF = {
    [PINNED_IMAGE_ID]: PINNED_CLIPPING_ID,
    [FOCUSED_IMAGE_ID]: FOCUSED_CLIPPING_ID,
}

const BUSY_SPINNER_DELAY_MS = 1000

const KEY_HINTS_BESIDE_MIN_REM = 76

const CURATION_SHORTCUTS = [
    Shortcut.keepLeft,
    Shortcut.keepRight,
    Shortcut.recycleLeft,
    Shortcut.recycleRight,
    Shortcut.pin,
    Shortcut.resolve,
    Shortcut.keepAll,
    Shortcut.stackSet,
    Shortcut.recycleBundle,
    Shortcut.histogram,
    Shortcut.loupeUp,
    Shortcut.loupeDown,
    Shortcut.curationUndo,
    Shortcut.nextSequence,
    Shortcut.previousSequence,
    Shortcut.sequenceRail,
]

const CLIPPING_READS_KEPT = 4

let requestedEntry = {}

export function requestCuration(entry) {
    requestedEntry = entry
}

function repoPath(prefix, rest) {
    return `/${prefix}/r/${context.getRepoId()}${rest}`
}

function reportUndone(answer) {
    if (answer.restored.length > 0 || answer.duplicates.length > 0) {
        reportRestore(answer)
    }
}

function offerUndo(undoEntry) {
    showSuccessSnackBar(undoEntry.report, {
        label: "Undo",
        run: () => undoFromResults(undoEntry),
    })
}

async function undoFromResults(undoEntry) {
    try {
        const response = await http.post(
            repoPath("api/curation", "/reopen"),
            { undo: undoEntry.undo },
            { timeout: Const.http.requestTimeoutMs },
        )
        reportUndone(response.data)
    } catch (error) {
        showErrorSnackBar(`Error in Curation: ${getHttpErrorMessage(error)}`)
        if (error.response?.status !== 400) {
            offerUndo(undoEntry)
        }
        if (!isOutcomeUnknown(error)) {
            return
        }
    }
    document.body.dispatchEvent(
        new CustomEvent(Const.events.curationWriteSettled),
    )
}

function dropRestOfDoubleClick() {
    const drop = (event) => {
        if (event.detail > 1) {
            event.preventDefault()
            event.stopPropagation()
        } else {
            document.removeEventListener("click", drop, true)
        }
    }
    document.addEventListener("click", drop, true)
}

function framesText(count) {
    return count === 1 ? "1 frame" : `${count} frames`
}

async function readQueueRows() {
    const response = await http.get(repoPath("htmx/curation", "/queue"), {
        responseType: "text",
        timeout: Const.http.requestTimeoutMs,
    })
    return response.data
}

async function readSequenceSet(sequenceId, signal = undefined) {
    const response = await http.get(
        repoPath(
            "htmx/curation",
            `/sequence/${encodeURIComponent(sequenceId)}`,
        ),
        { responseType: "text", signal, timeout: Const.http.requestTimeoutMs },
    )
    return response.status === 204 ? null : response.data
}

async function readSelectionSet(assetIds) {
    const response = await http.post(
        repoPath("htmx/curation", "/selection"),
        { assetIds: assetIds.join(",") },
        { responseType: "text", timeout: Const.http.requestTimeoutMs },
    )
    return response.data
}

function preloadImage(url) {
    const image = new Image()
    image.src = url
    return image
}

function preloadOpeningFrames(html) {
    const setEl = new DOMParser()
        .parseFromString(html, "text/html")
        .querySelector(`[${Const.attributes.openingFocusedId}]`)

    return [setEl?.dataset.openingPinnedId, setEl?.dataset.openingFocusedId]
        .filter(Boolean)
        .map((frameId) =>
            setEl.querySelector(
                `[${Const.attributes.frameId}="${CSS.escape(frameId)}"]`,
            ),
        )
        .map((frameEl) => preloadImage(frameEl.dataset.imageUrl))
}

const PRELOADED_SET_LIFETIME_MS = 60_000

function zoomTransform(imageEl, box) {
    const paneWidth = imageEl.clientWidth
    const paneHeight = imageEl.clientHeight
    const { naturalWidth, naturalHeight } = imageEl
    const fit = Math.min(paneWidth / naturalWidth, paneHeight / naturalHeight)
    const scale = Math.max(
        1,
        ZOOMED_BOX_SHARE *
            Math.min(
                paneWidth / (box.width * fit),
                paneHeight / (box.height * fit),
            ),
    )
    const boxCenterX =
        (paneWidth - naturalWidth * fit) / 2 + (box.x + box.width / 2) * fit
    const boxCenterY =
        (paneHeight - naturalHeight * fit) / 2 + (box.y + box.height / 2) * fit
    const left = paneWidth / 2 - scale * boxCenterX
    const top = paneHeight / 2 - scale * boxCenterY

    return `translate(${left}px, ${top}px) scale(${scale})`
}

function validLoupeLevel(level) {
    return LOUPE_LEVELS.includes(level) ? level : LOUPE_LEVELS[0]
}

function rememberedLoupeLevel() {
    try {
        return validLoupeLevel(
            Number(localStorage.getItem(Const.localStore.loupeLevel)),
        )
    } catch {
        return LOUPE_LEVELS[0]
    }
}

function rememberedDetailKinds() {
    try {
        const kinds = JSON.parse(
            localStorage.getItem(Const.localStore.curationDetails),
        )
        return Array.isArray(kinds) ? kinds : []
    } catch {
        return []
    }
}

function saveDetailKinds(kinds) {
    try {
        localStorage.setItem(
            Const.localStore.curationDetails,
            JSON.stringify(kinds),
        )
    } catch {
        // Storage blocked or full: the choice lasts until Curation closes
    }
}

function saveLoupeLevel(level) {
    try {
        localStorage.setItem(Const.localStore.loupeLevel, String(level))
    } catch {
        // Storage blocked or full: the level lasts until Curation closes
    }
}

function rememberedHistogramShown() {
    try {
        return (
            localStorage.getItem(Const.localStore.curationHistogram) !== "false"
        )
    } catch {
        return true
    }
}

function saveHistogramShown(shown) {
    try {
        localStorage.setItem(Const.localStore.curationHistogram, String(shown))
    } catch {
        // Storage blocked or full: the choice lasts until Curation closes
    }
}

function rememberedSequenceRailShown() {
    try {
        return (
            localStorage.getItem(Const.localStore.curationSequenceRail) !==
            "false"
        )
    } catch {
        return true
    }
}

function saveSequenceRailShown(shown) {
    try {
        localStorage.setItem(
            Const.localStore.curationSequenceRail,
            String(shown),
        )
    } catch {
        // Storage blocked or full: the choice lasts until Curation closes
    }
}

function histogramPaths(base64, peak, peaks) {
    const bytes = onSharedScale(
        Uint8Array.from(atob(base64), (char) => char.charCodeAt(0)),
        peak,
        peaks,
    )
    const binCount = bytes.length / HISTOGRAM_CHANNELS.length
    return channelPaths(
        Object.fromEntries(
            HISTOGRAM_CHANNELS.map((channel, index) => [
                channel,
                bytes.subarray(index * binCount, (index + 1) * binCount),
            ]),
        ),
    )
}

function clippingColors(canvasEl) {
    const style = getComputedStyle(canvasEl)
    return { blownColor: style.color, crushedColor: style.borderColor }
}

function replaceSetHost(hostEl, html = "") {
    // Alpine's own observer destroys removed trees in a later microtask, so the
    // old fragment's effects would still run on the new set's state
    for (const childEl of [...hostEl.children]) {
        Alpine.destroyTree(childEl)
    }
    hostEl.innerHTML = html
}

function fitKeyHints(headerEl, hintsEl) {
    const rem = parseFloat(getComputedStyle(document.documentElement).fontSize)

    hintsEl.classList.remove("own-row")
    hintsEl.classList.toggle(
        "own-row",
        headerEl.clientWidth < KEY_HINTS_BESIDE_MIN_REM * rem ||
            hintsEl.scrollWidth > hintsEl.clientWidth,
    )
}

function faceBoxOf(personId, frameId) {
    const cropEl = document.querySelector(
        `#curationFaces [${Const.attributes.personId}="${CSS.escape(personId)}"][${Const.attributes.columnFrameId}="${CSS.escape(frameId)}"]`,
    )
    if (!cropEl) {
        return null
    }

    const [x, y, width, height] = cropEl.dataset.faceBox.split(",").map(Number)
    return { x, y, width, height }
}

export function curation() {
    let onKeydown = null
    let stageObserver = null
    let headerObserver = null
    const dropsRepeatedClick = createRepeatedClickGuard()
    let loupe = null
    let isBusy = false
    let isClosed = false
    let isOutcomeUnknownSoFar = false
    let hasStacked = false
    let canStack = false
    let isWriteOutAtClose = false
    let busySpinnerTimer = null
    let retryRead = null
    const neighbourPreloads = new Map()
    let measurement = null
    let clippingReads = new Map()
    const histogramPathsOf = new Map()
    const drawnSrcs = new Map()
    let onQueueClick = null
    let onQueueFocus = null
    let railFocusId = null
    const rememberedViews = new Map()
    let moveToken = 0
    let moveAbort = null
    let movesInFlight = 0
    let lastDirection = 1
    const readAhead = createReadAhead({
        read: (sequenceId) => readSequenceSet(sequenceId),
        preload: preloadOpeningFrames,
        lifetimeMs: PRELOADED_SET_LIFETIME_MS,
    })
    let shownLoads = []
    const recycledIds = new Set()
    const clearedSequenceIds = new Set()

    function preloadOnly(urls, keepUrls = []) {
        for (const [url, image] of neighbourPreloads) {
            if (!urls.includes(url) && !keepUrls.includes(url)) {
                image.src = ""
                neighbourPreloads.delete(url)
            }
        }
        for (const url of urls) {
            if (!neighbourPreloads.has(url)) {
                neighbourPreloads.set(url, preloadImage(url))
            }
        }
    }

    function holdShownLoads(images) {
        stopImages(shownLoads)
        shownLoads = images
    }

    function detachLoupe() {
        loupe?.detach()
        loupe = null
    }

    function announceClosed() {
        document.body.dispatchEvent(
            new CustomEvent(Const.events.curationClosed, {
                detail: {
                    recycledIds: [...recycledIds],
                    clearedSequenceIds: [...clearedSequenceIds],
                    searchesAgain: isOutcomeUnknownSoFar || hasStacked,
                },
            }),
        )
    }

    function announceChanged() {
        document.body.dispatchEvent(
            new CustomEvent(Const.events.curationChanged),
        )
    }

    return {
        phase: Phase.loading,

        frames: [],
        bundleOf: {},
        focusedId: null,
        pinnedId: null,
        pickIds: [],
        zoomPersonId: null,
        detailKinds: rememberedDetailKinds(),
        loupeLevel: rememberedLoupeLevel(),
        settledSrcs: {},
        unreadableSrcs: {},
        clippingBlink: false,
        showsHistogram: rememberedHistogramShown(),
        showsSequenceRail: rememberedSequenceRailShown(),
        writing: false,
        showsBusySpinner: false,

        queueIds: [],
        position: 0,
        sequenceId: null,
        selectionIds: null,
        doneIds: new Set(),
        shownSequenceId: null,

        undoEntry: null,

        init() {
            const entry = requestedEntry
            requestedEntry = {}

            onKeydown = (event) => this.handleKey(event)
            document.addEventListener("keydown", onKeydown)
            stageObserver = new ResizeObserver(() => this.applyZoom())

            const hintsEl = document.getElementById("curationKeyHints")
            const headerEl = hintsEl.parentElement
            headerObserver = new ResizeObserver(() =>
                fitKeyHints(headerEl, hintsEl),
            )
            // `fitKeyHints` resizes the header and the hints; observing either
            // would set the observer off again
            for (const el of [this.$root, ...headerEl.children]) {
                if (el !== hintsEl) {
                    headerObserver.observe(el)
                }
            }

            this.$watch("$store.modal.activeHost", (host) => {
                if (host !== ModalHost.curation) {
                    this.onClosed()
                }
            })
            this.$watch("position", () => this.paintRail())
            onQueueClick = (event) => this.onQueueRowClick(event)
            onQueueFocus = (event) => {
                const rowEl = event.target.closest?.(
                    `[${Const.attributes.railSequenceId}]`,
                )
                if (rowEl) {
                    railFocusId = rowEl.dataset.railSequenceId
                    this.paintRailTabStop()
                }
            }
            document
                .getElementById("curationQueueHost")
                .addEventListener("focusin", onQueueFocus)
            document
                .getElementById("curationQueueHost")
                .addEventListener("click", onQueueClick)

            Alpine.store(Const.state.sequencesToCurate).refresh()

            if (entry.assetIds) {
                this.selectionIds = entry.assetIds
            } else if (entry.sequenceId) {
                this.sequenceId = entry.sequenceId
            }

            if (this.isQueue) {
                this.startQueue()
            } else {
                this.exclusively(() => this.openSet())
            }
        },

        destroy() {
            document.removeEventListener("keydown", onKeydown)
            document
                .getElementById("curationQueueHost")
                ?.removeEventListener("click", onQueueClick)
            document
                .getElementById("curationQueueHost")
                ?.removeEventListener("focusin", onQueueFocus)
            stageObserver.disconnect()
            headerObserver.disconnect()
            detachLoupe()
        },

        get isQueue() {
            return !this.sequenceId && !this.selectionIds
        },

        get showsSet() {
            return this.phase === Phase.set
        },

        get showsTooFew() {
            return this.phase === Phase.tooFew
        },

        get showsUnread() {
            return this.phase === Phase.unread
        },

        get showsHeaderUndo() {
            return this.undoEntry !== null && !this.showsUnread
        },

        get hasPreviousSequence() {
            return this.isQueue && this.openRowFrom(this.position - 1, -1) >= 0
        },

        get hasNextSequence() {
            return this.isQueue && this.openRowFrom(this.position + 1, 1) >= 0
        },

        get railPosition() {
            const count = this.queueIds.length
            return count === 0 ? "" : `${this.position + 1} of ${count}`
        },

        get showsPinnedPane() {
            return this.pinnedId !== null && this.pinnedId !== this.focusedId
        },

        get leftFrameId() {
            return this.showsPinnedPane ? this.pinnedId : this.focusedId
        },

        get rightFrameId() {
            return this.showsPinnedPane ? this.focusedId : null
        },

        get keepIds() {
            if (this.pickIds.length > 0) {
                return this.pickIds
            }
            return this.showsPinnedPane ? [] : [this.focusedId].filter(Boolean)
        },

        get stageFrames() {
            return { leftId: this.leftFrameId, rightId: this.rightFrameId }
        },

        get resolveLabel() {
            return resolveLabelOf(
                this.keepIds,
                this.frames.length,
                this.stageFrames,
            )
        },

        get stackLabel() {
            return stackLabelOf(this.focusedId, this.stageFrames)
        },

        get keepMark() {
            return keepMarkOf(this.pickIds.length)
        },

        get hasFrameInAlbumOrLocation() {
            return this.frames.some((frame) => frame.inAlbumOrLocation)
        },

        get recycledInAlbumOrLocationNote() {
            if (this.keepIds.length === 0) {
                return ""
            }

            const count = this.frames.filter(
                (frame) =>
                    frame.inAlbumOrLocation && !this.keepIds.includes(frame.id),
            ).length

            if (count === 0) {
                return ""
            }
            return count === 1
                ? "1 frame marked for Trash belongs to an album or Location."
                : `${count} frames marked for Trash belong to an album or Location.`
        },

        imageUrlOf(frameId) {
            return this.frameOf(frameId)?.imageUrl ?? null
        },

        isPaneLoading(imageId, frameId) {
            return (
                frameId !== null &&
                this.settledSrcs[imageId] !== this.imageUrlOf(frameId)
            )
        },

        isImageUnreadable(imageId, frameId) {
            return (
                frameId !== null &&
                this.unreadableSrcs[imageId] === this.imageUrlOf(frameId)
            )
        },

        frameOf(frameId) {
            return this.frames.find((frame) => frame.id === frameId)
        },

        histogramOf(frameId) {
            const frame = this.frameOf(frameId)
            if (!frame?.histogram) {
                return NO_PATHS
            }
            const peaks = [this.leftFrameId, this.rightFrameId]
                .filter((id) => id && id !== frameId)
                .map((id) => this.frameOf(id)?.histogramPeak)
                .filter((peak) => peak > 0)
            const key = `${frameId} ${peaks.join(" ")}`
            if (!histogramPathsOf.has(key)) {
                histogramPathsOf.set(
                    key,
                    histogramPaths(frame.histogram, frame.histogramPeak, peaks),
                )
            }
            return histogramPathsOf.get(key)
        },

        crushedLabel(frameId) {
            return this.frameOf(frameId)?.crushed ?? ""
        },

        blownLabel(frameId) {
            return this.frameOf(frameId)?.blown ?? ""
        },

        showsClippingBlink(imageId, frameId) {
            return (
                this.clippingBlink &&
                !this.isPaneLoading(imageId, frameId) &&
                !this.isImageUnreadable(imageId, frameId)
            )
        },

        onImageSettled(event) {
            const imageEl = event.target
            // An event queued for the previous `src`; the new one fires its own
            if (!imageEl.complete) {
                return
            }
            const src = imageEl.getAttribute("src")
            this.settledSrcs[imageEl.id] = src
            if (imageEl.naturalWidth > 0 && imageEl.naturalHeight > 0) {
                delete this.unreadableSrcs[imageEl.id]
            } else {
                this.unreadableSrcs[imageEl.id] = src
            }
            this.applyZoom()
            this.$nextTick(() => loupe?.refresh())
            if (this.clippingBlink) {
                this.drawClipping(imageEl.id)
            }
        },

        clippingOf(imageEl) {
            const src = imageEl.currentSrc
            const reads = clippingReads
            let read = reads.get(src)
            if (read) {
                reads.delete(src)
                reads.set(src, read)
            } else {
                read = readClipping(imageEl, {
                    fitBox: measurement.fitBox,
                    clippedLevel: measurement.clippedLevel,
                    crushedLevel: measurement.crushedLevel,
                })
                reads.set(src, read)
                const pending = read
                read.then(
                    (result) => {
                        if (reads.get(src) === pending) {
                            reads.set(src, result)
                        }
                    },
                    () => {
                        if (reads.get(src) === pending) {
                            reads.delete(src)
                        }
                    },
                )
                while (reads.size > CLIPPING_READS_KEPT) {
                    reads.delete(reads.keys().next().value)
                }
            }
            return read
        },

        async drawClipping(imageId) {
            const canvasEl = document.getElementById(CLIPPING_ID_OF[imageId])
            const imageEl = document.getElementById(imageId)
            if (!canvasEl || !imageEl) {
                return
            }

            const src = imageEl.currentSrc
            if (drawnSrcs.get(canvasEl.id) === src) {
                return
            }
            canvasEl.width = 0
            canvasEl.height = 0
            drawnSrcs.delete(canvasEl.id)
            if (!(imageEl.naturalWidth > 0 && imageEl.naturalHeight > 0)) {
                return
            }

            const reads = clippingReads
            let read
            try {
                await this.$nextTick()
                read = await this.clippingOf(imageEl)
            } catch (error) {
                console.debug(
                    `Could not read the clipping of a Curation frame: ${error.message}`,
                )
                return
            }
            if (
                reads !== clippingReads ||
                imageEl.currentSrc !== src ||
                !this.clippingBlink ||
                drawnSrcs.get(canvasEl.id) === src
            ) {
                return
            }

            canvasEl.width = read.width
            canvasEl.height = read.height
            canvasEl
                .getContext("2d")
                .putImageData(
                    clippingMask(read, clippingColors(canvasEl)),
                    0,
                    0,
                )
            drawnSrcs.set(canvasEl.id, src)
        },

        toggleClippingBlink() {
            this.clippingBlink = !this.clippingBlink
            if (this.clippingBlink) {
                for (const imageId of [PINNED_IMAGE_ID, FOCUSED_IMAGE_ID]) {
                    this.drawClipping(imageId)
                }
            }
        },

        toggleHistogram() {
            if (!this.showsSet) {
                return
            }

            this.showsHistogram = !this.showsHistogram
            saveHistogramShown(this.showsHistogram)
            if (!this.showsHistogram) {
                this.clippingBlink = false
                if (HISTOGRAM_IDS.includes(document.activeElement?.id)) {
                    document.getElementById("curation").focus()
                }
            }
        },

        fileNameOf(frameId) {
            return this.frameOf(frameId)?.fileName
        },

        problemsOf(frameId) {
            return this.frameOf(frameId)?.problems ?? []
        },

        isPick(frameId) {
            return this.pickIds.includes(frameId)
        },

        bundleHoldsPick(kind) {
            return this.pickIds.some((id) => this.bundleOf[id] === kind)
        },

        showsDetails(kind) {
            return this.detailKinds.includes(kind)
        },

        columnClasses(frameId) {
            return {
                focused: this.focusedId === frameId,
                pinned: this.pinnedId === frameId,
            }
        },

        keepLabel(frameId) {
            if (!this.showsPinnedPane) {
                return "Keep"
            }
            return frameId === this.leftFrameId ? "Keep Left" : "Keep Right"
        },

        focusFrame(frameId) {
            this.focusedId = frameId
            this.preloadNeighbours()

            for (const selector of [
                `#curationRail [${Const.attributes.frameId}="${CSS.escape(frameId)}"]`,
                `#curationFaces [${Const.attributes.columnFrameId}="${CSS.escape(frameId)}"]`,
            ]) {
                document
                    .querySelector(selector)
                    ?.scrollIntoView({ block: "nearest", inline: "nearest" })
            }
        },

        neighbourOf(step, exceptId = null) {
            const from = this.frames.findIndex(
                (frame) => frame.id === this.focusedId,
            )
            for (
                let index = from + step;
                from >= 0 && index >= 0 && index < this.frames.length;
                index += step
            ) {
                const frameId = this.frames[index].id
                if (frameId !== exceptId) {
                    return frameId
                }
            }
            return null
        },

        moveFocus(step) {
            const frameId = this.neighbourOf(step)
            if (frameId) {
                this.focusFrame(frameId)
            }
        },

        preloadNeighbours() {
            preloadOnly(
                [this.neighbourOf(-1), this.neighbourOf(1)]
                    .filter(Boolean)
                    .map((frameId) => this.imageUrlOf(frameId)),
                [this.imageUrlOf(this.focusedId)],
            )
        },

        pinFocused() {
            if (!this.focusedId || this.focusedId === this.pinnedId) {
                return
            }

            this.pinnedId = this.focusedId
            const nextId = this.neighbourOf(1) ?? this.neighbourOf(-1)
            if (nextId) {
                this.focusFrame(nextId)
            }
        },

        togglePick(frameId) {
            this.pickIds = this.isPick(frameId)
                ? this.pickIds.filter((id) => id !== frameId)
                : [...this.pickIds, frameId]
        },

        toggleDetails(kind) {
            this.detailKinds = this.showsDetails(kind)
                ? this.detailKinds.filter((shown) => shown !== kind)
                : [...this.detailKinds, kind]
            saveDetailKinds(this.detailKinds)
        },

        zoomToPerson(personId) {
            this.zoomPersonId = this.zoomPersonId === personId ? null : personId
            this.applyZoom()
        },

        applyZoom() {
            const panes = [
                [PINNED_IMAGE_ID, this.pinnedId],
                [FOCUSED_IMAGE_ID, this.focusedId],
            ]
            for (const [imageId, frameId] of panes) {
                const imageEl = document.getElementById(imageId)
                if (!imageEl) {
                    continue
                }

                const box =
                    this.zoomPersonId &&
                    frameId &&
                    faceBoxOf(this.zoomPersonId, frameId)
                const transform =
                    box && imageEl.naturalWidth && imageEl.clientWidth
                        ? zoomTransform(imageEl, box)
                        : ""
                imageEl.style.transform = transform
                const canvasEl = document.getElementById(
                    CLIPPING_ID_OF[imageId],
                )
                if (canvasEl) {
                    canvasEl.style.transform = transform
                }
            }
            loupe?.refresh()
        },

        currentView() {
            return {
                pinnedId: this.pinnedId,
                focusedId: this.focusedId,
                pickIds: this.pickIds,
                zoomPersonId: this.zoomPersonId,
            }
        },

        viewWithout(frameId) {
            const view = this.currentView()
            const { pinnedId, focusedId } = view
            if (frameId !== pinnedId && frameId !== focusedId) {
                return view
            }

            const nextId =
                this.neighbourOf(1, pinnedId) ?? this.neighbourOf(-1, pinnedId)
            let leftId = null
            if (this.showsPinnedPane) {
                leftId = frameId === pinnedId ? focusedId : pinnedId
            }
            const newPinnedId =
                leftId ?? (frameId === pinnedId ? nextId : pinnedId)

            return {
                ...view,
                pinnedId: newPinnedId ?? undefined,
                focusedId: nextId ?? leftId ?? undefined,
            }
        },

        showSet(html, { view = null, loads = [] } = {}) {
            if (isClosed) {
                stopImages(loads)
                return
            }
            holdShownLoads(loads)

            const hostEl = document.getElementById("curationSet")
            replaceSetHost(hostEl, html)
            const setEl = hostEl.querySelector(
                `[${Const.attributes.openingFocusedId}]`,
            )
            if (!setEl) {
                this.endTooFew()
                return
            }

            const frames = [
                ...hostEl.querySelectorAll(`[${Const.attributes.frameId}]`),
            ].map((frameEl) => ({
                id: frameEl.dataset.frameId,
                fileName: frameEl.dataset.fileName,
                imageUrl: frameEl.dataset.imageUrl,
                bundleKind: frameEl.dataset.bundleKind ?? null,
                inAlbumOrLocation: frameEl.dataset.inAlbumOrLocation === "true",
                problems: frameEl.dataset.problems?.split(",") ?? [],
                histogram: frameEl.dataset.histogram ?? null,
                histogramPeak: Number(frameEl.dataset.histogramPeak) || null,
                crushed: percentLabel(frameEl.dataset.crushedShadows),
                blown: percentLabel(frameEl.dataset.clippedHighlights),
            }))
            const isInSet = (frameId) =>
                frames.some((frame) => frame.id === frameId)

            canStack = "canStack" in setEl.dataset
            this.frames = frames
            this.bundleOf = Object.fromEntries(
                frames.map((frame) => [frame.id, frame.bundleKind]),
            )
            const { pinnedId, focusedId } = stageOf({
                view,
                openingPinnedId: setEl.dataset.openingPinnedId ?? null,
                openingFocusedId: setEl.dataset.openingFocusedId ?? null,
                isInSet,
            })
            this.pinnedId = pinnedId
            this.focusedId = focusedId
            this.pickIds = view ? view.pickIds.filter(isInSet) : []
            this.zoomPersonId = view?.zoomPersonId ?? null
            this.settledSrcs = {}
            this.unreadableSrcs = {}
            clippingReads = new Map()
            histogramPathsOf.clear()
            drawnSrcs.clear()
            measurement = {
                clippedLevel: Number(setEl.dataset.clippedLevel),
                crushedLevel: Number(setEl.dataset.crushedLevel),
                fitBox: Number(setEl.dataset.measurementBox),
            }

            this.phase = Phase.set
            this.paintQueueRow(this.shownSequenceId, setEl)
            this.watchStage()
            this.keepFocusInside()
            this.preloadNeighbours()
        },

        paintQueueRow(sequenceId, setEl) {
            if (!sequenceId) {
                return
            }
            const rowEl = document.querySelector(
                `#curationQueueHost [${Const.attributes.railSequenceId}="${CSS.escape(sequenceId)}"]`,
            )
            const frames = Number(setEl.dataset.sequenceFrames)
            const framesEl = rowEl?.querySelector(".frames")
            if (framesEl && frames > 0) {
                framesEl.textContent = framesText(frames)
            }
            const coverEl = rowEl?.querySelector("img")
            const coverSrc = setEl.dataset.coverSrc
            if (
                coverEl &&
                coverSrc &&
                coverEl.getAttribute("src") !== coverSrc
            ) {
                coverEl.setAttribute("src", coverSrc)
            }
        },

        watchStage() {
            stageObserver.disconnect()
            detachLoupe()

            const panes = []
            for (const [imageId, lensId] of [
                [PINNED_IMAGE_ID, PINNED_LOUPE_ID],
                [FOCUSED_IMAGE_ID, FOCUSED_LOUPE_ID],
            ]) {
                const imageEl = document.getElementById(imageId)
                const lensEl = document.getElementById(lensId)
                if (imageEl) {
                    stageObserver.observe(imageEl)
                }
                if (imageEl && lensEl) {
                    panes.push({
                        paneEl: lensEl.parentElement,
                        imageEl,
                        lensEl,
                    })
                }
            }
            loupe = attachLoupe({
                panes,
                levels: LOUPE_LEVELS,
                readLevel: () => this.loupeLevel,
                saveLevel: (level) => {
                    this.loupeLevel = level
                    saveLoupeLevel(level)
                },
            })
        },

        keepFocusInside() {
            const shellEl = document.getElementById("curation")
            const focusedEl = document.activeElement
            if (!shellEl.contains(focusedEl) || focusedEl.disabled) {
                shellEl.focus()
            }
        },

        refocusAfterPointer(event) {
            if (event.detail > 0) {
                document.getElementById("curation").focus()
            }
        },

        dropRepeatedClick(event) {
            const target = event.target
            if (
                dropsRepeatedClick({
                    detail: event.detail,
                    onWrite: Boolean(
                        target.closest?.(`[${Const.attributes.clickOnce}]`),
                    ),
                    onButton: Boolean(target.closest?.("button")),
                })
            ) {
                event.preventDefault()
                event.stopPropagation()
            }
        },

        showNoSet(phase) {
            if (isClosed) {
                return
            }

            replaceSetHost(document.getElementById("curationSet"))
            stageObserver.disconnect()
            detachLoupe()
            preloadOnly([])
            holdShownLoads([])
            clippingReads = new Map()
            histogramPathsOf.clear()
            drawnSrcs.clear()
            this.frames = []
            this.bundleOf = {}
            this.focusedId = null
            this.pinnedId = null
            this.pickIds = []
            this.shownSequenceId = null
            this.phase = phase
            this.keepFocusInside()
        },

        openSet(options) {
            return this.reading(() => this.readSet(options))
        },

        async reading(read) {
            try {
                await read()
            } catch (error) {
                if (isClosed) {
                    return
                }

                showErrorSnackBar(
                    `Error in Curation: ${getHttpErrorMessage(error)}`,
                )
                retryRead = () => this.reading(read)
                this.showNoSet(Phase.unread)
            }
        },

        tryAgain() {
            return this.exclusively(retryRead)
        },

        async readSet(options) {
            if (this.selectionIds) {
                this.showSet(await readSelectionSet(this.selectionIds), options)
                return
            }

            if (this.sequenceId) {
                const html = await readSequenceSet(this.sequenceId)
                if (html) {
                    this.shownSequenceId = this.sequenceId
                    this.showSet(html, options)
                } else {
                    this.endTooFew()
                }
                return
            }

            await this.readQueueFrom(this.openRowFrom(this.position, 1), 1, {
                wrap: true,
                options,
                ...this.nextMoveToken(),
            })
        },

        nextMoveToken() {
            moveAbort?.abort()
            moveAbort = new AbortController()
            return { token: ++moveToken, signal: moveAbort.signal }
        },

        rememberShownView() {
            if (
                this.showsSet &&
                this.shownSequenceId &&
                !this.doneIds.has(this.shownSequenceId)
            ) {
                rememberedViews.set(this.shownSequenceId, this.currentView())
            }
        },

        openRowFrom(index, step) {
            for (; index >= 0 && index < this.queueIds.length; index += step) {
                if (!this.doneIds.has(this.queueIds[index])) {
                    return index
                }
            }
            return -1
        },

        async readQueueFrom(
            startIndex,
            step,
            { wrap, options, token, signal, fromIndex },
        ) {
            const openedId = this.queueIds[startIndex]
            let index = startIndex
            let wrapped = false

            while (!isClosed) {
                if (index < 0) {
                    if (!wrap || wrapped) {
                        break
                    }
                    wrapped = true
                    index = this.openRowFrom(0, 1)
                    continue
                }

                const sequenceId = this.queueIds[index]
                this.position = index
                const taken = await readAhead.take(sequenceId, signal)
                const html = taken
                    ? taken.html
                    : await readSequenceSet(sequenceId, signal)
                if (token !== moveToken || isClosed) {
                    stopImages(taken?.images ?? [])
                    return
                }

                if (html) {
                    const view =
                        (sequenceId === openedId ? options?.view : undefined) ??
                        rememberedViews.get(sequenceId) ??
                        null
                    if (sequenceId !== this.shownSequenceId) {
                        this.rememberShownView()
                    }
                    this.shownSequenceId = sequenceId
                    this.showSet(html, { view, loads: taken?.images })
                    lastDirection = step
                    this.preloadNextSet()
                    return
                }
                this.markDone(sequenceId)
                index = this.openRowFrom(index + step, step)
            }

            if (isClosed) {
                return
            }
            if (wrap) {
                this.finish()
                return
            }
            const shownIndex = this.queueIds.indexOf(this.shownSequenceId)
            if (shownIndex >= 0) {
                this.position = shownIndex
                this.keepFocusInside()
                return
            }
            await this.readQueueFrom(this.openRowFrom(fromIndex, 1), 1, {
                wrap: true,
                token,
                signal,
            })
        },

        markDone(sequenceId) {
            this.doneIds.add(sequenceId)
            rememberedViews.delete(sequenceId)
            this.paintRail()
        },

        move(index, step) {
            if (index < 0 || isBusy || isClosed || !this.isQueue) {
                return
            }

            this.rememberShownView()
            movesInFlight++
            const fromIndex = this.position
            this.position = index
            return this.reading(async () => {
                const { token, signal } = this.nextMoveToken()
                try {
                    await this.readQueueFrom(index, step, {
                        wrap: false,
                        token,
                        signal,
                        fromIndex,
                    })
                } catch (error) {
                    if (token === moveToken) {
                        throw error
                    }
                }
            }).finally(() => {
                movesInFlight--
            })
        },

        moveNext() {
            return this.move(this.openRowFrom(this.position + 1, 1), 1)
        },

        movePrevious() {
            return this.move(this.openRowFrom(this.position - 1, -1), -1)
        },

        async preloadNextSet() {
            const nextId =
                this.queueIds[
                    this.openRowFrom(
                        this.position + lastDirection,
                        lastDirection,
                    )
                ]
            if (!nextId || readAhead.holds(nextId)) {
                return
            }

            try {
                await readAhead.start(nextId)
            } catch (error) {
                console.debug("Could not preload the next Curation set", error)
            }
        },

        startQueue() {
            return this.exclusively(() =>
                this.reading(async () => {
                    const html = await readQueueRows()
                    if (isClosed) {
                        return
                    }

                    const hostEl = document.getElementById("curationQueueHost")
                    hostEl.innerHTML = html
                    this.queueIds = [
                        ...hostEl.querySelectorAll(
                            `[${Const.attributes.railSequenceId}]`,
                        ),
                    ].map((rowEl) => rowEl.dataset.railSequenceId)
                    this.paintRail()
                    await this.readSet()
                }),
            )
        },

        paintRail() {
            const rowEls = document.querySelectorAll(
                `#curationQueueHost [${Const.attributes.railSequenceId}]`,
            )
            rowEls.forEach((rowEl, index) => {
                const isCurrent = index === this.position
                const isDone = this.doneIds.has(rowEl.dataset.railSequenceId)
                rowEl.classList.toggle("current", isCurrent)
                rowEl.classList.toggle("done", isDone)
                if (isDone) {
                    rowEl.setAttribute("aria-disabled", "true")
                } else {
                    rowEl.removeAttribute("aria-disabled")
                }
                if (isCurrent) {
                    rowEl.setAttribute("aria-current", "true")
                    rowEl.scrollIntoView({ block: "nearest" })
                } else {
                    rowEl.removeAttribute("aria-current")
                }
            })
            this.paintRailTabStop()
        },

        paintRailTabStop() {
            const rowEls = [
                ...document.querySelectorAll(
                    `#curationQueueHost [${Const.attributes.railSequenceId}]`,
                ),
            ]
            const ids = rowEls.map((rowEl) => rowEl.dataset.railSequenceId)
            const stopId = ids.includes(railFocusId)
                ? railFocusId
                : (ids[this.position] ?? ids[0])
            rowEls.forEach((rowEl) => {
                rowEl.tabIndex =
                    rowEl.dataset.railSequenceId === stopId ? 0 : -1
            })
        },

        moveRailFocus(rowEl, key) {
            const rowEls = [
                ...document.querySelectorAll(
                    `#curationQueueHost [${Const.attributes.railSequenceId}]`,
                ),
            ]
            const from = rowEls.indexOf(rowEl)
            const to = {
                arrowup: Math.max(0, from - 1),
                arrowdown: Math.min(rowEls.length - 1, from + 1),
                home: 0,
                end: rowEls.length - 1,
            }[key]
            rowEls[to]?.focus()
        },

        onQueueRowClick(event) {
            const rowEl = event.target.closest(
                `[${Const.attributes.railSequenceId}]`,
            )
            const sequenceId = rowEl?.dataset.railSequenceId
            const index = this.queueIds.indexOf(sequenceId)
            if (
                index < 0 ||
                (index === this.position && this.showsSet) ||
                this.doneIds.has(sequenceId)
            ) {
                return
            }

            this.move(index, index > this.position ? 1 : -1)
        },

        toggleSequenceRail() {
            if (!this.isQueue) {
                return
            }

            this.showsSequenceRail = !this.showsSequenceRail
            saveSequenceRailShown(this.showsSequenceRail)
            if (this.showsSequenceRail) {
                this.$nextTick(() => this.paintRail())
            }
        },

        async exclusively(action) {
            if (isBusy || isClosed || movesInFlight > 0) {
                return
            }

            isBusy = true
            try {
                await action()
            } catch (error) {
                if (isClosed) {
                    return
                }
                showErrorSnackBar(
                    `Error in Curation: ${getHttpErrorMessage(error)}`,
                )
                if (error.isOutcomeUnknown) {
                    retryRead = () => this.reading(() => this.readSet())
                    this.showNoSet(Phase.unread)
                }
            } finally {
                isBusy = false
            }
        },

        async postWrite(path, body) {
            this.writing = true
            busySpinnerTimer = setTimeout(() => {
                this.showsBusySpinner = true
            }, BUSY_SPINNER_DELAY_MS)
            try {
                return await http.post(repoPath("api/curation", path), body, {
                    timeout: Const.http.requestTimeoutMs,
                })
            } catch (error) {
                if (isOutcomeUnknown(error)) {
                    isOutcomeUnknownSoFar = true
                    error.isOutcomeUnknown = true
                    if (path !== "/reopen") {
                        this.undoEntry = null
                    }
                }
                throw error
            } finally {
                clearTimeout(busySpinnerTimer)
                this.writing = false
                this.showsBusySpinner = false
                if (isWriteOutAtClose) {
                    isWriteOutAtClose = false
                    document.body.dispatchEvent(
                        new CustomEvent(Const.events.curationWriteSettled),
                    )
                }
            }
        },

        onClosed() {
            isClosed = true
            if (this.writing) {
                isOutcomeUnknownSoFar = true
                isWriteOutAtClose = true
            }
            announceClosed()
            preloadOnly([])
            holdShownLoads([])
            readAhead.forget()
            dropRestOfDoubleClick()
            document.getElementById("curationModalContent")?.replaceChildren()
        },

        exit() {
            closeModal()
        },

        async nextSet() {
            if (isClosed) {
                return
            }

            if (!this.isQueue) {
                this.finish()
                return
            }

            await this.openSet()
        },

        finish() {
            if (isClosed) {
                return
            }

            const { undoEntry, showsSet } = this
            const isLastOutcome =
                !showsSet || undoEntry?.sequenceId === this.shownSequenceId
            closeModal()

            if (undoEntry && isLastOutcome) {
                offerUndo(undoEntry)
            } else if (!showsSet) {
                showInfoSnackBar("No sequences left")
            }
        },

        endTooFew() {
            if (this.undoEntry) {
                this.finish()
            } else {
                this.showNoSet(Phase.tooFew)
            }
        },

        resolve() {
            return this.settle(this.keepIds)
        },

        keepAll() {
            return this.settle(this.frames.map((frame) => frame.id))
        },

        settle(keepIds) {
            if (keepIds.length === 0) {
                return
            }

            const recycleIds = this.frames
                .map((frame) => frame.id)
                .filter((id) => !keepIds.includes(id))
            return this.endSet({
                path: "/resolve",
                body: { keepIds, recycleIds },
                report: (recycled) =>
                    `Kept ${framesText(keepIds.length)}, trashed ${framesText(recycled.length)}`,
            })
        },

        stackSet() {
            const primaryId = this.focusedId
            if (!primaryId || !canStack) {
                return
            }

            const assetIds = this.frames.map((frame) => frame.id)
            const name = this.fileNameOf(primaryId)
            return this.endSet({
                path: "/stack",
                body: { primaryId, assetIds },
                report: () =>
                    `Stacked ${framesText(assetIds.length)} under ${name}`,
                isStacked: true,
            })
        },

        endSet({ path, body, report, isStacked = false }) {
            return this.exclusively(async () => {
                const response = await this.postWrite(path, {
                    ...body,
                    sequenceId: this.shownSequenceId,
                })
                if (isClosed) {
                    return
                }
                const { sequenceOf, recycled, undo } = response.data
                const changed = hasChanged(response.data, { isStacked })
                hasStacked ||= isStacked

                if (changed) {
                    this.undoEntry = {
                        undo,
                        report: report(recycled),
                        sequenceOf,
                        sequenceId: this.shownSequenceId,
                    }
                    recycled.forEach((id) => recycledIds.add(id))
                    Object.values(sequenceOf).forEach((id) =>
                        clearedSequenceIds.add(id),
                    )
                }
                readAhead.forget(this.shownSequenceId)
                announceChanged()

                if (this.isQueue) {
                    this.markDone(this.shownSequenceId)
                }
                await this.nextSet()
            })
        },

        recycleBundle(kind) {
            const assetIds = this.frames
                .filter(
                    (frame) =>
                        frame.bundleKind === kind && !this.isPick(frame.id),
                )
                .map((frame) => frame.id)
            if (assetIds.length === 0) {
                return
            }

            return this.recycleFrames(assetIds)
        },

        recycleFrame(frameId) {
            if (!frameId) {
                return
            }

            return this.recycleFrames([frameId], frameId)
        },

        recycleFrames(assetIds, stageFrameId = null) {
            return this.exclusively(async () => {
                const response = await this.postWrite("/recycle", { assetIds })
                if (isClosed) {
                    return
                }
                const { recycled, undo } = response.data

                const view = this.currentView()
                if (recycled.length > 0) {
                    this.undoEntry = {
                        undo,
                        report: `Trashed ${framesText(recycled.length)}`,
                        sequenceId: this.shownSequenceId,
                        view,
                        stage: stageFrameId
                            ? {
                                  pinnedId: view.pinnedId,
                                  focusedId: view.focusedId,
                              }
                            : null,
                    }
                }
                recycled.forEach((id) => recycledIds.add(id))
                readAhead.forget(this.shownSequenceId)
                announceChanged()

                await this.openSet({
                    view: stageFrameId ? this.viewWithout(stageFrameId) : view,
                })
            })
        },

        undo() {
            const entry = this.undoEntry
            if (!entry) {
                return
            }

            return this.exclusively(async () => {
                const isOnShow =
                    this.showsSet && entry.sequenceId === this.shownSequenceId
                const response = await this.postWrite("/reopen", {
                    undo: entry.undo,
                })
                if (isClosed) {
                    return
                }
                const { restored } = response.data
                reportUndone(response.data)

                this.undoEntry = null
                restored.forEach((id) => recycledIds.delete(id))
                Object.values(entry.sequenceOf ?? {}).forEach((id) =>
                    clearedSequenceIds.delete(id),
                )
                readAhead.forget(entry.sequenceId)
                announceChanged()

                const view =
                    entry.view &&
                    (isOnShow
                        ? viewAfterUndo({
                              current: this.currentView(),
                              undoneView: entry.view,
                              stage: entry.stage,
                              restored,
                          })
                        : entry.view)
                await this.reading(async () => {
                    if (this.isQueue) {
                        if (!isOnShow) {
                            this.rememberShownView()
                        }
                        this.returnToSequence(entry.sequenceId)
                    }
                    if (!this.showsSet) {
                        this.phase = Phase.loading
                    }
                    await this.readSet({ view })
                })
            })
        },

        returnToSequence(sequenceId) {
            this.doneIds.delete(sequenceId)
            this.position = this.queueIds.indexOf(sequenceId)
            this.paintRail()
        },

        handleKey(event) {
            if (
                getActiveModalHost() !== ModalHost.curation ||
                isTextEditingTarget(event.target)
            ) {
                return
            }

            const keys = keysOf(event)
            if (keys === null) {
                return
            }
            if (
                (keys === "enter" || keys === "space") &&
                event.target.closest?.("button, a")
            ) {
                return
            }

            const railRowEl = event.target.closest?.(
                `#curationQueueHost [${Const.attributes.railSequenceId}]`,
            )
            if (
                railRowEl &&
                ["arrowup", "arrowdown", "home", "end"].includes(keys)
            ) {
                event.preventDefault()
                this.moveRailFocus(railRowEl, keys)
                return
            }

            const arrows = {
                arrowleft: -1,
                arrowup: -1,
                arrowright: 1,
                arrowdown: 1,
            }
            if (Object.hasOwn(arrows, keys)) {
                event.preventDefault()
                if (!isBusy) {
                    this.moveFocus(arrows[keys])
                }
                return
            }

            const loupeSteps = {
                [Shortcut.loupeUp]: () => loupe?.step(1),
                [Shortcut.loupeDown]: () => loupe?.step(-1),
            }
            const once = {
                [Shortcut.pin]: () => this.pinFocused(),
                [Shortcut.keepLeft]: () =>
                    this.leftFrameId && this.togglePick(this.leftFrameId),
                [Shortcut.keepRight]: () =>
                    this.rightFrameId && this.togglePick(this.rightFrameId),
                [Shortcut.recycleLeft]: () =>
                    this.recycleFrame(this.leftFrameId),
                [Shortcut.recycleRight]: () =>
                    this.recycleFrame(this.rightFrameId),
                [Shortcut.resolve]: () => this.resolve(),
                [Shortcut.keepAll]: () => this.keepAll(),
                [Shortcut.stackSet]: () => this.stackSet(),
                [Shortcut.recycleBundle]: () => this.recycleFocusedBundle(),
                [Shortcut.histogram]: () => this.toggleHistogram(),
                [Shortcut.sequenceRail]: () => this.toggleSequenceRail(),
                [Shortcut.nextSequence]: () => this.moveNext(),
                [Shortcut.previousSequence]: () => this.movePrevious(),
                [Shortcut.curationUndo]: () => this.undo(),
            }

            const id = pressedShortcut(event, CURATION_SHORTCUTS)
            if (Object.hasOwn(loupeSteps, id)) {
                event.preventDefault()
                loupeSteps[id]()
            } else if (Object.hasOwn(once, id) && !event.repeat) {
                event.preventDefault()
                once[id]()
            }
        },

        recycleFocusedBundle() {
            const kind = this.bundleOf[this.focusedId]
            if (kind) {
                this.recycleBundle(kind)
            }
        },
    }
}
