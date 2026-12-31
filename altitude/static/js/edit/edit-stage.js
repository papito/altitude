import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import {
    getActiveModalHost,
    ModalHost,
    setAssetDetailSize,
} from "../common/modal.js"
import { isOriginalGone } from "../common/content-urls.js"
import { setMediaSrcAndWait } from "../search-results/detail-navigator.js"
import { editedSize, frameSize, outputSize } from "./geometry.js"
import { isIdentity, normalize } from "./recipe.js"
import { createRenderer, decodeUpright } from "./renderer.js"

const ORIENTATION_REFUSAL =
    "This browser displays the photo at a different orientation. Editing is unavailable."

const GONE_REFUSAL = "The original of this asset is unavailable"

const CANVAS_ID = "editCanvas"
const STAGE_ID = "imageDetailStage"
const NOTICE_ID = "originalUnavailable"
const RESIZE_SETTLE_MS = 150

export const Source = Object.freeze({
    original: "original",
    canvas: "canvas",
    preview: "preview",
})

function isTallInPreview(img) {
    const { naturalWidth: side } = img
    const canvas = document.createElement("canvas")
    canvas.width = canvas.height = side
    const pixels = canvas.getContext("2d")
    pixels.drawImage(img, 0, 0)
    const isClear = (x, y) => pixels.getImageData(x, y, 1, 1).data[3] === 0
    const middle = Math.floor(side / 2)
    const [atTheSide, atTheTop] = [isClear(0, middle), isClear(middle, 0)]

    return atTheSide === atTheTop ? null : atTheSide
}

export function uprightOf(version) {
    return version?.uprightWidth > 0 && version?.uprightHeight > 0
        ? { width: version.uprightWidth, height: version.uprightHeight }
        : null
}

function regionOf(upright, recipe, { wholeFrame = false } = {}) {
    return wholeFrame
        ? frameSize(upright.width, upright.height, recipe)
        : editedSize(upright.width, upright.height, recipe)
}

