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
import { announceLatestVersion, isVersionInGrid } from "./cell-version.js"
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
    previewUrl,
} from "../common/content-urls.js"

const LOOP_MAX_DURATION_SECONDS = 10

function showVersionNumber({ version = 1 }) {
    document
        .querySelectorAll(`[${Const.attributes.versionBadge}]`)
        .forEach((badgeEl) => {
            badgeEl.hidden = version === 1
            badgeEl.textContent = `Version ${version}`
        })
}

const pendingMediaLoads = new WeakMap()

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

        mediaEl.src = url
    })
}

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
            // media-chrome's own mute would be stored as the user's choice
            videoEl.muted = true
            return playShownVideo({ videoEl, isCurrent })
        }

        console.error("Error playing the video", error)
        showErrorSnackBar("Could not play the video")
    }
}

export function createSearchDetailCoordinator({
    context,
    detailPanel,
    detailStack,
    editStage,
    editPanel,
    detailLeave,
}) {
    let currentCell = null
    let imageRequestToken = 0
    let playbackFailures = null
    let failed = null
    let shown = null
    let reading = null

    function isAssetDetailActive() {
        return getActiveModalHost() === ModalHost.assetDetail
    }

    function currentCellEl() {
        if (currentCell && !currentCell.isConnected) {
            currentCell = cellsOf(assetIdOf(currentCell))[0] ?? currentCell
        }
        return currentCell?.isConnected ? currentCell : null
    }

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

    function showCell(cellEl, { back }) {
        currentCell = cellEl
        loadAssetDetail(assetIdOf(cellEl), cellEl, {
            entersAtEnd:
                back && detailStack.showsMembers() && isStackCell(cellEl),
        })
    }

    async function mayLeave() {
        return (
            isAssetDetailActive() &&
            (await detailLeave.beforeLeave()) &&
            isAssetDetailActive()
        )
    }

    async function step({ direction, loadBeyond = null }) {
        if (!(await mayLeave())) {
            return
        }

        const openId = getModalOpenId()
        const cellEl = currentCellEl()
        const back = direction === "previousElementSibling"
        const memberId = memberBeside({
            ...detailStack.shown(),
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

    async function showMember(assetId) {
        const byPointer = isLastPressByPointer()
        if (!(await mayLeave())) {
            return
        }

        focusBack(
            document.querySelector(`[${Const.attributes.detailPanelToggle}]`),
            byPointer,
        )
        loadAssetDetail(assetId, cellsOf(assetId)[0] ?? currentCellEl())
    }

    function isCurrentImageRequest({ token, openId }) {
        return token === imageRequestToken && isModalOpenActive(openId)
    }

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
            latestVersion = null,
            editable = false,
            editRefusal = null,
            fileKey = "",
            isExternal = false,
            isOriginalAway = false,
            stack = null,
            cellEl = null,
            token = ++imageRequestToken,
        } = media
        const loading = Alpine.store(Const.state.imageDetailLoading)
        currentCell = cellEl
        loading.value = true

        const isVideo = mediaType === "video" && !isOriginalAway
        const mediaEl = isVideo ? videoEl : imgEl
        const preview = previewUrl(context.getRepoId(), assetId, fileKey)
        const playerEl = videoEl.closest("media-controller")
        const shownEl = isVideo ? playerEl : imgEl
        const isCurrent = () => isCurrentImageRequest({ token, openId })
        if (latestVersion && !isVersionInGrid({ assetId, fileKey })) {
            announceLatestVersion({ assetId, latest: latestVersion })
        }
        shown = { media, isCurrent }

        showVersionNumber(latestVersion ?? {})
        detailPanel.showAsset({ assetId, isCurrent })
        detailStack.show({ assetId, stack })
        editPanel.showAsset({
            assetId,
            latestVersion,
            editable,
            refusal: editRefusal,
        })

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
                await Promise.all([
                    setMediaSrcAndWait({ mediaEl, url }),
                    loadMediaChrome(),
                ])

                if (!isCurrent()) {
                    return
                }

                shownEl.hidden = false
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
                    latestVersion,
                    width,
                    height,
                    url,
                    previewUrl: isExternal ? preview : null,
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
                videoEl.loop = videoEl.duration < LOOP_MAX_DURATION_SECONDS
                playbackFailures = new AbortController()
                videoEl.addEventListener(
                    "error",
                    () => showWithoutOriginal(media, isCurrent),
                    { once: true, signal: playbackFailures.signal },
                )
                playShownVideo({ videoEl, isCurrent })
                describeInMediaSession({
                    videoEl,
                    title,
                    artworkUrl: preview,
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
            if (await isOutOfReach(mediaEl.getAttribute("src"))) {
                failed = { media, isCurrent }
            }
        }
    }

    function showMediaAgain() {
        if (failed?.isCurrent()) {
            editStage.clear()
            // Safari does not request a failed URL again while `src` holds it
            failed.media.imgEl.removeAttribute("src")
            showMedia({ ...failed.media, token: undefined })
        }
        failed = null
    }

    function showLatestVersion({ assetId, latest }) {
        if (reading?.assetId === assetId && isCurrentImageRequest(reading)) {
            reading.again()
            return
        }
        if (shown?.media.assetId !== assetId || !shown.isCurrent()) {
            return
        }
        showMedia({
            ...shown.media,
            url: latest.shownUrl,
            title: latest.fileName,
            width: latest.width,
            height: latest.height,
            fileKey: latest.fileKey,
            latestVersion: latest,
            cellEl: currentCell,
            token: undefined,
        })
        detailPanel.reload()
    }

    async function showWithoutOriginal(media, isCurrent) {
        if (!media.isExternal || !(await isOriginalGone(media.url))) {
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

        reading = {
            assetId,
            token,
            openId,
            again: () => loadAssetDetail(assetId, cellEl, { entersAtEnd }),
        }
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

            reading = null
            console.error("Error loading asset detail", error)
            Alpine.store(Const.state.imageDetailLoading).value = false
            showErrorSnackBar("Could not load the asset")
            return
        }

        if (!assetData || !isCurrentImageRequest({ token, openId })) {
            return
        }

        reading = null
        const stack = assetData.stack ?? null
        if (entersAtEnd && stack) {
            detailStack.show({ assetId, stack })
            await loadAssetDetail(lastMember(stack), cellEl)
            return
        }

        await showMedia({
            openId,
            imgEl,
            videoEl,
            mediaType: assetData.asset_type?.media_type,
            url: assetData.shownUrl,
            title: assetData.file_name,
            width: assetData.width,
            height: assetData.height,
            assetId,
            latestVersion: assetData.latestVersion ?? null,
            editable: assetData.editable === true,
            editRefusal: assetData.editRefusal ?? null,
            fileKey: assetData.file_key,
            isExternal: Boolean(assetData.external_folder_id),
            isOriginalAway: assetData.originalUnavailable === true,
            stack,
            cellEl,
            token,
        })
    }

    function stackAround(assetId) {
        const { stack } = detailStack.shown()
        return stack?.ids.includes(assetId) ? stack : null
    }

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
        showMember,
        showMedia,
        showMediaAgain,
        showLatestVersion,
        loadAssetDetail,
        togglePlayback,
    }
}
