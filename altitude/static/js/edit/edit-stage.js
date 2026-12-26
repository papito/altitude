import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import {
    getActiveModalHost,
    ModalHost,
    setAssetDetailSize,
} from "../common/modal.js"
import { displayUrl, isOriginalGone } from "../common/content-urls.js"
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
    display: "display",
    canvas: "canvas",
    preview: "preview",
})

export function parseEdit(json) {
    if (!json) {
        return null
    }
    try {
        return JSON.parse(json)
    } catch (error) {
        console.error("The asset's Edit is not JSON", error)
        return null
    }
}

export function isEdited(edit) {
    return Boolean(edit?.edited)
}

export function hasDisplayImage(edit) {
    return (
        isEdited(edit) &&
        edit.renderedVersion === edit.editVersion &&
        edit.rev > 0
    )
}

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

function regionOf(upright, recipe, { wholeFrame = false } = {}) {
    return wholeFrame
        ? frameSize(upright.width, upright.height, recipe)
        : editedSize(upright.width, upright.height, recipe)
}

export function createEditStage({ context, detailPanel }) {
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
        edit,
        editable = false,
        width,
        height,
        url,
        previewUrl = null,
        isOriginalAway = false,
        isCurrent,
    }) {
        if (subject?.url !== url) {
            originalToggled = false
            live = null
            shown = null
            drawFailure = null
            dropDecoded()
        }
        subject = {
            assetId,
            edit,
            editable,
            width,
            height,
            url,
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

    function recipeShown() {
        return (
            live?.recipe ??
            (subject?.edit ? normalize(subject.edit.recipe) : null)
        )
    }

    function showsOriginal() {
        return originalToggled || originalHeld
    }

    function sourceNow() {
        const { edit, isOriginalAway } = subject
        if (isOriginalAway) {
            return hasDisplayImage(edit) && !showsOriginal()
                ? Source.display
                : Source.preview
        }
        if (live || editing) {
            return showsOriginal() && isEdited(edit)
                ? Source.original
                : Source.canvas
        }
        if (!isEdited(edit) || showsOriginal()) {
            return Source.original
        }
        return hasDisplayImage(edit) ? Source.display : Source.canvas
    }

    function serverUpright() {
        const { edit } = subject
        return edit?.uprightWidth > 0 && edit?.uprightHeight > 0
            ? { width: edit.uprightWidth, height: edit.uprightHeight }
            : null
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
        if (source === Source.display) {
            try {
                result = await showInImg(
                    displayUrl(
                        context.getRepoId(),
                        subject.assetId,
                        subject.edit.rev,
                    ),
                    current,
                    { width: subject.edit.width, height: subject.edit.height },
                )
            } catch (error) {
                if (!current()) {
                    return false
                }
                console.warn(
                    "The Display image did not load; the Edit is drawn from the original",
                    error,
                )
                source = subject.isOriginalAway ? Source.preview : Source.canvas
            }
        }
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
            try {
                result = await showInImg(subject.url, current, storedUpright())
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

        const upright =
            source === Source.display ? storedUpright() : result.upright
        const recipe = showsNoEdit(source) ? null : result.recipe
        const options = source === Source.canvas ? (live?.options ?? {}) : {}
        shown = { source, recipe, upright, behind: Boolean(result.behind) }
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
        return {
            size,
            upright: size,
            recipe: subject.edit ? normalize(subject.edit.recipe) : null,
        }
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
        return { size, upright: size, recipe: null }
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

    function dropDecoded() {
        if (!decoded) {
            return
        }
        renderer?.clearSource()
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
            recipeShown() ?? normalize(null),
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

        const recipe = recipeShown() ?? normalize(null)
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
        return { size: region, recipe, upright, behind }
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
        const edited = isEdited(subject?.edit)
        const original = showsOriginal() || (shown && showsNoEdit(shown.source))
        document
            .getElementById(NOTICE_ID)
            ?.toggleAttribute("hidden", !subject?.isOriginalAway)
        document
            .querySelectorAll(`[${Const.attributes.showOriginalToggle}]`)
            .forEach((buttonEl) => {
                buttonEl.hidden = !edited
                buttonEl.setAttribute(
                    "aria-pressed",
                    String(edited && originalToggled),
                )
            })
        document
            .querySelectorAll(`[${Const.attributes.editBadge}]`)
            .forEach((badgeEl) => {
                badgeEl.hidden = !edited
                badgeEl.textContent = original ? "Original" : "Edited"
            })
        document
            .querySelectorAll(`[${Const.attributes.showOriginalKey}]`)
            .forEach((keyEl) => (keyEl.hidden = !edited))
    }

    function showsNoEdit(source) {
        return source === Source.original || source === Source.preview
    }

    function canShowOriginal() {
        return Boolean(subject) && isEdited(subject.edit)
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

    function adoptEdit(assetId, edit, { present = true } = {}) {
        if (subject?.assetId !== assetId) {
            return Promise.resolve(false)
        }
        const uprightLearned =
            !serverUpright() &&
            edit?.uprightWidth > 0 &&
            shown?.source === Source.canvas
        subject = { ...subject, edit }
        if (!present && !uprightLearned) {
            syncControls()
            return Promise.resolve(true)
        }
        return presentAgain()
    }

    function current() {
        return subject
            ? {
                  assetId: subject.assetId,
                  edit: subject.edit,
                  editable: subject.editable,
                  source: shown?.source ?? null,
                  recipe: shown?.recipe ?? null,
                  upright: shown?.upright ?? null,
                  drawFailed: drawFailure !== null,
                  drawRefusal: drawFailure?.refusal ?? null,
                  showsOriginal: showsOriginal(),
                  behindImage: shown?.behind ?? false,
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
        adoptEdit,
        current,
        renderer: rendererOf,
        redraw,
        clear,
    }
}
