import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import {
    cursorHolderOf,
    HEADER_CLASS,
    loadedThumbnails,
    SPACER_CLASS,
} from "./cells.js"
import { stickyHeightOf } from "./sticky-offsets.js"
import { visibleIn } from "./visible-area.js"

let current = null

export function bindVisibleThumbnails({
    fragmentEl,
    assetsElement,
    contentElement,
}) {
    current?.release()
    current = null

    const selectedAssets = Alpine.store(Const.state.selectedAssets)
    selectedAssets.canSelectVisible = false

    if (!assetsElement) {
        return
    }

    const grid = { fragmentEl, assetsElement, contentElement }
    let frame = null

    const update = () => {
        frame ??= requestAnimationFrame(() => {
            frame = null
            const { assetIds, isEverything } = measure(grid)
            selectedAssets.canSelectVisible =
                assetIds.length > 0 && !isEverything
        })
    }

    const listeners = new AbortController()
    const { signal } = listeners
    contentElement.addEventListener("scroll", update, { signal })
    // `load` and `error` do not bubble
    assetsElement.addEventListener("load", update, { capture: true, signal })
    assetsElement.addEventListener("error", update, { capture: true, signal })

    const observer = new ResizeObserver(update)
    observer.observe(contentElement)
    observer.observe(fragmentEl)

    const effect = Alpine.effect(() => {
        selectedAssets.gridVersion
        Alpine.store(Const.state.resultsTotal).count
        update()
    })

    current = {
        ...grid,
        release() {
            cancelAnimationFrame(frame)
            listeners.abort()
            observer.disconnect()
            Alpine.release(effect)
        },
    }
}

export function visibleAssetIds() {
    return current ? measure(current).assetIds : []
}

function measure({ fragmentEl, assetsElement, contentElement }) {
    const paneTop =
        contentElement.getBoundingClientRect().top + contentElement.clientTop

    return visibleIn({
        paneBottom: paneTop + contentElement.clientHeight,
        stickyBottom: paneTop + stickyHeightOf(fragmentEl),
        headers: Array.from(
            assetsElement.querySelectorAll(`.${HEADER_CLASS}`),
            (el) => el.getBoundingClientRect(),
        ),
        thumbnails: Array.from(loadedThumbnails(), (el) => {
            const { top, bottom } = el.getBoundingClientRect()
            return { assetId: el.dataset.assetId, top, bottom }
        }),
        total: Alpine.store(Const.state.resultsTotal).count,
        isPageLeft: Boolean(
            cursorHolderOf(assetsElement) ||
            assetsElement.querySelector(`.${SPACER_CLASS}`),
        ),
    })
}
