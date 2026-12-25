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

/**
 * Curation's state, on the modal's shell so it outlives each set's fragment: the server renders a set,
 * this component swaps it into `#curationSet` and reads its frames from their `data-*`, and the
 * fragment's bindings read the state back. It opens on the queue, one Sequence, or a selection (whose
 * IDs are posted, never put in a URL); only the queue has a next set and a Sequence rail.
 *
 * On the queue the walk visits open rows only, and a row whose Sequence answers with no content becomes
 * done. The latest move wins: an overtaken read is aborted and dropped unseen. Writes and moves never
 * run at the same time, and a failed read leaves no set on show, so a saved outcome cannot be acted on
 * twice. With no set left to go to, Curation closes, and a snackbar over the results offers the last
 * outcome's Undo. Every action is saved as it happens, so closing before that loses only the undo entry.
 */

const Phase = {
    // No set has been read yet
    loading: "loading",
    set: "set",
    // A Sequence or a selection has too few frames to compare, with no outcome to undo
    tooFew: "tooFew",
    // A read failed: no set is on show, and Try again repeats the read
    unread: "unread",
}

// How much of the pane a zoomed Face's box fills, so its surroundings stay in view
const ZOOMED_BOX_SHARE = 0.5

// The Loupe's ladder in device pixels per original pixel (1 is 1:1 on the display, whatever its scaling);
// the wheel over a pane steps a rung per notch
const LOUPE_LEVELS = [0.5, 1, 1.5, 2, 2.5, 3, 3.5, 4]

const PINNED_IMAGE_ID = "curationStagePinned"
const FOCUSED_IMAGE_ID = "curationStageFocused"
const PINNED_LOUPE_ID = "curationLoupePinned"
const FOCUSED_LOUPE_ID = "curationLoupeFocused"
const HISTOGRAM_IDS = ["curationHistogramPinned", "curationHistogramFocused"]
const PINNED_CLIPPING_ID = "curationClippingPinned"
const FOCUSED_CLIPPING_ID = "curationClippingFocused"

// Each pane's Clipping canvas, by the ID of the pane's image
const CLIPPING_ID_OF = {
    [PINNED_IMAGE_ID]: PINNED_CLIPPING_ID,
    [FOCUSED_IMAGE_ID]: FOCUSED_CLIPPING_ID,
}

// A write running this long shows the header's spinner; a quicker one shows nothing
const BUSY_SPINNER_DELAY_MS = 1000

// A header narrower than this gives the key hints a row of their own, whatever room they need
const KEY_HINTS_BESIDE_MIN_REM = 76

// The account's shortcuts that Curation's keys act on (`handleKey`)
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
    Shortcut.loupe,
    Shortcut.loupeUp,
    Shortcut.loupeDown,
    Shortcut.curationUndo,
    Shortcut.nextSequence,
    Shortcut.previousSequence,
    Shortcut.sequenceRail,
]

// The Clipping reads a set keeps, newest first: both panes' and the two before, so stepping back and forth
// reads nothing again, while a long walk with the blink on holds no mask per frame it saw
const CLIPPING_READS_KEPT = 4

// What the next shell to load is opened on; the shell's request carries no parameters
let requestedEntry = {}

/** Names what the next Curation shell opens on: `{ sequenceId }`, `{ assetIds }`, or nothing for the queue */
export function requestCuration(entry) {
    requestedEntry = entry
}

function repoPath(prefix, rest) {
    return `/${prefix}/r/${context.getRepoId()}${rest}`
}

function fileUrl(frameId) {
    return frameId ? repoPath("content", `/file/${frameId}`) : null
}

/** Reports the frames an Undo brought back, if any */
function reportUndone(answer) {
    if (answer.restored.length > 0 || answer.duplicates.length > 0) {
        reportRestore(answer)
    }
}

/** Reports the last outcome of a Curation that has closed, with its Undo */
function offerUndo(undoEntry) {
    showSuccessSnackBar(undoEntry.report, {
        label: "Undo",
        run: () => undoFromResults(undoEntry),
    })
}

/** The Undo of a Curation that has closed. The grid searches again, as it has no cells for the frames that come back */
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
        // A snackbar's action runs once. A 400 is an Undo that no longer holds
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

/**
 * Curation can close between the two clicks of a double click, and the second would open whatever result is
 * under the pointer. Lasts until the next new click.
 */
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

