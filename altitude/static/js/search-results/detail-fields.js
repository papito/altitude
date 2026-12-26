/**
 * The Fields section of the Detail panel (`htmx/detail_panel_fields`), where each Custom field is a form of its own. A press
 * of a button, a pick in a combobox (which submits its form) and a submit save the field at once, one request at a time for
 * each. The answer is the whole section, of which the saved field alone is taken, so that what is typed in the others stays.
 *
 * Typed text that is not saved is asked about before it would be lost (`beforeLeave`).
 */
import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { focusBack, isLastPressByPointer } from "../common/focus.js"
import { getActiveModalHost, ModalHost } from "../common/modal.js"
import { showErrorSnackBar } from "../common/snackbar.js"
import { allowHttpStatuses, getHttpErrorMessage, http } from "../http/client.js"
import { askToLeave, LeaveChoice } from "./leave-dialog.js"

const SECTION_ID = "detailPanelFields"
const FIELD = `[${Const.attributes.customFieldId}]`

// The field was deleted, or the asset went to the Trash, since the section was read
const STALE = [404, 409]

// How long a leave waits for the saves on their way before it asks about them
const SAVE_SETTLE_MS = 1000

/** `reload` reads the sections of the Detail panel again */
export function createDetailFields({ reload }) {
    // The saves on their way, by their field's element
    const saves = new Map()
    let isLeaving = false

    /** Binds the page-wide listeners once */
    function start() {
        document.addEventListener("click", (event) => {
            const fieldEl = fieldOf(event)
            const buttonEl = fieldEl && event.target.closest("button")
            if (buttonEl?.hasAttribute(Const.attributes.customFieldValue)) {
                press(fieldEl, buttonEl)
            } else if (buttonEl?.hasAttribute(Const.attributes.chipRemove)) {
                remove(fieldEl, buttonEl)
            }
        })
        document.addEventListener("submit", (event) => {
            const fieldEl = fieldOf(event)
            if (fieldEl) {
                event.preventDefault()
                submit(fieldEl)
            }
        })
        document.addEventListener("input", (event) => {
            const fieldEl = fieldOf(event)
            if (fieldEl) {
                markTyped(fieldEl)
            }
        })
        document.addEventListener("reset", (event) => {
            const fieldEl = fieldOf(event)
            if (fieldEl) {
                // The event comes before the text is put back
                setTimeout(() => markTyped(fieldEl))
            }
        })
        window.addEventListener("beforeunload", (event) => {
            if (hasTyped()) {
                event.preventDefault()
                event.returnValue = ""
            }
        })

        // Another dialog in Asset detail's place, as Curation, asks nothing: what is typed is saved, as an Edit is
        Alpine.effect(() => {
            if (!isOpen()) {
                queueMicrotask(saveLeft)
            }
        })
    }

    /** Reset in any case, or the page would ask about a field that is out of sight as it is left */
    function saveLeft() {
        typedEls().forEach((fieldEl) =>
            submit(fieldEl).then(() => fieldEl.reset()),
        )
    }

    function isOpen() {
        return getActiveModalHost() === ModalHost.assetDetail
    }

    function sectionEl() {
        return document.getElementById(SECTION_ID)
    }

    function fieldOf(event) {
        return event.target.closest?.(`#${SECTION_ID} ${FIELD}`)
    }

    function idOf(fieldEl) {
        return fieldEl.getAttribute(Const.attributes.customFieldId)
    }

    function nameOf(fieldEl) {
        return fieldEl.getAttribute(Const.attributes.customFieldName)
    }

    function assetIdOf(ofSectionEl) {
        return ofSectionEl?.getAttribute(Const.attributes.appAssetId)
    }

    function fieldElOf(fieldId, withinEl = sectionEl()) {
        return withinEl?.querySelector(
            `[${Const.attributes.customFieldId}="${CSS.escape(fieldId)}"]`,
        )
    }

    /** Null for a field of buttons */
    function inputOf(fieldEl) {
        return fieldEl.querySelector("input, textarea")
    }

    function isTyped(fieldEl) {
        const inputEl = inputOf(fieldEl)
        // A day that is half typed has no value yet
        return Boolean(
            inputEl &&
            (inputEl.value !== inputEl.defaultValue ||
                inputEl.validity.badInput),
        )
    }

    function typedEls() {
        return [...(sectionEl()?.querySelectorAll(FIELD) ?? [])].filter(isTyped)
    }

    function hasTyped() {
        return typedEls().length > 0
    }

    /** The stylesheet shows the buttons of a field with something typed */
    function markTyped(fieldEl) {
        fieldEl.toggleAttribute(
            Const.attributes.customFieldTyped,
            isTyped(fieldEl),
        )
    }

    function type(fieldEl, text) {
        inputOf(fieldEl).value = text
        markTyped(fieldEl)
    }

    /** A second press clears the field */
    function press(fieldEl, buttonEl) {
        if (buttonEl.getAttribute("aria-pressed") === "true") {
            clear(fieldEl)
        } else {
            put(
                fieldEl,
                buttonEl.getAttribute(Const.attributes.customFieldValue),
            )
        }
    }

    function put(fieldEl, value, options) {
        return save(
            fieldEl,
            (config) =>
                http.put(
                    urlOf(Const.attributes.valueUrl),
                    { fieldId: idOf(fieldEl), value },
                    config,
                ),
            options,
        )
    }

    function remove(fieldEl, buttonEl) {
        const value = buttonEl
            .closest(`[${Const.attributes.optionId}]`)
            .getAttribute(Const.attributes.optionId)

        return save(fieldEl, (config) =>
            http.delete(urlOf(Const.attributes.valueUrl), {
                ...config,
                params: { fieldId: idOf(fieldEl), value },
            }),
        )
    }

    function clear(fieldEl, options) {
        return save(
            fieldEl,
            (config) =>
                http.delete(urlOf(Const.attributes.valuesUrl), {
                    ...config,
                    params: { fieldId: idOf(fieldEl) },
                }),
            options,
        )
    }

    function urlOf(attribute) {
        return sectionEl().getAttribute(attribute)
    }

    /** Saves what is typed; a field emptied of its value is cleared. Resolves to whether that went well */
    async function submit(fieldEl) {
        if (!isTyped(fieldEl)) {
            return true
        }
        if (!fieldEl.reportValidity()) {
            return false
        }
        const inputEl = inputOf(fieldEl)
        if (inputEl.value.trim()) {
            return put(fieldEl, inputEl.value, { sendsTyped: true })
        }
        if (inputEl.defaultValue) {
            return clear(fieldEl, { sendsTyped: true })
        }
        type(fieldEl, "")
        return true
    }

    /** A press while a save of the field is on its way does nothing. Resolves to whether the save went well */
    function save(fieldEl, request, { sendsTyped = false } = {}) {
        if (!saves.has(fieldEl)) {
            saves.set(
                fieldEl,
                send(fieldEl, request, sendsTyped).finally(() =>
                    saves.delete(fieldEl),
                ),
            )
        }
        return saves.get(fieldEl)
    }

    async function send(fieldEl, request, sendsTyped) {
        const byPointer = isLastPressByPointer()
        setBusy(fieldEl, true)

        try {
            const { status, data } = await request({
                validateStatus: allowHttpStatuses(...STALE),
            })
            if (STALE.includes(status)) {
                // A gate's 404, such as for a Library the account lost, is JSON
                reportFailure(fieldEl, data?.error ?? data)
                reload()
                return false
            }
            return showAnswer(fieldEl, data, { sendsTyped, byPointer })
        } catch (error) {
            reportFailure(fieldEl, getHttpErrorMessage(error))
            return false
        } finally {
            setBusy(fieldEl, false)
        }
    }

    /** What is typed meanwhile would be lost with the answer */
    function setBusy(fieldEl, busy) {
        fieldEl.setAttribute("aria-busy", String(busy))
        const inputEl = inputOf(fieldEl)
        if (inputEl) {
            inputEl.readOnly = busy
        }
    }

    function reportFailure(fieldEl, reason) {
        showErrorSnackBar(`Could not save “${nameOf(fieldEl)}”: ${reason}`)
    }

    /** Puts the answered field in the shown one's place, and answers whether the value was taken */
    function showAnswer(fieldEl, html, { sendsTyped, byPointer }) {
        const answerEl = new DOMParser()
            .parseFromString(html, "text/html")
            .getElementById(SECTION_ID)
        const newEl = answerEl && fieldElOf(idOf(fieldEl), answerEl)
        const refusal = newEl?.querySelector(
            `[${Const.attributes.customFieldRefusal}]`,
        )?.textContent

        const shownEl =
            isOpen() && assetIdOf(answerEl) === assetIdOf(sectionEl())
                ? fieldElOf(idOf(fieldEl))
                : null
        if (!shownEl) {
            if (refusal) {
                reportFailure(fieldEl, refusal)
            }
            return !refusal
        }
        if (!newEl) {
            reload()
            return true
        }

        const typed = inputOf(shownEl)?.value
        const keepsTyped = isTyped(shownEl) && (refusal || !sendsTyped)
        const focusedEl = shownEl.contains(document.activeElement)
            ? document.activeElement
            : null
        shownEl.replaceWith(document.adoptNode(newEl))
        if (keepsTyped) {
            type(newEl, typed)
        }
        if (focusedEl) {
            focusBack(sameControlIn(newEl, focusedEl), byPointer, {
                preventScroll: true,
            })
        }
        sectionEl().querySelector(
            `[${Const.attributes.customFieldsStatus}]`,
        ).textContent = refusal ? "" : `Saved “${nameOf(newEl)}”`
        return !refusal
    }

    /** The button of the same value, or the input, also for what has gone from the field, as the remove button of a value */
    function sameControlIn(fieldEl, focusedEl) {
        const attribute = Const.attributes.customFieldValue
        const buttonEls = [...fieldEl.querySelectorAll(`[${attribute}]`)]
        return (
            buttonEls.find(
                (el) =>
                    el.getAttribute(attribute) ===
                    focusedEl.getAttribute(attribute),
            ) ??
            inputOf(fieldEl) ??
            buttonEls[0]
        )
    }

    /**
     * Asked before the asset or the Detail panel leaves the screen: resolves true to go on. With text typed and not saved the
     * warning asks. A leave asked while another is being asked about stays.
     */
    async function beforeLeave() {
        if (isLeaving) {
            return false
        }
        isLeaving = true
        try {
            return await decideLeave()
        } finally {
            isLeaving = false
        }
    }

    async function decideLeave() {
        if (hasTyped() && saves.size > 0) {
            await Promise.race([
                Promise.all(saves.values()),
                new Promise((resolve) => setTimeout(resolve, SAVE_SETTLE_MS)),
            ])
        }
        const fieldEls = typedEls()
        if (fieldEls.length === 0) {
            return true
        }

        const where =
            fieldEls.length === 1
                ? `“${nameOf(fieldEls[0])}”`
                : `${fieldEls.length} fields`
        const choice = await askToLeave({
            message: `Save what you typed in ${where}?`,
        })
        if (choice === LeaveChoice.discard) {
            fieldEls.forEach((fieldEl) => fieldEl.reset())
            return true
        }
        if (choice !== LeaveChoice.save) {
            return false
        }
        const areSaved = await Promise.all(fieldEls.map(submit))
        if (areSaved.every(Boolean)) {
            return true
        }
        sectionEl()?.querySelector("[aria-invalid]")?.focus()
        return false
    }

    /** Called before the sections of the same asset are read in again: the function it returns puts what is typed back */
    function keepTyped() {
        const typed = typedEls().map((fieldEl) => [
            idOf(fieldEl),
            inputOf(fieldEl).value,
        ])

        return () =>
            typed.forEach(([fieldId, text]) => {
                const fieldEl = fieldElOf(fieldId)
                if (fieldEl && inputOf(fieldEl)) {
                    type(fieldEl, text)
                }
            })
    }

    return { start, beforeLeave, hasTyped, keepTyped }
}
