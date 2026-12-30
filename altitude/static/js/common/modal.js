import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { focusBack, isLastPressByPointer } from "./focus.js"
import { clearMediaSession, unloadVideo } from "./video-playback.js"
import {
    closeOpenContextMenu,
    getContextMenuTrigger,
} from "../alpine/components/context-menu.js"

export const ModalHost = {
    general: "general",
    popover: "popover",
    assetDetail: "assetDetail",
    curation: "curation",
}

const hostContentIds = {
    [ModalHost.general]: "modalContent",
    [ModalHost.popover]: "popoverContent",
    [ModalHost.assetDetail]: "imageDetailModalContent",
    [ModalHost.curation]: "curationModalContent",
}

const hostContainerIds = {
    [ModalHost.general]: "modalContainer",
    [ModalHost.popover]: "popoverDialog",
    [ModalHost.assetDetail]: "imageDetailModalContainer",
    [ModalHost.curation]: "curationModalContainer",
}

const trappedHosts = [
    ModalHost.general,
    ModalHost.assetDetail,
    ModalHost.curation,
]

const dialogHosts = [ModalHost.general, ModalHost.popover]

let lastOpenId = 0

let pendingOpen = null

let returnFocus = null

let openedByPointer = false

let activatingOpenId = null

let openSource = null

let openIsStale = null

export function createModalStore() {
    return {
        activeHost: null,
        title: "",
        openId: 0,

        isActive(host) {
            return this.activeHost === host
        },

        close() {
            closeModal()
        },
    }
}

function modalStore() {
    return Alpine.store(Const.state.modal)
}

export function getActiveModalHost() {
    return modalStore()?.activeHost ?? null
}

export function isModalActive() {
    return getActiveModalHost() !== null
}

export function isModalActiveOrOpening() {
    return isModalActive() || activatingOpenId !== null
}

export function getModalOpenId() {
    return modalStore()?.openId ?? 0
}

export function isModalOpenActive(openId) {
    return (
        getModalOpenId() === openId &&
        (isModalActive() || activatingOpenId === openId)
    )
}

export function onModalClosed(openId, callback) {
    const stop = Alpine.watch(
        () => isModalOpenActive(openId),
        (isActive, wasActive) => {
            if (wasActive && !isActive) {
                stop()
                callback()
            }
        },
    )
}

export function getActiveTrapContainer() {
    const host = getActiveModalHost()
    return trappedHosts.includes(host) ? getContainer(host) : null
}

export function isInDialog(el) {
    return dialogHosts.some((host) => getContainer(host)?.contains(el))
}

export function isInModalHost(el) {
    return Object.values(ModalHost).some((host) =>
        getContainer(host)?.contains(el),
    )
}

export function openModal({
    host,
    title = "",
    focusSelector,
    selectOnFocus = false,
    returnFocusSelector,
}) {
    closeOpenContextMenu({ reason: "dialog opening" })

    const store = modalStore()
    const openId = ++lastOpenId
    store.openId = openId

    const isReplacement =
        !pendingOpen && store.activeHost === host && returnFocus !== null
    if (!isReplacement) {
        returnFocus = {
            opener: pendingOpen?.opener ?? document.activeElement,
            fallbackSelector: returnFocusSelector,
        }
        openedByPointer = pendingOpen?.byPointer ?? isLastPressByPointer()
        openIsStale = pendingOpen?.ctx?.isStale ?? null
        pendingOpen?.ctx?.onOpen?.()
    }
    const anchorId = pendingOpen?.anchorId
    openSource = pendingOpen?.ctx?.sourceElement ?? null
    pendingOpen = null

    console.debug(`Opening ${host} modal "${title}" (open ${openId})`)

    const activate = () => {
        if (activatingOpenId === openId) {
            activatingOpenId = null
        }
        if (store.openId !== openId) {
            return
        }

        store.activeHost = host
        store.title = title

        if (!isReplacement) {
            clearOtherDialogHost(host)
        }

        if (host !== ModalHost.popover) {
            whenHostDisplayed(host, openId, () => {
                if (!isReplacement) {
                    scrollToTop(host)
                }
                placeInitialFocus({ host, focusSelector, selectOnFocus })
            })
            return
        }

        const anchorEl = isReplacement ? null : anchorPopover(anchorId)

        const popoverEl = getContainer(ModalHost.popover)
        // Without `source`, Tab does not go from the anchor into the popover.
        if (!popoverEl.matches(":popover-open")) {
            popoverEl.showPopover(anchorEl ? { source: anchorEl } : undefined)
        }
        if (!isReplacement) {
            scrollToTop(host)
        }
        placeInitialFocus({ host, focusSelector, selectOnFocus })
    }

    const activeHost = store.activeHost
    if (activeHost && activeHost !== host) {
        // `x-trap.inert` clears its aria-hidden marks as it releases. In the
        // same flush as the new host's trap, that would clear its marks too.
        store.activeHost = null
        if (activeHost === ModalHost.popover) {
            hidePopoverHost()
        }
        activatingOpenId = openId
        Alpine.nextTick(activate)
    } else {
        activate()
    }

    return openId
}