/** The Sequence rail's rows, in the order the queue is walked */
async function readQueueRows() {
    const response = await http.get(repoPath("htmx/curation", "/queue"), {
        responseType: "text",
        timeout: Const.http.requestTimeoutMs,
    })
    return response.data
}

/** A Sequence's fragment, or null when it has fewer than two frames left; `signal` lets a later move abort it */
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

/** Loads a frame's original ahead of its pane; its URL never changes, so the pane gets it from the cache */
function preloadFrame(frameId) {
    const image = new Image()
    image.src = fileUrl(frameId)
    return image
}

/** Loads the originals a set's fragment opens on, so the next set paints at once; answers their images */
function preloadOpeningFrames(html) {
    const setEl = new DOMParser()
        .parseFromString(html, "text/html")
        .querySelector(`[${Const.attributes.openingFocusedId}]`)

    return [setEl?.dataset.openingPinnedId, setEl?.dataset.openingFocusedId]
        .filter(Boolean)
        .map(preloadFrame)
}

// How long a set read ahead is shown when the walk reaches its row, rather than read again
const PRELOADED_SET_LIFETIME_MS = 60_000

/**
 * The transform, from the image's top left, that centers a Face's box in a pane under `object-fit:
 * contain`. It uses the image's natural size, upright like the box, not `asset.width` and `height`,
 * which come from the file's header.
 */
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

/** The Loupe level last chosen, else the first rung */
function rememberedLoupeLevel() {
    try {
        return validLoupeLevel(
            Number(localStorage.getItem(Const.localStore.loupeLevel)),
        )
    } catch {
        return LOUPE_LEVELS[0]
    }
}

/** The Bundle kinds whose details the rail shows, as last chosen, else none */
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
        // Nothing to do: the kinds hold for the session
    }
}

function saveLoupeLevel(level) {
    try {
        localStorage.setItem(Const.localStore.loupeLevel, String(level))
    } catch {
        // Nothing to do: the level holds for the session
    }
}

/** Whether the stage shows the Histogram strips, as last chosen, else shown */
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
        // Nothing to do: the choice holds for the session
    }
}

/** Whether the Sequence rail shows, as last chosen, else shown */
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
        // Nothing to do: the choice holds for the session
    }
}

/**
 * Decodes `data-histogram`: Base64 of a byte per bin, the channels in `HISTOGRAM_CHANNELS` order, each
 * bin scaled by the server to the tallest of the four. `peak` is that bin's share of the pixels
 * (`data-histogram-peak`), and `peaks` those of the frames beside it on the stage, whose scale it shares.
 */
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

/**
 * The mask's colors, from the canvas's computed `color` (blown) and `border-color` (crushed), which
 * resolve the theme tokens; read at each draw, so a mask follows the current theme
 */
function clippingColors(canvasEl) {
    const style = getComputedStyle(canvasEl)
    return { blownColor: style.color, crushedColor: style.borderColor }
}

/**
 * Puts a set's fragment in `#curationSet`, or empties it. The old fragment's Alpine trees are destroyed
 * before the state changes, so none of their loops runs on the new set's state (Alpine's observer would
 * destroy them only in a later microtask).
 */
function replaceSetHost(hostEl, html = "") {
    for (const childEl of [...hostEl.children]) {
        Alpine.destroyTree(childEl)
    }
    hostEl.innerHTML = html
}

