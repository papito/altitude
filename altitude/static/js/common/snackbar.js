/**
 * The snackbar: short plain-text outcome messages, one at a time, in the lower left corner of the footer. Errors go
 * first, in the order they came, each until dismissed. Of the others the newest shows, for 3 s (a success), 6 s
 * (information, a warning) or 10 s (one with an action, such as Undo). A message that a newer one interrupts shows
 * again after it, for the time it had left. Only the message on show is timed, and its time pauses while the pointer or
 * keyboard focus is in the box, the list is open or the document is hidden.
 *
 * Three errors and three others are kept; a fourth drops the oldest of its kind. A message equal to a kept one is
 * counted with it (`×n`): the two become the newest message, with its full time again, or for an error keep the first
 * one's place. A message with an action is never counted with another, as each has its own action to run. The box is
 * `popover="manual"` so it paints in the top layer, above the modal hosts and the map. When others wait or the text is
 * cut, its More button opens a list of every message in full.
 *
 * Screen readers hear messages through hidden live regions, not the box. `x-trap.inert` hides
 * everything outside an active trapped host, so while one is active the message goes into that
 * host's regions. On a page without the store, a message is logged and dropped.
 */
import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { focusBack, isLastPressByPointer } from "./focus.js"
import { getActiveTrapContainer, isInModalHost } from "./modal.js"
import { Shortcut, shortcutText } from "./shortcuts.js"
import { isStrayPress } from "./stray-press.js"

// How long a message shows, in ms; an error stays until dismissed
const lifetimes = {
    success: 3000,
    info: 6000,
    warning: 6000,
}

const ACTION_LIFETIME_MS = 10000

// The icon of each type, so a message's type is not given by its color alone
const icons = {
    success: "fa-check-circle",
    info: "fa-info-circle",
    warning: "fa-exclamation-triangle",
    error: "fa-times-circle",
}

// Errors and other messages are counted apart. The server keeps as many changes to undo: keep in sync with
// `Const.Undo.MAX_CHANGES`
const MAX_KEPT = 3

const BOX_ID = "snackbar"
const LIST_ID = "snackbarList"
const DISMISS_SELECTOR = "[data-app-snackbar-dismiss]"
const ACTION_SELECTOR = "[data-app-snackbar-action]"
const MORE_SELECTOR = "#snackbarMore"

// Its value is the politeness: "polite" or "assertive" (errors)
const ANNOUNCER_ATTRIBUTE = "data-app-snackbar-announcer"

// How long an announced message stays in its live region; removals are not announced
const ANNOUNCED_MS = 5000

let lastId = 0

// The running timer, if any: { item, startedAt, handle }
let timer = null

// What pauses the timer: "pointer" or "focus" (an open list or a hidden document does too)
const holds = new Set()

// What had the focus before the box took it
let returnFocusEl = null

// Which message the box shows, and since when
let shownId = null
let shownAt = 0

document.addEventListener("visibilitychange", startTimer)

