import { Alpine } from "../lib/alpine.esm.min.js"
import {
    closeModal,
    getActiveModalHost,
    ModalHost,
    takeHeldClose,
} from "../common/modal.js"

const ASSET_PATH = /^\/r\/([^/]+)\/asset\/([^/]+)\/?$/
const PANEL_PARAM = "panel"
const PANEL_OPEN = "open"
const PANEL_ONLY = "only"
// Browsers limit how often a page may call the history API, and stepping
// quickly through assets could exceed that
const URL_DEBOUNCE_MS = 300

function assetInLocation() {
    const match = ASSET_PATH.exec(window.location.pathname)
    return match ? { repoId: match[1], assetId: match[2] } : null
}

function isAssetDetailActive() {
    return getActiveModalHost() === ModalHost.assetDetail
}

export function createDetailUrl({ context }) {
    let following = false
    let ownsEntry = false
    let heldSearchUrl = null
    let wasActive = false
    let replaceTimer = null
    let shownUrl = null

    function start() {
        following = assetInLocation() !== null

        Alpine.effect(() => {
            const isActive = isAssetDetailActive()
            if (wasActive && !isActive) {
                stopFollowing()
            }
            wasActive = isActive
        })

        document.addEventListener("htmx:before:history:update", (event) => {
            if (following) {
                event.preventDefault()
                heldSearchUrl = event.detail.history.path
            }
        })

        // On Back, htmx would fetch the page again and replace the whole body
        document.addEventListener("htmx:before:history:restore", (event) =>
            event.preventDefault(),
        )
        window.addEventListener("popstate", handleTraversal)
    }

    function openAssetInLocation() {
        const asset = assetInLocation()
        if (!asset) {
            return
        }

        htmx.ajax(
            "GET",
            `/htmx/asset/r/${asset.repoId}/modals/asset-detail/${asset.assetId}`,
            { target: "#imageDetailModalContent", swap: "innerHTML" },
        )
    }

    function panelInLocation() {
        return new URLSearchParams(window.location.search).get(PANEL_PARAM)
    }

    function panelOpenInLocation() {
        return assetInLocation()
            ? [PANEL_OPEN, PANEL_ONLY].includes(panelInLocation())
            : null
    }

    function closesEditPanel() {
        return assetInLocation() !== null && panelInLocation() === PANEL_ONLY
    }

    function show({ assetId, panelOpen }) {
        const query = panelOpen ? `?${PANEL_PARAM}=${PANEL_OPEN}` : ""
        const url = `/r/${context.getRepoId()}/asset/${assetId}${query}`

        shownUrl = url
        if (following) {
            clearTimeout(replaceTimer)
            replaceTimer = setTimeout(() => replaceUrl(url), URL_DEBOUNCE_MS)
            return
        }

        following = true
        ownsEntry = true
        heldSearchUrl = null
        history.pushState(null, "", url)
    }

    function replaceUrl(url) {
        history.replaceState(history.state, "", url)
    }

    function stopFollowing() {
        if (!following) {
            return
        }

        following = false
        clearTimeout(replaceTimer)

        if (ownsEntry) {
            history.back()
            return
        }

        replaceUrl(heldSearchUrl ?? `/r/${context.getRepoId()}`)
        heldSearchUrl = null
    }

    function openFailed() {
        if (!isAssetDetailActive()) {
            stopFollowing()
        }
    }

    function handleTraversal() {
        clearTimeout(replaceTimer)

        if (assetInLocation()) {
            if (!isAssetDetailActive()) {
                following = true
                ownsEntry = true
                heldSearchUrl = null
                openAssetInLocation()
            }
            return
        }

        if (following) {
            following = false

            if (!ownsEntry) {
                window.location.reload()
                return
            }

            closeModal()
            takeHeldClose()?.then((closed) => {
                if (!closed && isAssetDetailActive() && shownUrl) {
                    following = true
                    ownsEntry = true
                    history.pushState(null, "", shownUrl)
                }
            })
        }

        if (heldSearchUrl) {
            replaceUrl(heldSearchUrl)
            heldSearchUrl = null
        }
    }

    return {
        start,
        openAssetInLocation,
        panelOpenInLocation,
        closesEditPanel,
        show,
        openFailed,
    }
}
