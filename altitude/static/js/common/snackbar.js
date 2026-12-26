import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { focusBack, isLastPressByPointer } from "./focus.js"
import { getActiveTrapContainer, isInModalHost } from "./modal.js"
import { Shortcut, shortcutText } from "./shortcuts.js"
import { isStrayPress } from "./stray-press.js"

const lifetimes = {
    success: 3000,
    info: 6000,
    warning: 6000,
}

const ACTION_LIFETIME_MS = 10000

const icons = {
    success: "fa-check-circle",
    info: "fa-info-circle",
    warning: "fa-exclamation-triangle",
    error: "fa-times-circle",
}

const MAX_KEPT = 3

const BOX_ID = "snackbar"
const LIST_ID = "snackbarList"
const DISMISS_SELECTOR = "[data-app-snackbar-dismiss]"
const ACTION_SELECTOR = "[data-app-snackbar-action]"
const MORE_SELECTOR = "#snackbarMore"

const ANNOUNCER_ATTRIBUTE = "data-app-snackbar-announcer"

const ANNOUNCED_MS = 5000

let lastId = 0

let timer = null

const holds = new Set()

let returnFocusEl = null

let shownId = null
let shownAt = 0

document.addEventListener("visibilitychange", startTimer)

export function createSnackbarStore() {
    return {
        items: [],

        isCut: false,

        isListOpen: false,

        get shown() {
            const item =
                this.items.find(({ type }) => isError(type)) ??
                this.items.at(-1)
            return item ? [item] : []
        },

        get listed() {
            return [...this.items].reverse()
        },

        get hasMore() {
            return this.items.length > 1 || this.isCut || this.isListOpen
        },

        get moreLabel() {
            const waiting = this.items.length - 1
            return waiting > 0 ? `+${waiting}` : "More"
        },

        get moreName() {
            const count = this.items.length
            return count > 1
                ? `Show all ${count} messages`
                : "Show the whole message"
        },

        add(type, message, action = null) {
            console.debug(`Snackbar ${type}: ${message}`)
            stopTimer()

            const kept = this.items.filter((item) => !item.leaving)
            const repeat = kept.find(
                (item) =>
                    !item.action &&
                    !action &&
                    item.type === type &&
                    item.message === message,
            )
            const count = repeat ? repeat.count + 1 : 1
            const keepsPlace =
                repeat && (isError(type) || repeat === kept.at(-1))
            if (keepsPlace) {
                repeat.count = count
                repeat.remaining = lifetimes[type]
            } else {
                const kin = kept.filter(
                    (item) => isError(item.type) === isError(type),
                )
                const replaced =
                    repeat ?? (kin.length === MAX_KEPT ? kin[0] : null)
                if (replaced) {
                    moveFocusOffRow(replaced.id)
                }
                this.items = [
                    ...kept.filter((item) => item !== replaced),
                    {
                        id: ++lastId,
                        type,
                        message,
                        action,
                        count,
                        remaining: action
                            ? ACTION_LIFETIME_MS
                            : lifetimes[type],
                        leaving: false,
                    },
                ]
            }

            startTimer()
            announce(
                type,
                action
                    ? `${message.replace(/\.$/, "")}. ${action.label} is available`
                    : message,
                count,
            )
            return keepsPlace ? repeat.id : lastId
        },

        act(id, event) {
            const item = this.items.find((other) => other.id === id)
            if (!item || item.leaving || isStrayPress(event, shownAt)) {
                return
            }

            this.dismiss(id)
            item.action.run()
        },

        dismiss(id) {
            const item = this.items.find((other) => other.id === id)
            if (!item || item.leaving) {
                return
            }

            stopTimer()
            const remove = () => {
                this.items = this.items.filter((other) => other.id !== id)
            }

            if (this.items.length > 1) {
                moveFocusOffRow(id)
                remove()
                startTimer()
                return
            }

            giveFocusBack()
            document.getElementById(LIST_ID)?.hidePopover()
            if (matchMedia("(prefers-reduced-motion: reduce)").matches) {
                remove()
            } else {
                item.leaving = true
                // Not `transitionend`: a hidden tab may run no transition, and
                // the message would never go.
                setTimeout(remove, exitDuration())
            }
        },

        pause(reason) {
            holds.add(reason)
            startTimer()
        },

        resume(reason) {
            holds.delete(reason)
            startTimer()
        },

        onFocusIn({ currentTarget, relatedTarget, target }) {
            if (relatedTarget && !currentTarget.contains(relatedTarget)) {
                returnFocusEl = relatedTarget
            }
            if (target.matches(":focus-visible")) {
                this.pause("focus")
            }
        },

        onFocusOut({ currentTarget, relatedTarget, target }) {
            if (currentTarget.contains(relatedTarget)) {
                return
            }
            // When the whole window loses focus, `focusout` fires but the
            // element stays the active one.
            if (document.activeElement !== target) {
                returnFocusEl = null
            }
            this.resume("focus")
        },

        onListToggle({ newState }) {
            this.isListOpen = newState === "open"
            startTimer()
        },

        classesOf(item) {
            return { [item.type]: true, leaving: item.leaving }
        },

        iconOf(item) {
            return icons[item.type]
        },

        isRepeated(item) {
            return item.count > 1
        },

        countOf(item) {
            return `×${item.count}`
        },

        actionLabelOf(item) {
            return item.action?.label
        },

        actionTitleOf(item) {
            return item.action?.isUndo && item.id === this.shown[0]?.id
                ? `${item.action.label} (${shortcutText(Shortcut.undoChange)})`
                : null
        },

        syncBox(boxEl) {
            const isOpen = boxEl.matches(":popover-open")
            const [item] = this.shown

            if (!item) {
                // A hidden box fires no `pointerleave`: its hold would stick.
                holds.clear()
                shownId = null
                if (isOpen) {
                    boxEl.hidePopover()
                }
                return
            }

            if (!isOpen) {
                boxEl.showPopover()
            }
            if (item.id !== shownId) {
                shownId = item.id
                shownAt = performance.now()
            }
            if (!item.action) {
                moveFocusOffButton(ACTION_SELECTOR)
            }
            if (!this.hasMore) {
                moveFocusOffButton(MORE_SELECTOR)
            }
        },

        watchText(textEl) {
            this.isCut = false
            // Both heights are rounded, and can differ by 1 with nothing cut.
            const measure = () =>
                (this.isCut = textEl.scrollHeight > textEl.clientHeight + 1)
            // Measuring can show the More button, which resizes the text.
            // In the observer's own callback that is a loop error.
            new ResizeObserver(() => requestAnimationFrame(measure)).observe(
                textEl,
            )
        },
    }
}

