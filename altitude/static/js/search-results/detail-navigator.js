import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { focusBack, isLastPressByPointer } from "../common/focus.js"
import {
    getActiveModalHost,
    getModalOpenId,
    isModalOpenActive,
    ModalHost,
    setAssetDetailSize,
} from "../common/modal.js"
import { showErrorSnackBar } from "../common/snackbar.js"
import {
    clearMediaSession,
    describeInMediaSession,
    unloadVideo,
} from "../common/video-playback.js"
import { assetIdOf, cellsOf, thumbnailOf } from "./cells.js"
import { loadNextPage } from "./infinite-scroll.js"
import { hiddenBy } from "./stack-badges.js"
import { lastMember, memberBeside } from "./stack-walk.js"
import { isSpacer, reloadSpacer } from "./page-window.js"
import { http } from "../http/client.js"
import { loadMediaChrome } from "../common/vendor-loader.js"
import {
    isOriginalGone,
    isOutOfReach,
    originalUrl,
    previewUrl,
} from "../common/content-urls.js"

// A Video shorter than this loops, like a Live Photo
const LOOP_MAX_DURATION_SECONDS = 10

// Pending load listeners per media element, removed when a newer `src` supersedes the load
const pendingMediaLoads = new WeakMap()

/**
 * Sets `src` and resolves once the element can be shown: an image once loaded, a video once its
 * metadata (size, duration) is in. A later call on the same element rejects this wait with an
 * `AbortError`.
 */
export function setMediaSrcAndWait({ mediaEl, url }) {
    pendingMediaLoads.get(mediaEl)?.()
    const loadedEvent = mediaEl.tagName === "VIDEO" ? "loadedmetadata" : "load"

    return new Promise((resolve, reject) => {
        const onLoad = () => {
            cleanup()
            resolve(mediaEl)
        }
        const onError = (e) => {
            cleanup()
            reject(e)
        }

        const cleanup = () => {
            pendingMediaLoads.delete(mediaEl)
            mediaEl.removeEventListener(loadedEvent, onLoad)
            mediaEl.removeEventListener("error", onError)
        }

        pendingMediaLoads.set(mediaEl, () => {
            cleanup()
            reject(new DOMException("A later load took over", "AbortError"))
        })
        mediaEl.addEventListener(loadedEvent, onLoad, { once: true })
        mediaEl.addEventListener("error", onError, { once: true })

        // Important: set src AFTER listeners are attached
        mediaEl.src = url
    })
}

/**
 * Starts a Video that was just shown. A browser that refuses sound without a gesture (Safari) plays
 * it muted; one that refuses even that (iPhone in Low Power Mode) leaves it paused. `AbortError`
 * means navigation, closing or a pause interrupted the play.
 */
async function playShownVideo({ videoEl, isCurrent }) {
    try {
        await videoEl.play()
    } catch (error) {
        if (error.name === "AbortError" || !isCurrent()) {
            return
        }

        if (error.name === "NotAllowedError") {
            if (videoEl.muted) {
                console.debug(
                    "Autoplay was not allowed, the video waits for its play button",
                )
                return
            }

            console.debug(
                "Playback with sound was not allowed, playing the video muted",
            )
            // Set on the element, not through media-chrome, so the forced mute is not stored as the
            // user's preference
            videoEl.muted = true
            return playShownVideo({ videoEl, isCurrent })
        }

        console.error("Error playing the video", error)
        showErrorSnackBar("Could not play the video")
    }
}

/**
 * Previous/next navigation and media loading inside the asset-detail modal.
 *
 * The grid is the source of truth: a step moves to the next `.cell` in document order past group
 * headers, reloads a folded page spacer it meets, and past the last loaded cell loads the next page.
 * The cell is remembered, not the asset, since a Location grouping shows one asset under several
 * groups and the walk stays in the group the user was in. With the members of Stacks shown, the cell of a Stack is a step
 * for each of its assets (`stack-walk.js`), and stays the cell it is while they are shown. Every media request gets a token; only the
 * latest one for the still-active open may touch the modal.
 *
 * The box is fitted from the shown element's size, not the stored one: the stored size is the file
 * header's, while the browser turns an image upright by its EXIF orientation.
 */