export function createSnackbarStore() {
    return {
        // The newest last: { id, type, message, action, count, remaining, leaving }. A message fades out only when no
        // other is left, so a `leaving` one is always alone
        items: [],

        isCut: false,

        isListOpen: false,

        // The message on show, if any, as an array for the box's `x-for`
        get shown() {
            const item =
                this.items.find(({ type }) => isError(type)) ??
                this.items.at(-1)
            return item ? [item] : []
        },

        get listed() {
            return [...this.items].reverse()
        },

        // The More button stays while the list is open, as the focus returns to it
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

        /** Answers the message's ID, for `dismiss` */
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

        /**
         * Runs the message's action and dismisses it. The message under the pointer can change just before a press, so
         * a press that was not made for this one does nothing.
         */
        act(id, event) {
            const item = this.items.find((other) => other.id === id)
            if (!item || item.leaving || isStrayPress(event, shownAt)) {
                return
            }

            this.dismiss(id)
            item.action.run()
        },

        /** The next message takes its place at once; the last one fades out */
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
                // Not `transitionend`: a hidden tab may run no transition, and a message must never
                // stay behind as leaving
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

        // Only keyboard focus pauses the timer: after a click the focus stays on the button, and would hold every later
        // message
        onFocusIn({ currentTarget, relatedTarget, target }) {
            // Null too as the window gets the focus back, with the button it had
            if (relatedTarget && !currentTarget.contains(relatedTarget)) {
                returnFocusEl = relatedTarget
            }
            if (target.matches(":focus-visible")) {
                this.pause("focus")
            }
        },

        // Focus moving within the box and its list keeps the hold
        onFocusOut({ currentTarget, relatedTarget, target }) {
            if (currentTarget.contains(relatedTarget)) {
                return
            }
            // It stays the active element where only the window loses the focus
            if (document.activeElement !== target) {
                returnFocusEl = null
            }
            this.resume("focus")
        },

        onListToggle({ newState }) {
            this.isListOpen = newState === "open"
            startTimer()
        },

        // Template bindings, so its expressions stay single calls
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

        // The keys press only the Undo on show, so the waiting ones do not name them
        actionTitleOf(item) {
            return item.action?.isUndo && item.id === this.shown[0]?.id
                ? `${item.action.label} (${shortcutText(Shortcut.undoChange)})`
                : null
        },

        // The box's `x-effect`: a leaving message keeps it open
        syncBox(boxEl) {
            const isOpen = boxEl.matches(":popover-open")
            const [item] = this.shown

            if (!item) {
                // A hidden box fires no `pointerleave`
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

        // Runs once per message, as each has its own text element
        watchText(textEl) {
            this.isCut = false
            // Both heights are rounded, and can differ by 1 with nothing cut
            const measure = () =>
                (this.isCut = textEl.scrollHeight > textEl.clientHeight + 1)
            // Waits a frame, as showing the More button resizes the text again, inside the observer's own callback
            new ResizeObserver(() => requestAnimationFrame(measure)).observe(
                textEl,
            )
        },
    }
}

/**
 * Shows the open box again, moving it to the top of the top layer, above an element that went
 * fullscreen after it. A hidden popover leaves the top layer only at the next rendering update,
 * and one shown again before then keeps its place, so the show waits a frame past the hide.
 */
export function raiseSnackbar() {
    const boxEl = document.getElementById(BOX_ID)
    if (!boxEl?.matches(":popover-open")) {
        return
    }
    const store = Alpine.store(Const.state.snackbar)
    // The browser closes the list as it goes fullscreen, and WebKit fires no `toggle` for it
    store.onListToggle({ newState: "closed" })
    boxEl.hidePopover()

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

/** Stops the timer and keeps the time its message has left */
function stopTimer() {
    if (timer) {
        clearTimeout(timer.handle)
        timer.item.remaining -= performance.now() - timer.startedAt
        timer = null
    }
}

/** Times the message on show, unless something pauses it */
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

// Before a message goes from the list with the focus on its row: Firefox and WebKit fire no `focusout` for a removed element,
// so the "focus" hold would stick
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

// Must run before Alpine hides the box's button, as Chrome drops the focus of a hidden button at once
function moveFocusOffButton(selector) {
    const focusedEl = document.activeElement
    if (
        focusedEl?.matches(`#${BOX_ID} ${selector}`) &&
        !focusedEl.closest(`#${LIST_ID}`)
    ) {
        focusBack(boxDismissEl(), isLastPressByPointer())
    }
}

// It stays for the next message, and comes before those of the list
function boxDismissEl() {
    return document.querySelector(`#${BOX_ID} ${DISMISS_SELECTOR}`)
}

// No scroll, as the user may have scrolled away since
function giveFocusBack() {
    const boxEl = document.getElementById(BOX_ID)
    if (boxEl?.contains(document.activeElement)) {
        focusBack(returnFocusEl, isLastPressByPointer(), {
            preventScroll: true,
        })
    }
}

// `--snackbar-exit-duration`, which is written in ms
function exitDuration() {
    const value = getComputedStyle(document.documentElement).getPropertyValue(
        "--snackbar-exit-duration",
    )
    return parseFloat(value) || 0
}

/**
 * Messages are appended rather than replacing one another, so a burst is announced in full, equal
 * ones included.
 */
function announce(type, message, count) {
    const region = findAnnouncer(isError(type) ? "assertive" : "polite")
    if (!region) {
        return
    }

    const paragraph = document.createElement("p")
    paragraph.textContent = count > 1 ? `${message} (×${count})` : message
    region.append(paragraph)
    setTimeout(() => paragraph.remove(), ANNOUNCED_MS)
}

// Inside the active trapped host, else the top-level one
function findAnnouncer(politeness) {
    const selector = `[${ANNOUNCER_ATTRIBUTE}="${politeness}"]`
    const trapContainer = getActiveTrapContainer()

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

/** Presses the button of the message on show if it is an Undo, and answers whether it did */
export function pressUndoOnShow() {
    const store = Alpine.store(Const.state.snackbar)
    const [item] = store?.shown ?? []
    if (!item?.action?.isUndo || item.leaving) {
        return false
    }

    store.act(item.id)
    return true
}

/** For a message that shows no snackbar, such as what Select all selected */
export function announcePolitely(message) {
    announce("success", message, 1)
}

/** Optional `action`: its button's `label`, `run()`, called at most once, and `isUndo` where it takes a change back */
export function showSuccessSnackBar(message, action) {
    _showSnackbar({ message, action })
}

/**
 * For an action that has only begun or is still to come; a success is for a completed one. Answers a function that dismisses the
 * message early.
 */
export function showInfoSnackBar(message) {
    const id = _showSnackbar({ type: "info", message })
    return () => Alpine.store(Const.state.snackbar)?.dismiss(id)
}

/** Optional `action`, as for a success */
export function showWarningSnackBar(message, action) {
    _showSnackbar({ type: "warning", message, action })
}

/** Optional `action`, as for a success */
export function showErrorSnackBar(message, action) {
    _showSnackbar({ type: "error", message, action })
}