/**
 * Gives the header's key hints a row of their own where they do not fit between the count and the buttons.
 * Measured, since the account's keys can make them any width.
 */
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
    // Closure state rather than component data: nothing reactive reads any of it
    let onKeydown = null
    let stageObserver = null
    let headerObserver = null
    // Which clicks a double click on a write leaves to drop (`dropRepeatedClick`)
    const dropsRepeatedClick = createRepeatedClickGuard()
    // The Loupe over the set on show
    let loupe = null
    let isBusy = false
    let isClosed = false
    // Set when a write gave up or Curation closed while one was out: what it saved is unknown, so the grid
    // beneath searches again on close
    let isOutcomeUnknownSoFar = false
    // Set once a set was stacked: the grid's cells do not tell which of them a Stack hides, so it searches again on close
    let hasStacked = false
    // Set when Curation closed while a write was out: once that write settles, the grid searches again, since the search the
    // close ran may have come before its commit
    let isWriteOutAtClose = false
    let busySpinnerTimer = null
    // The read Try again runs
    let retryRead = null
    // The focused frame's neighbours being preloaded, by frame ID
    const neighbourPreloads = new Map()
    // The measurement's levels and box from the set's root: `{ clippedLevel, crushedLevel, fitBox }`
    let measurement = null
    // The set's Clipping reads by image `currentSrc`, done or still a promise. A new map per set, so a
    // read finishing after its set has gone is told apart. Not reactive: a byte per pixel
    let clippingReads = new Map()
    // The Histogram paths of the set's frames, by frame ID and the peak beside it on the stage, whose
    // scale they share, built once each. Not reactive: a few kilobytes per frame that only its pane binds
    const histogramPathsOf = new Map()
    // The source each Clipping canvas holds the mask of, by the canvas's ID, so a mask is not drawn twice
    const drawnSrcs = new Map()
    let onQueueClick = null
    let onQueueFocus = null
    // The Sequence rail's row that last had focus, its one Tab stop while it is listed; else the current row's
    let railFocusId = null
    // What the user made of each set a move left, by Sequence, restored when the walk returns; dropped
    // once its row is done
    const rememberedViews = new Map()
    // Each queue read takes a new token and aborts the one before; an older read that still answers
    // finds its token stale and drops it, so the last move is the set that opens
    let moveToken = 0
    let moveAbort = null
    // The moves reading a set, so no write starts while one is
    let movesInFlight = 0
    // The last move's direction, in which the next set is preloaded
    let lastDirection = 1
    // The next open row's set, read ahead once (`preloadNextSet`) and shown when the walk reaches the row
    const readAhead = createReadAhead({
        read: (sequenceId) => readSequenceSet(sequenceId),
        preload: preloadOpeningFrames,
        lifetimeMs: PRELOADED_SET_LIFETIME_MS,
    })
    // The loads of the opening frames of the set on show, when it was read ahead: its panes bind their
    // sources a tick after the fragment is in and take the same requests, so the loads run on until
    // another set, or none, replaces it
    let shownLoads = []
    // What the session leaves changed, net of its undos, for the grid beneath
    const recycledIds = new Set()
    const clearedSequenceIds = new Set()

    /**
     * Preloads these frames and stops any others, so a held arrow key does not queue originals ahead of the
     * one on show. A preload of `keepIds` is left running and none is started: the frame just focused is
     * on its way into its pane, which takes the same request.
     */
    function preloadOnly(frameIds, keepIds = []) {
        for (const [frameId, image] of neighbourPreloads) {
            if (!frameIds.includes(frameId) && !keepIds.includes(frameId)) {
                image.src = ""
                neighbourPreloads.delete(frameId)
            }
        }
        for (const frameId of frameIds) {
            if (!neighbourPreloads.has(frameId)) {
                neighbourPreloads.set(frameId, preloadFrame(frameId))
            }
        }
    }

    /** Holds the loads of the set now on show (none for a set read in its turn), stopping those held before */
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

        // The set shown, in rail order; a frame's `problems` lists its Bundle first, then its chips
        frames: [],
        // A frame's Bundle by ID; a Contender has none
        bundleOf: {},
        focusedId: null,
        pinnedId: null,
        pickIds: [],
        zoomPersonId: null,
        // The Bundle kinds whose reason lines the rail shows; held across sets and opens
        detailKinds: rememberedDetailKinds(),
        // A rung of `LOUPE_LEVELS`, held across sets and opens
        loupeLevel: rememberedLoupeLevel(),
        // The `src` each stage image last fired `load` or `error` for, by image ID; a pane is loading
        // until this is its frame's
        settledSrcs: {},
        // The `src` each stage image failed to decode, by image ID
        unreadableSrcs: {},
        // One switch for the whole stage; off on every open
        clippingBlink: false,
        // Held across opens
        showsHistogram: rememberedHistogramShown(),
        // Held across opens
        showsSequenceRail: rememberedSequenceRailShown(),
        // A write is out: the shell is `aria-busy`, and after `BUSY_SPINNER_DELAY_MS` the header's spinner shows
        writing: false,
        showsBusySpinner: false,

        // What Curation walks: the queue's IDs and position, else one Sequence or a selection
        queueIds: [],
        position: 0,
        sequenceId: null,
        selectionIds: null,
        // The queue's Sequences resolved, kept or gone under two frames. Reactive, since Previous and
        // Next read whether an open row is left on their side
        doneIds: new Set(),
        // The set on show's Sequence, which `position` runs ahead of while a move reads; null with no set
        // on show and on a selection
        shownSequenceId: null,

        // The last mutation, for Undo: its sealed `undo`, which `reopen` takes back, its `report` for the
        // results' snackbar, and for a recycling the view its set was left in and, for a stage frame, the
        // stage it left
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
            // The shell shows a change of width, and the hints' siblings a change of text size. The hints and the
            // header are left out, since `fitKeyHints` resizes them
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
            // The rail follows the walk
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

        // The unread state shows its own Undo
        get showsHeaderUndo() {
            return this.undoEntry !== null && !this.showsUnread
        },

        // Whether Previous and Next have an open row to go to
        get hasPreviousSequence() {
            return this.isQueue && this.openRowFrom(this.position - 1, -1) >= 0
        },

        get hasNextSequence() {
            return this.isQueue && this.openRowFrom(this.position + 1, 1) >= 0
        },

        // "4 of 12", or empty with no rows
        get railPosition() {
            const count = this.queueIds.length
            return count === 0 ? "" : `${this.position + 1} of ${count}`
        },

        // The pinned frame beside the focused one, unless they are the same
        get showsPinnedPane() {
            return this.pinnedId !== null && this.pinnedId !== this.focusedId
        },

        // The left pane's frame, or the only one on the stage
        get leftFrameId() {
            return this.showsPinnedPane ? this.pinnedId : this.focusedId
        },

        get rightFrameId() {
            return this.showsPinnedPane ? this.focusedId : null
        },

        // The Picks, else the frame alone on the stage. With two on the stage and no Pick nothing is kept,
        // so a frame is never recycled on a guess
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

        // The footer reserves the note's row whenever this holds, so a Pick does not shrink the panes
        get hasFrameInAlbumOrLocation() {
            return this.frames.some((frame) => frame.inAlbumOrLocation)
        },

        // Empty while nothing is to be kept, since every frame would count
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

        fileUrl,

        /**
         * A pane reuses its image, and the browser keeps painting the old picture until the new one is in,
         * so a pane is loading from the moment its frame changes and never shows one frame under another's
         * name.
         */
        isPaneLoading(imageId, frameId) {
            return (
                frameId !== null &&
                this.settledSrcs[imageId] !== fileUrl(frameId)
            )
        },

        /** Whether the browser could not decode the pane's image for this frame */
        isImageUnreadable(imageId, frameId) {
            return (
                frameId !== null &&
                this.unreadableSrcs[imageId] === fileUrl(frameId)
            )
        },

        frameOf(frameId) {
            return this.frames.find((frame) => frame.id === frameId)
        },

        /**
         * Empty paths for no frame or one not measured; they are the frame's, so they show while its image
         * loads. The strips of the two frames on the stage share one scale, the taller one's, so a bin's
         * height compares across the panes: a strip is drawn again as the frame beside it changes.
         */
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

        /** The strip's left corner, the fraction of pixels crushed; empty for a frame not measured */
        crushedLabel(frameId) {
            return this.frameOf(frameId)?.crushed ?? ""
        },

        /** The strip's right corner, the fraction of pixels blown; empty for a frame not measured */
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

        /**
         * An image's `load` or `error`. A failed image is noted as unreadable, having no pixels for the
         * blink. The Loupe re-reads once Alpine has shown the image, and the mask is drawn here, the one
         * moment a pane's picture changes.
         */
        onImageSettled(event) {
            const imageEl = event.target
            // An event of a source the pane has left: its new one is still loading, and fires its own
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

        /**
         * The image's Clipping read, cached for the set by source; cached as its promise while in flight,
         * so a second draw awaits the same read. A failed read leaves the cache, so the next draw retries.
         * Only the last `CLIPPING_READS_KEPT` reads stay, each a byte per pixel of the measurement box; a
         * read dropped while in flight is not put back when it finishes.
         */
        clippingOf(imageEl) {
            const src = imageEl.currentSrc
            const reads = clippingReads
            let read = reads.get(src)
            if (read) {
                // The Map's order is the reads' age, so the one used now goes last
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

        /**
         * Paints the pane's mask at the read's own size, which `object-fit: contain` lays over the picture
         * pixel for pixel. Any other frame's mask is blanked first. The read starts once Alpine has shown
         * the image, so its decode never holds up the paint, and paints only if the set, the image and the
         * blink are unchanged when it is in. A failed read (a tainted canvas) leaves the canvas blank.
         */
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
            // A second draw of the same source, awaiting the same read, may have painted meanwhile
            if (
                reads !== clippingReads ||
                imageEl.currentSrc !== src ||
                !this.clippingBlink ||
                drawnSrcs.get(canvasEl.id) === src
            ) {
                return
            }

            // Setting the size clears the bitmap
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

        /**
         * The strip is the blink's only switch, so hiding it turns the blink off and hands a strip's focus
         * to the shell. Does nothing with no set on show, where the change would not be seen.
         */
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

            // Its rail entry, and its column of the face strip, whose first match is the column's head
            for (const selector of [
                `#curationRail [${Const.attributes.frameId}="${CSS.escape(frameId)}"]`,
                `#curationFaces [${Const.attributes.columnFrameId}="${CSS.escape(frameId)}"]`,
            ]) {
                document
                    .querySelector(selector)
                    ?.scrollIntoView({ block: "nearest", inline: "nearest" })
            }
        },

        /** The focused frame's neighbour in rail order, skipping `exceptId` */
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

        /** Preloads the frames an arrow key goes to next, and lets the focused frame's preload run on */
        preloadNeighbours() {
            preloadOnly(
                [this.neighbourOf(-1), this.neighbourOf(1)].filter(Boolean),
                [this.focusedId],
            )
        },

        /**
         * Pins the focused frame and moves focus on (next, else previous), so two frames stay on the stage.
         * There is no unpinning, by design: it would lose the comparison with no way back.
         */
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

        /**
         * Runs on a crop's click, on an image's load (the box is held against its natural size) and on a
         * pane's resize. A frame with no Face of the Person shows whole. The Clipping canvas takes the
         * image's transform, and the Loupe re-reads after it.
         */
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

        /** What the user made of the set on show, which a later read of the same set can keep */
        currentView() {
            return {
                pinnedId: this.pinnedId,
                focusedId: this.focusedId,
                pickIds: this.pickIds,
                zoomPersonId: this.zoomPersonId,
            }
        },

        /**
         * The view a set is read again in after a stage frame is recycled. Focus moves to the next frame,
         * else the previous, never the pinned one. With two on the stage, the one left becomes pinned, as
         * after a Pin, and the incoming frame is on the right; a lone frame hands its neighbour its place.
         * A role left with no frame is undefined, which opens as a new set does.
         */
        viewWithout(frameId) {
            const view = this.currentView()
            const { pinnedId, focusedId } = view
            if (frameId !== pinnedId && frameId !== focusedId) {
                return view
            }

            const nextId =
                this.neighbourOf(1, pinnedId) ?? this.neighbourOf(-1, pinnedId)
            // The frame of the two on the stage that stays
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

        /**
         * Shows a set's fragment and reads its frames. `view`, for the same set read again, keeps what was
         * pinned, focused, picked and zoomed as far as those frames remain (`stageOf`), so a stage frame
         * gone with a Bundle's recycling never leaves one frame alone on the stage. A fragment holding no
         * set has too few frames left (`endTooFew`).
         */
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
                bundleKind: frameEl.dataset.bundleKind ?? null,
                inAlbumOrLocation: frameEl.dataset.inAlbumOrLocation === "true",
                problems: frameEl.dataset.problems?.split(",") ?? [],
                // The import's measurement: the Histogram's bytes in Base64, and the crushed and blown
                // fractions
                histogram: frameEl.dataset.histogram ?? null,
                // The tallest bin's share of the pixels, which the stage's two strips share a scale by
                histogramPeak: Number(frameEl.dataset.histogramPeak) || null,
                crushed: percentLabel(frameEl.dataset.crushedShadows),
                blown: percentLabel(frameEl.dataset.clippedHighlights),
            }))
            const isInSet = (frameId) =>
                frames.some((frame) => frame.id === frameId)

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
            // The fragment's images and canvases are new, and the set's reads and Histogram paths its own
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

        /**
         * A Sequence's rail row says what its set read now says: its live frames past the window included
         * (`data-sequence-frames`), and its cover, the first in capture order (`data-cover-src`). So a row
         * follows the recyclings and Undos of its set rather than the queue's read when Curation opened.
         */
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

        /** Observes the new images' resizes, which change a zoom, and attaches the Loupe over the panes */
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
                    // The pane, which takes the pointer, holds the image and the lens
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

        // The control that had focus may have left with the previous set's fragment, or be a
        // rail arrow that was disabled when the walk reached the last open row
        keepFocusInside() {
            const shellEl = document.getElementById("curation")
            const focusedEl = document.activeElement
            if (!shellEl.contains(focusedEl) || focusedEl.disabled) {
                shellEl.focus()
            }
        },

        /**
         * After a pointer click on a control, focus returns to the shell so Enter resolves instead of
         * pressing it again. A keyboard press (a click with no `detail`) keeps focus, for Tab to go on from.
         */
        refocusAfterPointer(event) {
            if (event.detail > 0) {
                document.getElementById("curation").focus()
            }
        },

        /**
         * Bound in the capture phase on the shell, so it runs before any control's own listener: after a
         * first click on a write's control (`data-app-click-once`), the double click's later clicks reach no
         * button, since the write has put another control there (the next Bundle's Recycle, the next set's
         * Keep all, the frame that moved in). Other controls take every click of a quick run.
         */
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

        /** Reads and shows what Curation is opened on, at its current position */
        openSet(options) {
            return this.reading(() => this.readSet(options))
        },

        /**
         * A failed read leaves no set on show, since an outcome saved before it must not be acted on twice.
         * The walk's position and the undo entry stay, and Try again repeats the read.
         */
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

        /**
         * Reads the set the walk stands on. On the queue: the nearest open row at or below the position,
         * else the first open row from the top, else Curation is over. `options` apply to the starting row.
         */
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

        /**
         * A new token and abort signal for a queue read, aborting the previous one. Writes and moves never
         * read at the same time, so the one controller is always the latest read's.
         */
        nextMoveToken() {
            moveAbort?.abort()
            moveAbort = new AbortController()
            return { token: ++moveToken, signal: moveAbort.signal }
        },

        /** Remembers the shown set's view for the walk's return; not for a done row, which is never returned to */
        rememberShownView() {
            if (
                this.showsSet &&
                this.shownSequenceId &&
                !this.doneIds.has(this.shownSequenceId)
            ) {
                rememberedViews.set(this.shownSequenceId, this.currentView())
            }
        },

        /** The nearest open row from `index` (included) in the direction of `step`, or -1 */
        openRowFrom(index, step) {
            for (; index >= 0 && index < this.queueIds.length; index += step) {
                if (!this.doneIds.has(this.queueIds[index])) {
                    return index
                }
            }
            return -1
        },

        /**
         * Walks the open rows from `startIndex` in the direction of `step`, putting the walk on each as it
         * reads: the first with a set shows (in `options`' view on the starting row, else its remembered
         * view), and one with no content is marked done. With `wrap` (after an outcome) the walk restarts
         * from the top once the direction runs out, then ends Curation. Without it (N, P, a click),
         * running out leaves the walk on the set on show. With none on show (the move came from the unread
         * state, or its Try again met only rows that turned done), it reads on from `fromIndex` as after an
         * outcome, so the walk shows the set the move left or another, or ends, but never stays unread on a
         * done row. The set replaced is remembered here, so what the user did while the read
         * was on its way is kept.
         */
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
            // Nothing further in that direction: the set on show keeps its row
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

        /** A row is done once its set is resolved or kept, or its Sequence answers with no content */
        markDone(sequenceId) {
            this.doneIds.add(sequenceId)
            rememberedViews.delete(sequenceId)
            this.paintRail()
        },

        /**
         * Moves the walk to the row at `index` (nothing for -1) and reads its set, going on past empty rows.
         * The rail's highlight moves at once. The view left is remembered here, so a failed read loses
         * nothing, and again in `readQueueFrom` with whatever the user did meanwhile. No move starts while a
         * write runs.
         */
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
                    // An overtaken read fails unseen too: the later move's answer is what shows
                    if (token === moveToken) {
                        throw error
                    }
                }
            }).finally(() => {
                movesInFlight--
            })
        },

        /** N: the nearest open row below the walk's position */
        moveNext() {
            return this.move(this.openRowFrom(this.position + 1, 1), 1)
        },

        /** P: the nearest open row above the walk's position */
        movePrevious() {
            return this.move(this.openRowFrom(this.position - 1, -1), -1)
        },

        /**
         * Reads the next open row's set ahead, in the last move's direction, and preloads its opening frames,
         * so it paints at once; the walk shows that fragment when it reaches the row (`readAhead.take`, which
         * awaits a read still on its way), so each set is rendered once. A row already read ahead, or being
         * read, is not read again, so the reads of the set on show after a recycling or an Undo cost nothing
         * more. A failure costs only the head start.
         */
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

        /** Reads the queue's rows into the rail, takes the walk's IDs from them, and walks from the first */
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

        /** Direct DOM writes rather than a binding per row, so a long queue costs nothing per move */
        paintRail() {
            const rowEls = document.querySelectorAll(
                `#curationQueueHost [${Const.attributes.railSequenceId}]`,
            )
            rowEls.forEach((rowEl, index) => {
                const isCurrent = index === this.position
                const isDone = this.doneIds.has(rowEl.dataset.railSequenceId)
                rowEl.classList.toggle("current", isCurrent)
                rowEl.classList.toggle("done", isDone)
                // A done row is passed over, so its button presses nothing; it stays focusable and named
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

        /**
         * The rail is one Tab stop, a roving `tabindex`: 0 on the row that last had focus, or with none
         * (or one no longer listed) on the current row, else the first; -1 on the others, which ↑, ↓, Home
         * and End reach (`moveRailFocus`)
         */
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

        /** ↑ and ↓ move focus a row, Home and End to the ends; the walk moves only when a row is pressed */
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

        /**
         * Moves the walk to the clicked row, a button, so Enter and Space press it too. A done row does
         * nothing, nor does the current row while its set is on show; with none on show (the unread state)
         * it reads that row again.
         */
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

        /** A hidden row cannot be scrolled to, so the rail is repainted once Alpine has shown it */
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

        /**
         * Runs one action at a time, and none while a move reads. A failed write is reported and leaves the
         * set on show, nothing saved. A write that gave up (`Const.http.requestTimeoutMs`) may have been saved, so it
         * leaves no set on show, as a failed read does, and Try again reads the set again.
         */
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

        /**
         * Posts one of the writes (resolve, stack, recycle, reopen), with the shell `aria-busy` while it is out and
         * the header's spinner once it has run `BUSY_SPINNER_DELAY_MS`. One that failed with no answer of the
         * server's own (`isOutcomeUnknown`: no answer, a gateway's) is marked so: it may have been saved all
         * the same. The server's own refusal, the busy library's 409 among them, saved nothing. The caller
         * drops an answer that comes after Curation closed; that close told the grid to search again, and
         * once the write settles, answered or not, the grid searches once more (`curationWriteSettled`),
         * since the first search may have come before the write's commit.
         */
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
                    // The entry is no longer the last mutation's, if this one was saved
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

        /**
         * The grid beneath hears at once what the session changed, a write still out or not: one that never
         * answers cannot hold the grid stale, and the grid searches again since what it saved is unknown, and
         * again once that write settles (`postWrite`)
         */
        onClosed() {
            isClosed = true
            if (this.writing) {
                isOutcomeUnknownSoFar = true
                isWriteOutAtClose = true
            }
            announceClosed()
            // The originals on the stage stop loading, and the component goes with the shell
            preloadOnly([])
            holdShownLoads([])
            readAhead.forget()
            dropRestOfDoubleClick()
            document.getElementById("curationModalContent")?.replaceChildren()
        },

        exit() {
            closeModal()
        },

        /** The set after an outcome; off the queue there is none */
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

        /**
         * Closes Curation when no set is left. A snackbar then reports the last outcome and offers its Undo, or says
         * that the queue had nothing to show.
         */
        finish() {
            if (isClosed) {
                return
            }

            const { undoEntry, showsSet } = this
            // A set on show whose Keep all changed nothing leaves the entry of a set before it
            const isLastOutcome =
                !showsSet || undoEntry?.sequenceId === this.shownSequenceId
            closeModal()

            if (undoEntry && isLastOutcome) {
                offerUndo(undoEntry)
            } else if (!showsSet) {
                showInfoSnackBar("No sequences left")
            }
        },

        /** Too few frames off the queue: finishes if an outcome took them, else shows why there is no set */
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

        /** Keeps the frames named and recycles the rest; nothing with none named */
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

        /** Keeps every frame, the focused one as the primary of a Stack of them, whatever the Picks */
        stackSet() {
            const primaryId = this.focusedId
            if (!primaryId) {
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

        /**
         * Posts the outcome of the whole set, after which the next one shows or Curation closes. On the queue the
         * row is done, whether anything changed (`hasChanged`) or not.
         */
        endSet({ path, body, report, isStacked = false }) {
            return this.exclusively(async () => {
                // A Sequence's set names its Sequence, so a frame that left it meanwhile is not recycled
                // from wherever it went; a selection names none. What was recycled is the answer's, never
                // the request's: the grid loses only their cells, and the sealed Undo restores those alone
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
                // A set read ahead of the written Sequence is no longer what it holds
                readAhead.forget(this.shownSequenceId)
                announceChanged()

                if (this.isQueue) {
                    this.markDone(this.shownSequenceId)
                }
                await this.nextSet()
            })
        },

        /** Recycles a Bundle's frames, leaving a Pick in it; the set keeps its view */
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

        /** Recycles a stage frame at once, Pick or not; nothing with no frame, as for an empty right pane */
        recycleFrame(frameId) {
            if (!frameId) {
                return
            }

            return this.recycleFrames([frameId], frameId)
        },

        /**
         * Recycles as the grid's Recycle does, through Curation's endpoint for its sealed Undo, and rereads
         * the set so its Bundles are recomputed. The set keeps its view, or for `stageFrameId` the view
         * without that frame.
         */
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
                // A set read ahead of the written Sequence is no longer what it holds
                readAhead.forget(this.shownSequenceId)
                announceChanged()

                await this.openSet({
                    view: stageFrameId ? this.viewWithout(stageFrameId) : view,
                })
            })
        },

        /**
         * Undoes the last mutation through `reopen`, with the sealed Undo its answer held, which restores the
         * frames it recycled into their albums and Locations, and rereads its set wherever the walk has gone;
         * on the queue the walk returns to its reopened row. The return and the read are one `reading`, so
         * Try again runs both. A Resolve, Keep all or Stack also puts back the Picks of the Sequences it cleared,
         * and opens as a new set. A recycling keeps the view, with a stage frame back beside the one it left
         * and a recycled Pick a Pick again. A frame whose content was imported again stays in the trash.
         */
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
                // A set read ahead of the undone Sequence is no longer what it holds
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
                    // A state with no set no longer holds, whatever the read answers
                    if (!this.showsSet) {
                        this.phase = Phase.loading
                    }
                    await this.readSet({ view })
                })
            })
        },

        /** Puts the walk on an undone Sequence's reopened row */
        returnToSequence(sequenceId) {
            this.doneIds.delete(sequenceId)
            this.position = this.queueIds.indexOf(sequenceId)
            this.paintRail()
        },

        /**
         * Bound on the document while Curation is the active host. The arrows move focus through the frames;
         * the rest are the account's shortcuts (`common/shortcuts.js`): 1 and 2 toggle the left and right
         * frame as a Pick (1 is the only frame when one is on the stage), and Shift+1 or Shift+2 recycles it.
         * Space pins, Enter resolves, A keeps all, S stacks all, R recycles the focused frame's Bundle, H toggles the strips,
         * Q the rail, N and P move the walk, Z undoes, L shows the Loupe over the focused frame's center or
         * hides it, and + (or =) and - step its level; Esc is `global.js`'s. Only the arrows and the Loupe's
         * steps repeat, so a held key cannot resolve set after set. While an action runs, the actions and the
         * arrows do nothing (an arrow still does not scroll the rail); the keep and recycle keys, Pin, the
         * Histogram, the rail and the Loupe's keys act on the set on show, which the action's outcome then
         * replaces or keeps.
         */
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
            // A focused control takes its own activation keys
            if (
                (keys === "enter" || keys === "space") &&
                event.target.closest?.("button, a")
            ) {
                return
            }

            // In the Sequence rail, ↑, ↓, Home and End move focus through its rows rather than the frames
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

            // The Loupe's level is no action, so it steps while one runs too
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
                [Shortcut.loupe]: () => this.toggleCenteredLoupe(),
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

        /** The Loupe's keyboard way in: the lens over the center of the focused frame's image, or hidden again */
        toggleCenteredLoupe() {
            if (this.showsSet) {
                loupe?.toggleCentered(document.getElementById(FOCUSED_IMAGE_ID))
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