export function createSearchDetailCoordinator({
    context,
    detailPanel,
    detailStack,
    editStage,
    editPanel,
    detailLeave,
}) {
    // The cell the modal shows, or is loading: where navigation starts from
    let currentCell = null
    let imageRequestToken = 0
    // Ends the listening for a failure of the Video that plays
    let playbackFailures = null
    // What an outage kept `showMedia` from showing last, `media`, and `isCurrent`, whether it is still asked for
    let failed = null

    function isAssetDetailActive() {
        return getActiveModalHost() === ModalHost.assetDetail
    }

    /**
     * The cell navigation starts from. A search that swapped the grid under the open modal (the one a
     * Curation write runs as it settles) leaves it disconnected: navigation then goes on from the shown
     * asset's cell in the new grid, the first when a Location grouping holds several, or from none
     * while the new grid holds no cell of it.
     */
    function currentCellEl() {
        if (currentCell && !currentCell.isConnected) {
            currentCell = cellsOf(assetIdOf(currentCell))[0] ?? currentCell
        }
        return currentCell?.isConnected ? currentCell : null
    }

    /** The nearest `.cell` or page spacer among the siblings in `direction`, past any group header */
    function siblingStopOf(cellEl, direction) {
        let el = cellEl[direction]

        while (el && !el.classList.contains("cell") && !isSpacer(el)) {
            el = el[direction]
        }

        return el
    }

    function isStackCell(cellEl) {
        return hiddenBy(thumbnailOf(cellEl)) > 0
    }

    /** Shows the cell's asset, or on the way back through the members the last one of its Stack */
    function showCell(cellEl, { back }) {
        currentCell = cellEl
        loadAssetDetail(assetIdOf(cellEl), cellEl, {
            entersAtEnd:
                back && detailStack.showsMembers() && isStackCell(cellEl),
        })
    }

    /** A panel may keep the asset shown while something in it is not saved */
    async function mayLeave() {
        return (
            isAssetDetailActive() &&
            (await detailLeave.beforeLeave()) &&
            isAssetDetailActive()
        )
    }

    /**
     * Shows the nearest cell in `direction`, reloading a folded page met on the way or, at the edge
     * of the loaded grid, loading the page beyond with `loadBeyond`. It looks again after each load,
     * since a page whose assets are gone brings only the spacer after it.
     */
    async function step({ direction, loadBeyond = null }) {
        if (!(await mayLeave())) {
            return
        }

        const openId = getModalOpenId()
        const cellEl = currentCellEl()
        const back = direction === "previousElementSibling"
        const memberId = memberBeside({
            ...detailStack.shown(),
            // Opened from no cell, as by its URL, an asset has only its Stack to step through
            isStackCell: !cellEl || isStackCell(cellEl),
            showsMembers: detailStack.showsMembers(),
            forward: !back,
        })

        if (memberId) {
            loadAssetDetail(memberId, cellEl)
            return
        }
        if (!cellEl) {
            return
        }

        let targetEl = siblingStopOf(cellEl, direction)

        while (targetEl ? isSpacer(targetEl) : loadBeyond !== null) {
            try {
                await (targetEl ? reloadSpacer(targetEl) : loadBeyond(cellEl))
            } catch (error) {
                console.error("Error loading a page of results", error)
                return
            }

            if (!isModalOpenActive(openId) || currentCell !== cellEl) {
                return
            }

            const el = siblingStopOf(cellEl, direction)

            // Nothing came in: a failed reload left its spacer, or the grid has no page beyond
            if (el === targetEl) {
                return
            }

            targetEl = el
        }

        if (targetEl) {
            showCell(targetEl, { back })
        }
    }

    function handleShowNext() {
        return step({
            direction: "nextElementSibling",
            loadBeyond: loadNextPage,
        })
    }

    function handleShowPrevious() {
        return step({ direction: "previousElementSibling" })
    }

    /** Shows the primary of the Stack on show, with the members shown or not. The next step goes on from the same cell */
    async function showStackPrimary() {
        const byPointer = isLastPressByPointer()
        if (!(await mayLeave())) {
            return
        }

        const { stack } = detailStack.shown()
        if (!stack) {
            return
        }
        // The pressed thumbnail goes with the panel's content
        focusBack(
            document.querySelector(`[${Const.attributes.detailPanelToggle}]`),
            byPointer,
        )
        loadAssetDetail(stack.primaryId, currentCellEl())
    }

    function isCurrentImageRequest({ token, openId }) {
        return token === imageRequestToken && isModalOpenActive(openId)
    }

    /**
     * Loads the media into the element its type calls for and unloads the other. A still image goes
     * to the Edit's stage, which sizes the box itself. So does a Video whose original is away
     * (`isOriginalAway`), of an External asset, as its Preview: nothing then asks for the original.
     * `cellEl` is null for a detail opened from no cell (a map pin, an asset's URL), which has nowhere
     * to step to.
     */
    async function showMedia(media) {
        const {
            openId,
            imgEl,
            videoEl,
            mediaType,
            url,
            title,
            width,
            height,
            assetId,
            edit = null,
            editable = false,
            editRefusal = null,
            contentKey = null,
            isOriginalAway = false,
            stack = null,
            cellEl = null,
            token = ++imageRequestToken,
        } = media
        const loading = Alpine.store(Const.state.imageDetailLoading)
        // Navigation starts from the requested cell while its media is still loading.
        currentCell = cellEl
        loading.value = true

        const isVideo = mediaType === "video" && !isOriginalAway
        const mediaEl = isVideo ? videoEl : imgEl
        const unedited = previewUrl(context.getRepoId(), assetId, 0, contentKey)
        // A Video shows as its player, the media-chrome controller around the <video>
        const playerEl = videoEl.closest("media-controller")
        const shownEl = isVideo ? playerEl : imgEl
        const isCurrent = () => isCurrentImageRequest({ token, openId })

        detailPanel.showAsset({ assetId, isCurrent })
        detailStack.show({ assetId, stack })
        editPanel.showAsset({
            assetId,
            mediaType,
            edit,
            editable,
            refusal: editRefusal,
        })

        // The player leaves the screen until the next Video is ready, so an emptied player never
        // shows in the previous frame
        playbackFailures?.abort()
        unloadVideo(videoEl)
        clearMediaSession()
        playerEl.hidden = true
        if (isVideo) {
            imgEl.removeAttribute("src")
            imgEl.hidden = true
            editStage.clear()
        }

        try {
            if (isVideo) {
                // media-chrome loads lazily, with the first Video
                await Promise.all([
                    setMediaSrcAndWait({ mediaEl, url }),
                    loadMediaChrome(),
                ])

                if (!isCurrent()) {
                    return
                }

                shownEl.hidden = false
                // The size as shown, upright; the stored one stands in for a player that reports none
                const size =
                    videoEl.videoWidth && videoEl.videoHeight
                        ? {
                              width: videoEl.videoWidth,
                              height: videoEl.videoHeight,
                          }
                        : { width, height }
                setAssetDetailSize(size)
                detailPanel.setShownSize(size)
            } else if (
                !(await editStage.showImage({
                    assetId,
                    edit,
                    editable,
                    width,
                    height,
                    url,
                    previewUrl: contentKey && unedited,
                    isOriginalAway,
                    isCurrent,
                }))
            ) {
                return
            }

            if (!isCurrent()) {
                return
            }

            if (!isVideo) {
                editPanel.afterShown(assetId)
            }
            Alpine.store(Const.state.modal).title = title
            loading.value = false

            if (isVideo) {
                // The element is reused across navigation; an unknown duration (NaN) does not loop.
                // A Video is never edited, so its artwork is the original's Preview
                videoEl.loop = videoEl.duration < LOOP_MAX_DURATION_SECONDS
                playbackFailures = new AbortController()
                videoEl.addEventListener(
                    "error",
                    () => showWithoutOriginal(media, isCurrent),
                    { once: true, signal: playbackFailures.signal },
                )
                // Not awaited: the media is shown, whenever playback starts
                playShownVideo({ videoEl, isCurrent })
                describeInMediaSession({
                    videoEl,
                    title,
                    artworkUrl: unedited,
                    play: () => playShownVideo({ videoEl, isCurrent }),
                    previous: currentCell && handleShowPrevious,
                    next: currentCell && handleShowNext,
                })
            }
        } catch (error) {
            if (!isCurrent()) {
                return
            }

            if (isVideo && (await showWithoutOriginal(media, isCurrent))) {
                return
            }
            if (!isCurrent()) {
                return
            }

            console.error("Error loading asset media", error)
            if (!isVideo) {
                editStage.showFailed()
            }
            loading.value = false
            showErrorSnackBar(
                isVideo
                    ? "Could not load the video"
                    : "Could not load the image",
            )
            // What was tried last, which for an image is not always `url` (`editStage.showImage`)
            if (await isOutOfReach(mediaEl.getAttribute("src"))) {
                failed = { media, isCurrent }
            }
        }
    }

    /** Once the Library's files can be reached again: shows the asset on show whose media an outage kept from loading */
    function showMediaAgain() {
        if (failed?.isCurrent()) {
            // Or the stage would take the Edit for one that it cannot draw
            editStage.clear()
            // Safari does not request a URL again that failed, unless it was gone between
            failed.media.imgEl.removeAttribute("src")
            showMedia({ ...failed.media, token: undefined })
        }
        failed = null
    }

    /**
     * For a Video that failed to load, or as it played: where its original has gone since the asset was read, as that of an
     * External asset can at any time, its Preview takes the player's place. Answers whether it has gone.
     */
    async function showWithoutOriginal(media, isCurrent) {
        if (!media.contentKey || !(await isOriginalGone(media.url))) {
            return false
        }
        if (isCurrent()) {
            await showMedia({
                ...media,
                isOriginalAway: true,
                token: undefined,
            })
        }
        return true
    }

    /**
     * Fetches the asset's metadata, then shows its media, unless the request is superseded. The
     * Detail panel empties at once but loads the details only from `showMedia`, so a failed fetch
     * makes a single error. With `entersAtEnd` it shows the last asset of the Stack that this one is the primary of,
     * which only this one's answer names.
     */
    async function loadAssetDetail(
        assetId,
        cellEl,
        { entersAtEnd = false } = {},
    ) {
        const repoId = context.getRepoId()
        const imgEl = document.querySelector("#imageDetailModalContent img")
        const videoEl = document.querySelector("#imageDetailModalContent video")

        if (!imgEl || !videoEl || !isAssetDetailActive()) {
            return
        }

        videoEl.pause()

        const openId = getModalOpenId()
        const token = ++imageRequestToken
        Alpine.store(Const.state.imageDetailLoading).value = true
        detailPanel.showAsset({
            assetId,
            isCurrent: () => isCurrentImageRequest({ token, openId }),
            load: false,
        })
        detailStack.show({ assetId, stack: stackAround(assetId) })

        let assetData
        try {
            const response = await http.get(
                `/htmx/asset/r/${repoId}/modals/asset-detail/${assetId}`,
            )
            assetData = response.data
        } catch (error) {
            if (!isCurrentImageRequest({ token, openId })) {
                return
            }

            console.error("Error loading asset detail", error)
            Alpine.store(Const.state.imageDetailLoading).value = false
            showErrorSnackBar("Could not load the asset")
            return
        }

        if (!assetData || !isCurrentImageRequest({ token, openId })) {
            return
        }

        const stack = assetData.stack ?? null
        if (entersAtEnd && stack) {
            detailStack.show({ assetId, stack })
            await loadAssetDetail(lastMember(stack), cellEl)
            return
        }

        const contentKey = assetData.contentKey ?? null
        await showMedia({
            openId,
            imgEl,
            videoEl,
            mediaType: assetData.asset_type?.media_type,
            url: originalUrl(repoId, assetId, contentKey),
            title: assetData.file_name,
            width: assetData.width,
            height: assetData.height,
            assetId,
            edit: assetData.edit ?? null,
            editable: assetData.editable === true,
            editRefusal: assetData.editRefusal ?? null,
            contentKey,
            isOriginalAway: assetData.originalUnavailable === true,
            stack,
            cellEl,
            token,
        })
    }

    /** The Stack on show where the asset is in it, so that a step within a Stack knows the next before the answer is in */
    function stackAround(assetId) {
        const { stack } = detailStack.shown()
        return stack?.ids.includes(assetId) ? stack : null
    }

    /** Plays or pauses the shown Video; does nothing on an image or while a Video loads (its player is hidden) */
    function togglePlayback() {
        const videoEl = document.querySelector("#imageDetailModalContent video")

        if (
            !isAssetDetailActive() ||
            !videoEl ||
            videoEl.closest("media-controller").hidden
        ) {
            return
        }

        if (!videoEl.paused) {
            videoEl.pause()
            return
        }

        const token = imageRequestToken
        const openId = getModalOpenId()
        playShownVideo({
            videoEl,
            isCurrent: () => isCurrentImageRequest({ token, openId }),
        })
    }

    return {
        currentCellEl,
        handleShowNext,
        handleShowPrevious,
        showStackPrimary,
        showMedia,
        showMediaAgain,
        loadAssetDetail,
        togglePlayback,
    }
}
