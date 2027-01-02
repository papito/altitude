import { placeAnchoredPanel } from "../../common/anchored-panel.js"

const OPEN_MENU_SELECTOR = ".context-menu:popover-open"

const ACTION_SELECTOR = ".actions :is(button, a[href])"

const MENU_KEYS = ["ArrowDown", "ArrowUp", "Home", "End", " "]

export function getContextMenuTrigger(panel) {
    return panel.parentElement?.querySelector(`[popovertarget="${panel.id}"]`)
}

export function closeContextMenu(panel, { reason, returnFocus = false }) {
    if (!panel?.matches(":popover-open")) {
        return false
    }

    console.debug(`Closing context menu ${panel.id}: ${reason}`)

    panel.hidePopover()

    if (returnFocus) {
        getContextMenuTrigger(panel)?.focus()
    }

    return true
}

export function closeOpenContextMenu({
    reason,
    returnFocus = false,
    within = document,
} = {}) {
    return closeContextMenu(within.querySelector(OPEN_MENU_SELECTOR), {
        reason,
        returnFocus,
    })
}

function isInWindow(el) {
    const { top, right, bottom, left } = el.getBoundingClientRect()
    return (
        bottom > 0 &&
        right > 0 &&
        top < window.innerHeight &&
        left < window.innerWidth
    )
}

export function contextMenu() {
    let dialogRequest = null

    return {
        detachOpenListeners: null,

        destroy() {
            dialogRequest = null
            this.detachOpenListeners?.()
        },

        isOpen() {
            return this.$refs.panel.matches(":popover-open")
        },

        staysOpen() {
            return "menuStayOpen" in this.$root.dataset
        },

        close(reason, { returnFocus = false } = {}) {
            closeContextMenu(this.$refs.panel, { reason, returnFocus })
        },

        closeOrFollowTrigger(reason) {
            if (this.staysOpen() && isInWindow(this.$refs.trigger)) {
                this.place()
            } else {
                this.close(reason)
            }
        },

        // `toggle` is queued: placed there, the panel first paints centered
        handleBeforeToggle(event) {
            if (event.newState === "open") {
                this.place()
            }
        },

        handleToggle(event) {
            if (event.newState === "open") {
                console.debug(`Opened context menu ${this.$refs.panel.id}`)
                this.attachOpenListeners()
                this.focusInitialAction()
            } else {
                this.detachOpenListeners?.()
                dialogRequest = null
                this.clearDialog()
            }
        },

        actions() {
            return Array.from(
                this.$refs.panel.querySelectorAll(ACTION_SELECTOR),
            ).filter((actionEl) => !actionEl.disabled)
        },

        isAllDisabled() {
            return (
                this.actions().length === 0 &&
                this.$refs.panel.querySelector(ACTION_SELECTOR) !== null
            )
        },

        focusInitialAction() {
            if (this.isAllDisabled()) {
                this.$refs.panel.focus()
                return
            }

            const actions = this.actions()
            const checked = actions.find(
                (actionEl) => actionEl.getAttribute("aria-checked") === "true",
            )

            ;(checked ?? actions[0])?.focus()
        },

        handleKeydown(event) {
            if (this.isAllDisabled()) {
                if (MENU_KEYS.includes(event.key)) {
                    event.preventDefault()
                }
                return
            }

            const actions = this.actions()
            if (actions.length === 0) {
                return
            }

            const current = actions.indexOf(document.activeElement)
            if (event.key === " " && actions[current]?.matches("a")) {
                event.preventDefault()
                actions[current].click()
                return
            }

            let next
            if (event.key === "ArrowDown") {
                next = (current + 1) % actions.length
            } else if (event.key === "ArrowUp") {
                next = (current - 1 + actions.length) % actions.length
            } else if (event.key === "Home") {
                next = 0
            } else if (event.key === "End") {
                next = actions.length - 1
            } else {
                return
            }

            event.preventDefault()
            actions[next].focus()
        },

        handleActionClick(event) {
            if (this.staysOpen() || !event.target.closest(ACTION_SELECTOR)) {
                return
            }

            this.close("option picked", { returnFocus: true })
        },

        handleFocusOut(event) {
            if (!this.isOpen() || this.$root.contains(event.relatedTarget)) {
                return
            }

            this.close("focus left the menu")
        },

        handleBeforeRequest(event) {
            const ctx = event.detail.ctx

            if (ctx.target === this.$refs.dialog) {
                dialogRequest = ctx
                this.clearDialog()
            }
        },

        handleAfterRequest(event) {
            const ctx = event.detail.ctx

            if (ctx.target !== this.$refs.dialog) {
                return
            }

            if (!this.isOpen() || ctx !== dialogRequest) {
                console.debug(
                    `Dropping dialog response for closed or reopened context menu ${this.$refs.panel.id}`,
                )
                event.preventDefault()
                return
            }

            dialogRequest = null
        },

        handleAfterSettle(event) {
            if (!this.$refs.dialog.contains(event.target)) {
                return
            }

            // Alpine binds the new fragment in a microtask already queued.
            // Shown before that, every switch would slide from off.
            queueMicrotask(() => {
                this.$refs.dialog.hidden = false
                this.place()
            })
        },

        clearDialog() {
            const dialog = this.$refs.dialog
            if (dialog) {
                dialog.replaceChildren()
                dialog.hidden = true
            }
        },

        place() {
            placeAnchoredPanel(this.$refs.panel, this.$refs.trigger, {
                center: this.$root.dataset.menuAlign === "center",
            })
        },

        attachOpenListeners() {
            this.detachOpenListeners?.()

            const onScroll = (event) => {
                if (this.$refs.panel.contains(event.target)) {
                    return
                }

                this.closeOrFollowTrigger("scrolled")
            }
            const onResize = () => this.close("window resized")

            document.addEventListener("scroll", onScroll, {
                capture: true,
                passive: true,
            })
            window.addEventListener("resize", onResize)

            let observer = null
            const observed = [
                document.getElementById("explorer"),
                this.staysOpen() ? this.$refs.panel : null,
            ].filter(Boolean)

            if (observed.length > 0 && window.ResizeObserver) {
                let initialSizeReported = false

                observer = new ResizeObserver(() => {
                    if (!initialSizeReported) {
                        initialSizeReported = true
                        return
                    }

                    this.closeOrFollowTrigger("explorer resized")
                })
                observed.forEach((el) => observer.observe(el))
            }

            this.detachOpenListeners = () => {
                document.removeEventListener("scroll", onScroll, {
                    capture: true,
                })
                window.removeEventListener("resize", onResize)
                observer?.disconnect()
                this.detachOpenListeners = null
            }
        },
    }
}