export function isOpenStale() {
    const store = modalStore()

    return Boolean(store?.activeHost && store.openId && openIsStale?.())
}

export function getModalOpenSource() {
    return openSource
}

const closeGuards = new Map()
let heldClose = null

export function setCloseGuard(host, guard) {
    closeGuards.set(host, guard)
}

export function takeHeldClose() {
    const held = heldClose
    heldClose = null
    return held
}

export function closeModal() {
    const guard = closeGuards.get(getActiveModalHost())
    const verdict = guard ? guard() : true
    heldClose = verdict === true ? null : Promise.resolve(verdict)
    if (heldClose) {
        return true
    }
    const keepFocus =
        getActiveModalHost() === ModalHost.popover &&
        isOutsidePopoverHost(document.activeElement)
    const closed = releaseActiveHost({ keepFocus })

    if (closed) {
        hidePopoverHost()
    }

    return closed
}

export function bindPopoverHost() {
    const popoverEl = getContainer(ModalHost.popover)
    if (!popoverEl) {
        return
    }

    // Not `toggle`: it is queued, so it would run after the click that
    // dismissed the popover and cancel the dialog that click requests.
    popoverEl.addEventListener("beforetoggle", (event) => {
        if (
            event.newState !== "closed" ||
            getActiveModalHost() !== ModalHost.popover
        ) {
            return
        }

        releaseActiveHost({
            reason: "dismissed by the browser",
            keepFocus: !popoverEl.contains(document.activeElement),
        })
    })

    popoverEl.addEventListener("focusout", (event) => {
        if (
            getActiveModalHost() !== ModalHost.popover ||
            !event.relatedTarget ||
            popoverEl.contains(event.relatedTarget)
        ) {
            return
        }

        releaseActiveHost({ reason: "focus left", keepFocus: true })
        hidePopoverHost()
    })
}

function releaseActiveHost({ reason, keepFocus }) {
    const store = modalStore()
    pendingOpen = null

    if (!store?.activeHost) {
        return false
    }

    console.debug(
        `Closing ${store.activeHost} modal (open ${store.openId})${reason ? `: ${reason}` : ""}`,
    )
    const containerEl = getContainer(store.activeHost)
    containerEl?.querySelectorAll("video").forEach(unloadVideo)
    clearMediaSession()
    if (containerEl?.contains(document.fullscreenElement)) {
        document.exitFullscreen().catch(() => {})
    }
    store.activeHost = null

    const focusTarget = returnFocus
    returnFocus = null
    // The focus trap and the browser's popover each restore focus as they
    // close, and would override a focus set before that.
    if (!keepFocus) {
        Alpine.nextTick(() => restoreFocus(focusTarget))
    }

    return true
}

function clearOtherDialogHost(host) {
    if (!dialogHosts.includes(host)) {
        return
    }

    const other =
        host === ModalHost.general ? ModalHost.popover : ModalHost.general
    const staleEls = [
        ...(document.getElementById(hostContentIds[other])?.children ?? []),
    ]
    const fadeOuts = (getContainer(other)?.getAnimations() ?? []).map(
        (animation) => animation.finished,
    )

    Promise.allSettled(fadeOuts).then(() => {
        staleEls.forEach((el) => el.remove())
    })
}

function scrollToTop(host) {
    for (const el of [
        getContainer(host),
        document.getElementById(hostContentIds[host]),
    ]) {
        if (el) {
            el.scrollTop = 0
        }
    }
}

function hidePopoverHost() {
    const popoverEl = getContainer(ModalHost.popover)
    if (popoverEl?.matches(":popover-open")) {
        popoverEl.hidePopover()
    }
}

function anchorPopover(anchorId) {
    const popoverEl = getContainer(ModalHost.popover)
    const anchorEl = anchorId && document.getElementById(anchorId)

    // The implicit anchor of `showPopover({ source })` is one element, lost
    // when a list rebuild renders the trigger again. A name finds the new one.
    if (anchorEl?.getClientRects().length) {
        popoverEl.style.positionAnchor = `--${anchorId}`
        popoverEl.removeAttribute("data-unanchored")
        return anchorEl
    }

    popoverEl.style.positionAnchor = ""
    popoverEl.setAttribute("data-unanchored", "")
    return null
}