export function raiseSnackbar() {
    const boxEl = document.getElementById(BOX_ID)
    if (!boxEl?.matches(":popover-open")) {
        return
    }
    const store = Alpine.store(Const.state.snackbar)
    // Going fullscreen closes the list, but WebKit fires no `toggle` for it.
    store.onListToggle({ newState: "closed" })
    boxEl.hidePopover()

    // A hidden popover leaves the top layer only at the next rendering update.
    // Shown again before that, it stays under the fullscreen element.
    requestAnimationFrame(() =>
        requestAnimationFrame(() => {
            if (store.shown.length && !boxEl.matches(":popover-open")) {
                boxEl.showPopover()
            }
        }),
    )
}

function isError(type) {
    return type === "error"
}

function stopTimer() {
    if (timer) {
        clearTimeout(timer.handle)
        timer.item.remaining -= performance.now() - timer.startedAt
        timer = null
    }
}

function startTimer() {
    stopTimer()

    const store = Alpine.store(Const.state.snackbar)
    const [item] = store?.shown ?? []
    const isHeld = holds.size > 0 || store?.isListOpen || document.hidden
    if (!item || isError(item.type) || item.leaving || isHeld) {
        return
    }

    timer = {
        item,
        startedAt: performance.now(),
        handle: setTimeout(() => store.dismiss(item.id), item.remaining),
    }
}

// Firefox and WebKit fire no `focusout` for a removed element, so the "focus"
// hold would stick if the row went with the focus on it.
function moveFocusOffRow(id) {
    const rowEl = document.activeElement?.closest(
        `[data-app-snackbar-row="${id}"]`,
    )
    if (rowEl) {
        const neighbourEl =
            rowEl.nextElementSibling ?? rowEl.previousElementSibling
        const dismissEl =
            neighbourEl.querySelector(DISMISS_SELECTOR) ?? boxDismissEl()
        dismissEl.focus()
    }
}

// Chrome drops the focus of a button as it is hidden, so this must run before
// Alpine hides it.
function moveFocusOffButton(selector) {
    const focusedEl = document.activeElement
    if (
        focusedEl?.matches(`#${BOX_ID} ${selector}`) &&
        !focusedEl.closest(`#${LIST_ID}`)
    ) {
        focusBack(boxDismissEl(), isLastPressByPointer())
    }
}

function boxDismissEl() {
    return document.querySelector(`#${BOX_ID} ${DISMISS_SELECTOR}`)
}

function giveFocusBack() {
    const boxEl = document.getElementById(BOX_ID)
    if (boxEl?.contains(document.activeElement)) {
        focusBack(returnFocusEl, isLastPressByPointer(), {
            preventScroll: true,
        })
    }
}

function exitDuration() {
    const value = getComputedStyle(document.documentElement).getPropertyValue(
        "--snackbar-exit-duration",
    )
    return parseFloat(value) || 0
}

function announce(type, message, count) {
    const region = findAnnouncer(isError(type) ? "assertive" : "polite")
    if (!region) {
        return
    }

    const paragraph = document.createElement("p")
    paragraph.textContent = count > 1 ? `${message} (×${count})` : message
    // Replacing the text would cut a burst of messages short and leave an equal
    // one unannounced.
    region.append(paragraph)
    setTimeout(() => paragraph.remove(), ANNOUNCED_MS)
}

function findAnnouncer(politeness) {
    const selector = `[${ANNOUNCER_ATTRIBUTE}="${politeness}"]`
    const trapContainer = getActiveTrapContainer()

    // `x-trap.inert` hides everything outside the trap from screen readers, the
    // top-level live region included.
    if (trapContainer) {
        return trapContainer.querySelector(selector)
    }

    const regions = [...document.querySelectorAll(selector)]
    return regions.find((el) => !isInModalHost(el)) ?? null
}

function _showSnackbar({ type = "success", message, action }) {
    const store = Alpine.store(Const.state.snackbar)
    if (!store) {
        console.warn(
            `No snackbar store on this page; dropped ${type}: ${message}`,
        )
        return null
    }

    return store.add(type, message, action)
}

export function pressUndoOnShow() {
    const store = Alpine.store(Const.state.snackbar)
    const [item] = store?.shown ?? []
    if (!item?.action?.isUndo || item.leaving) {
        return false
    }

    store.act(item.id)
    return true
}

export function announcePolitely(message) {
    announce("success", message, 1)
}

export function showSuccessSnackBar(message, action) {
    _showSnackbar({ message, action })
}

export function showInfoSnackBar(message) {
    const id = _showSnackbar({ type: "info", message })
    return () => Alpine.store(Const.state.snackbar)?.dismiss(id)
}

export function showWarningSnackBar(message, action) {
    _showSnackbar({ type: "warning", message, action })
}

export function showErrorSnackBar(message, action) {
    _showSnackbar({ type: "error", message, action })
}