export function createEditStage({ detailPanel }) {
    let subject = null
    let originalToggled = false
    let originalHeld = false
    let editing = false
    let live = null
    let decoded = null
    let renderer = null
    let shown = null
    let drawFailure = null
    let presentToken = 0
    let latest = Promise.resolve(false)
    let resizeTimer = 0
    let resizeObserver = null

    function start() {
        document.addEventListener("click", (event) => {
            if (
                event.target instanceof Element &&
                event.target.closest(`[${Const.attributes.showOriginalToggle}]`)
            ) {
                toggleShowOriginal()
            }
        })
        // A key released while the window has no focus sends no keyup
        window.addEventListener("blur", () => holdOriginal(false))
        let wasActive = false
        Alpine.effect(() => {
            const active = getActiveModalHost() === ModalHost.assetDetail
            if (wasActive && !active) {
                queueMicrotask(clear)
            }
            wasActive = active
        })
        syncControls()
    }

    function attach(fragmentEl) {
        renderer?.destroy()
        renderer = null
        shown = null
        resizeObserver?.disconnect()
        const stageEl = fragmentEl.querySelector(`#${STAGE_ID}`)
        if (stageEl && "ResizeObserver" in window) {
            resizeObserver = new ResizeObserver(redrawWhenSettled)
            resizeObserver.observe(stageEl)
        }
    }

    function canvasEl() {
        return document.getElementById(CANVAS_ID)
    }

    function imgEl() {
        return document.querySelector(`#${STAGE_ID} img`)
    }

    function showImage({
        assetId,
        latestVersion = null,
        width,
        height,
        url,
        originalUrl = null,
        previewUrl = null,
        isOriginalAway = false,
        isCurrent,
    }) {
        if (subject?.url !== url) {
            originalToggled = false
            live = null
            shown = null
            drawFailure = null
            dropDecoded({ keepsDrawing: subject?.assetId === assetId })
        }
        subject = {
            assetId,
            latestVersion,
            width,
            height,
            url,
            originalUrl,
            previewUrl,
            isOriginalAway,
            isCurrent,
        }
        present()
        return settled(isCurrent)
    }

    async function settled(isCurrent) {
        for (;;) {
            const awaited = latest
            try {
                await awaited
            } catch (error) {
                if (awaited === latest && isCurrent()) {
                    throw error
                }
            }
            if (awaited === latest || !isCurrent()) {
                return isCurrent()
            }
        }
    }

    function presentAgain() {
        if (!subject) {
            return Promise.resolve(false)
        }
        const { isCurrent } = subject
        present()
        return settled(isCurrent).catch((error) => {
            console.error("Could not show the asset's image", error)
            return false
        })
    }

    function showsOriginal() {
        return canShowOriginal() && (originalToggled || originalHeld)
    }

    function sourceNow() {
        if (subject.isOriginalAway) {
            return Source.preview
        }
        return live || editing ? Source.canvas : Source.original
    }

    function serverUpright() {
        return uprightOf(subject.latestVersion)
    }

    function storedUpright() {
        return (
            serverUpright() ?? { width: subject.width, height: subject.height }
        )
    }

    function checkOrientation(bitmap) {
        const expected = serverUpright()
        if (
            expected &&
            expected.width !== expected.height &&
            bitmap.width === expected.height &&
            bitmap.height === expected.width
        ) {
            const error = new Error(
                `The browser decoded the original as ${bitmap.width} × ${bitmap.height}, a quarter turn from the server's ` +
                    `upright ${expected.width} × ${expected.height}`,
            )
            error.refusal = ORIENTATION_REFUSAL
            throw error
        }
    }

    function present() {
        const token = ++presentToken
        latest = presentNow(token)
        return latest
    }

    async function presentNow(token) {
        const current = () =>
            token === presentToken && subject !== null && subject.isCurrent()
        if (!subject) {
            return false
        }
        syncControls()

        let source = sourceNow()
        let result = null
        if (source === Source.canvas && current()) {
            try {
                result = await showInCanvas(current)
            } catch (error) {
                if (!current()) {
                    return false
                }
                console.warn(
                    "The Edit could not be drawn; the original is shown",
                    error,
                )
                drawFailure = error
                source = Source.original
            }
        }
        if (source === Source.original && current()) {
            const url = showsOriginal() ? subject.originalUrl : subject.url
            try {
                result = await showInImg(url, current, storedUpright())
            } catch (error) {
                const isGone =
                    subject?.previewUrl && (await isOriginalGone(subject.url))
                if (!current()) {
                    return false
                }
                if (!isGone) {
                    throw error
                }
                subject.isOriginalAway = true
                source = Source.preview
            }
        }
        if (source === Source.preview && current()) {
            result = await showPreview(current)
        }

        if (!result || !current()) {
            return false
        }

        const { upright, recipe = null } = result
        const options = source === Source.canvas ? (live?.options ?? {}) : {}
        shown = { source, recipe, upright }
        setAssetDetailSize(result.size)
        detailPanel.setShownSize({
            ...upright,
            edit:
                recipe && !isIdentity(recipe)
                    ? {
                          recipe,
                          ...editedSize(upright.width, upright.height, recipe),
                      }
                    : null,
            highlights: !options.wholeFrame,
        })
        syncControls()
        return true
    }

    async function showInImg(url, current, fallback) {
        const img = imgEl()
        await setMediaSrcIfNew(img, url)
        if (!current()) {
            return null
        }
        canvasEl()?.setAttribute("hidden", "")
        img.hidden = false
        const size =
            img.naturalWidth && img.naturalHeight
                ? { width: img.naturalWidth, height: img.naturalHeight }
                : fallback
        return { size, upright: size }
    }

    async function showPreview(current) {
        const stored = storedUpright()
        const result = await showInImg(subject.previewUrl, current, stored)
        if (!result) {
            return null
        }
        const isTall = isTallInPreview(imgEl())
        const size =
            isTall !== null && isTall !== stored.height > stored.width
                ? { width: stored.height, height: stored.width }
                : stored
        return { size, upright: size }
    }

    function showFailed() {
        canvasEl()?.setAttribute("hidden", "")
        imgEl().hidden = false
        setAssetDetailSize(storedUpright())
    }

    function decodedOriginal() {
        const { url } = subject
        if (decoded?.url !== url) {
            dropDecoded()
            decoded = {
                url,
                bitmap: fetch(url, { credentials: "same-origin" })
                    .then((response) => {
                        if (!response.ok) {
                            const error = new Error(
                                `The original answered ${response.status}`,
                            )
                            if (response.status === 404) {
                                error.refusal = GONE_REFUSAL
                            }
                            throw error
                        }
                        return response.blob()
                    })
                    .then(decodeUpright),
            }
            const attempt = decoded
            attempt.bitmap.catch(() => {
                if (decoded === attempt) {
                    decoded = null
                }
            })
        }
        return decoded.bitmap
    }

    function dropDecoded({ keepsDrawing = false } = {}) {
        if (!decoded) {
            return
        }
        if (!keepsDrawing) {
            renderer?.clearSource()
        }
        decoded.bitmap.then((bitmap) => bitmap.close()).catch(() => {})
        decoded = null
    }

    function outputFor(region) {
        const stage = document.getElementById(STAGE_ID)?.getBoundingClientRect()
        if (!stage) {
            return null
        }
        const width = Math.min(
            stage.width,
            (stage.height * region.width) / region.height,
        )
        const height = (width * region.height) / region.width
        const devicePixels = Math.ceil(
            Math.max(width, height) * (window.devicePixelRatio || 1),
        )
        return devicePixels > 0
            ? outputSize(region.width, region.height, devicePixels)
            : null
    }

    async function drawCanvas(bitmap, current) {
        checkOrientation(bitmap)
        const upright = { width: bitmap.width, height: bitmap.height }
        const fitFor = regionOf(
            upright,
            live?.recipe ?? normalize(null),
            live?.options,
        )
        setAssetDetailSize(fitFor)
        const fitOutput = outputFor(fitFor)
        if (fitOutput) {
            await renderer.setSource(bitmap, {
                longEdge: Math.ceil(
                    (Math.max(upright.width, upright.height) *
                        Math.max(fitOutput.width, fitOutput.height)) /
                        Math.max(fitFor.width, fitFor.height),
                ),
            })
        }
        if (!current()) {
            return null
        }

        const recipe = live?.recipe ?? normalize(null)
        const options = live?.options ?? {}
        const region = regionOf(upright, recipe, options)
        setAssetDetailSize(region)
        const output = outputFor(region)
        if (output) {
            renderer.render(recipe, { ...output, ...options })
        }
        let behind = isBehindImage(recipe, options)
        if (behind) {
            try {
                await setMediaSrcIfNew(imgEl(), subject.url)
            } catch (error) {
                if (!current()) {
                    return null
                }
                console.warn(
                    "The original did not load; the canvas shows the Edit",
                    error,
                )
                behind = false
            }
            if (!current()) {
                return null
            }
        }
        const canvas = canvasEl()
        imgEl().hidden = !behind
        canvas.toggleAttribute(Const.attributes.editCanvasBehind, behind)
        if (output) {
            canvas.hidden = false
        }
        return { size: region, recipe, upright }
    }

    function isBehindImage(recipe, options) {
        // Browsers color-manage an <img> but take the canvas's values as sRGB,
        // so an unedited photo drawn on the canvas would change color
        return (
            isIdentity(recipe) &&
            !options.wholeFrame &&
            (options.split ?? null) === null &&
            !options.changing
        )
    }

    async function setMediaSrcIfNew(img, url) {
        if (!(
            img.getAttribute("src") === url &&
            img.complete &&
            img.naturalWidth
        )) {
            await setMediaSrcAndWait({ mediaEl: img, url })
        }
    }

    async function showInCanvas(current) {
        const bitmap = await decodedOriginal()
        if (!current()) {
            return null
        }
        const canvas = canvasEl()
        if (!canvas) {
            throw new Error("The stage has no canvas")
        }
        if (!renderer) {
            renderer = createRenderer(canvas, { onRestored: redraw })
        }
        return drawCanvas(bitmap, current)
    }

    async function redraw() {
        if (
            !renderer ||
            !subject ||
            shown?.source !== Source.canvas ||
            !decoded
        ) {
            return
        }
        const token = presentToken
        const current = () =>
            token === presentToken && subject !== null && subject.isCurrent()
        try {
            await drawCanvas(await decoded.bitmap, current)
        } catch (error) {
            console.warn("The Edit could not be drawn again", error)
        }
    }

    function redrawWhenSettled() {
        clearTimeout(resizeTimer)
        resizeTimer = setTimeout(redraw, RESIZE_SETTLE_MS)
    }

    function syncControls() {
        const offered = canShowOriginal()
        document
            .getElementById(NOTICE_ID)
            ?.toggleAttribute("hidden", !subject?.isOriginalAway)
        document
            .querySelectorAll(`[${Const.attributes.showOriginalToggle}]`)
            .forEach((buttonEl) => {
                buttonEl.hidden = !offered
                buttonEl.setAttribute(
                    "aria-pressed",
                    String(offered && originalToggled),
                )
            })
        document
            .querySelectorAll(`[${Const.attributes.showOriginalKey}]`)
            .forEach((keyEl) => (keyEl.hidden = !offered))
    }

    function canShowOriginal() {
        return Boolean(subject?.originalUrl)
    }

    function toggleShowOriginal() {
        if (!canShowOriginal()) {
            return
        }
        originalToggled = !originalToggled
        presentAgain()
    }

    function releaseShowOriginal() {
        originalToggled = false
        syncControls()
    }

    function holdOriginal(held) {
        if (originalHeld === held) {
            return
        }
        originalHeld = held
        if (canShowOriginal()) {
            presentAgain()
        }
    }

    function setEditing(open, { present = true } = {}) {
        editing = open
        if (!open) {
            live = null
        }
        return present ? presentAgain() : Promise.resolve(false)
    }

    function setLive(recipe, options = {}) {
        live = recipe ? { recipe: normalize(recipe), options } : null
        originalToggled = false
        return presentAgain()
    }

    function current() {
        return subject
            ? {
                  source: shown?.source ?? null,
                  recipe: shown?.recipe ?? null,
                  upright: shown?.upright ?? null,
                  drawFailed: drawFailure !== null,
                  drawRefusal: drawFailure?.refusal ?? null,
                  showsOriginal: showsOriginal(),
              }
            : null
    }

    function rendererOf() {
        return renderer
    }

    function clear() {
        canvasEl()?.setAttribute("hidden", "")
        canvasEl()?.removeAttribute(Const.attributes.editCanvasBehind)
        presentToken++
        latest = Promise.resolve(false)
        subject = null
        shown = null
        live = null
        drawFailure = null
        originalToggled = false
        originalHeld = false
        dropDecoded()
        syncControls()
    }

    return {
        start,
        attach,
        showImage,
        showFailed,
        toggleShowOriginal,
        releaseShowOriginal,
        holdOriginal,
        setEditing,
        setLive,
        current,
        renderer: rendererOf,
        redraw,
        clear,
    }
}