export function setAssetDetailSize({ width, height } = {}) {
    const box = getContainer(ModalHost.assetDetail).querySelector(".modal-box")

    if (width && height) {
        box.style.setProperty("--asset-width", width)
        box.style.setProperty("--asset-height", height)
    } else {
        box.style.removeProperty("--asset-width")
        box.style.removeProperty("--asset-height")
    }
}

function getContainer(host) {
    return document.getElementById(hostContainerIds[host])
}

export function trackModalOpenRequest(event) {
    const host = getModalOpenRequestHost(event)
    if (!host) {
        return false
    }

    const sourceEl = event.detail.ctx.sourceElement
    pendingOpen = {
        ctx: event.detail.ctx,
        host,
        opener: openerOf(sourceEl),
        anchorId: sourceEl?.dataset.appDialogAnchor,
        byPointer: isLastPressByPointer(),
    }

    return true
}

function openerOf(sourceEl) {
    const panel = sourceEl?.closest(".context-menu")
    if (panel) {
        return getContextMenuTrigger(panel)
    }

    const focusedEl = document.activeElement
    const activeHost = getActiveModalHost()
    const dialogEl = dialogHosts.includes(activeHost)
        ? getContainer(activeHost)
        : null
    const replacesDialog =
        returnFocus !== null &&
        (dialogEl?.contains(sourceEl) || dialogEl?.contains(focusedEl))

    return replacesDialog ? returnFocus.opener : focusedEl
}

export function settleModalOpenRequest(event, { onFailure }) {
    const host = getModalOpenRequestHost(event)
    if (!host) {
        return false
    }

    const ctx = event.detail.ctx

    if (pendingOpen?.ctx !== ctx) {
        console.debug(`Ignoring superseded ${host} modal response`)
        event.preventDefault()
        return true
    }

    if (ctx.isStale?.()) {
        console.debug(`Ignoring stale ${host} modal response`)
        pendingOpen = null
        event.preventDefault()
        ctx.onStale?.()
        return true
    }

    if (ctx.response.status >= 400) {
        pendingOpen = null
        onFailure(ctx)
    }

    return true
}

export function expectHeldOpen({ anchorId } = {}) {
    pendingOpen = {
        ctx: null,
        opener: document.activeElement,
        anchorId,
        byPointer: isLastPressByPointer(),
    }
}

export function isModalOpenRequest(event) {
    return getModalOpenRequestHost(event) !== null
}

function getModalOpenRequestHost(event) {
    const target = event.detail.ctx.target

    return (
        Object.keys(hostContentIds).find(
            (host) => target?.id === hostContentIds[host],
        ) ?? null
    )
}

function whenHostDisplayed(host, openId, callback, attempt = 0) {
    const container = getContainer(host)

    if (!isModalOpenActive(openId) || attempt > 100) {
        return
    }

    // `x-show` reveals the host in a later macrotask, and a hidden element
    // cannot take focus.
    if (getComputedStyle(container).display === "none") {
        setTimeout(() => whenHostDisplayed(host, openId, callback, attempt + 1))
        return
    }

    callback()
}

function placeInitialFocus({ host, focusSelector, selectOnFocus }) {
    const content = document.getElementById(hostContentIds[host])
    const focusEl =
        (focusSelector && content.querySelector(focusSelector)) ||
        defaultFocusOf(host)

    focusBack(focusEl, openedByPointer)

    if (selectOnFocus && typeof focusEl.select === "function") {
        focusEl.select()
    }
}

function defaultFocusOf(host) {
    const container = getContainer(host)

    switch (host) {
        case ModalHost.popover:
            return container
        case ModalHost.general:
            // The focus trap pulls focus back from the container around it.
            return container.querySelector("[data-app-dialog-box]")
        default:
            return container.querySelector(".close-modal") || container
    }
}

function restoreFocus({ opener, fallbackSelector } = {}) {
    const declared =
        fallbackSelector && document.querySelector(fallbackSelector)

    focusBack(declared || openerNow(opener), openedByPointer)
}

function openerNow(opener) {
    if (isFocusRestorable(opener)) {
        return opener
    }
    const again = opener?.id && document.getElementById(opener.id)

    return isFocusRestorable(again) ? again : null
}

function isFocusRestorable(el) {
    return Boolean(el && el !== document.body && el.isConnected)
}

function isOutsidePopoverHost(el) {
    return (
        isFocusRestorable(el) && !getContainer(ModalHost.popover).contains(el)
    )
}
