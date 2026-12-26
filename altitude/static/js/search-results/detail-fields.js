/**
 * The Fields section of the Detail panel (`htmx/detail_panel_fields`), where each Custom field is a form of its own. A press
 * of a button, a pick in a combobox (which submits its form) and a submit each save the field at once. The saves of one field
 * take turns, in the order they were made, and its input can be typed in all the while.
 *
 * Where the values of a field are chips, a submit takes the text out of the input, which is then free for the next one. A text
 * that could not be saved is put back, or named in the snackbar where another has been typed by then.
 *
 * The answer is the whole section, of which the saved field alone is taken, and its parts replaced around the input. What is
 * not saved is asked about before it would be lost (`beforeLeave`).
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

// The most of a text that a message quotes
const MAX_QUOTED_LENGTH = 60

/** `reload` reads the sections of the Detail panel again, and `onSaved` is called after each save, on show by then or not */
export function createDetailFields({ reload, onSaved }) {
    // The saves on their way or waiting for their turn, in the order they were made (`save`)
    const saves = new Set()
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
            if (saves.size > 0 || typedEls().length > 0) {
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

    /** What fails to be saved is told in the snackbar. Reset, as the page would ask about a field that is out of sight */
    function saveLeft() {
        typedEls().forEach((fieldEl) => {
            submit(fieldEl)
            fieldEl.reset()
        })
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

    /** The texts of the asset on show that were sent, or are to be, and not answered yet */
    function textsOnTheirWay() {
        return [...saves].filter(
            (save) =>
                save.text !== null &&
                !save.isDropped &&
                save.assetId === assetIdOf(sectionEl()),
        )
    }

    function hasUnsaved() {
        return typedEls().length > 0 || textsOnTheirWay().length > 0
    }

    /** The stylesheet shows the buttons of a field with something typed. One that hides with the focus gives it to the input */
    function markTyped(fieldEl) {
        fieldEl.toggleAttribute(
            Const.attributes.customFieldTyped,
            isTyped(fieldEl),
        )
        const focusedEl = document.activeElement
        if (fieldEl.contains(focusedEl) && !focusedEl.checkVisibility()) {
            focusBack(inputOf(fieldEl), isLastPressByPointer(), {
                preventScroll: true,
            })
        }
    }

    /** The part of the field that an answer replaces: `values`, `buttons`, `link` or `refusal` */
    function partOf(fieldEl, name) {
        return fieldEl.querySelector(
            `[${Const.attributes.customFieldPart}="${name}"]`,
        )
    }

    function type(fieldEl, text) {
        inputOf(fieldEl).value = text
        markTyped(fieldEl)
    }

    /** A second press clears the field, as the field is when the press has its turn */
    function press(fieldEl, buttonEl) {
        const value = buttonEl.getAttribute(Const.attributes.customFieldValue)
        const wasPressed = buttonEl.getAttribute("aria-pressed") === "true"
        const put = putOf(fieldEl, value)
        const clear = clearOf(fieldEl)

        showRefusal(fieldEl, "")
        save(fieldEl, (config, shownEl) => {
            const nowEl = shownEl && buttonOf(shownEl, value)
            const isPressed = nowEl
                ? nowEl.getAttribute("aria-pressed") === "true"
                : wasPressed
            return isPressed ? clear(config) : put(config)
        })
    }

    function remove(fieldEl, buttonEl) {
        const url = urlOf(Const.attributes.valueUrl)
        const params = {
            fieldId: idOf(fieldEl),
            value: buttonEl
                .closest(`[${Const.attributes.optionId}]`)
                .getAttribute(Const.attributes.optionId),
        }
        save(fieldEl, (config) => http.delete(url, { ...config, params }))
    }

    function putOf(fieldEl, value) {
        const url = urlOf(Const.attributes.valueUrl)
        const body = { fieldId: idOf(fieldEl), value }
        return (config) => http.put(url, body, config)
    }

    function clearOf(fieldEl) {
        const url = urlOf(Const.attributes.valuesUrl)
        const params = { fieldId: idOf(fieldEl) }
        return (config) => http.delete(url, { ...config, params })
    }

    function urlOf(attribute) {
        return sectionEl().getAttribute(attribute)
    }

    /** Saves what is typed; a field emptied of its value is cleared */
    function submit(fieldEl) {
        if (!isTyped(fieldEl) || !fieldEl.reportValidity()) {
            return
        }
        const text = inputOf(fieldEl).value
        const isBlank = !text.trim()
        showRefusal(fieldEl, "")
        if (partOf(fieldEl, "values")) {
            empty(fieldEl)
            if (isBlank) {
                return
            }
        }
        save(fieldEl, isBlank ? clearOf(fieldEl) : putOf(fieldEl, text), text)
    }

    function empty(fieldEl) {
        type(fieldEl, "")
        const inputEl = inputOf(fieldEl)
        // The next day is typed from its first part again
        if (inputEl.type === "date" && inputEl === document.activeElement) {
            inputEl.blur()
            inputEl.focus({ preventScroll: true })
        }
    }

    /**
     * Has `request` sent once the field's earlier saves are answered. It is called with the HTTP client's config and the field
     * as it is on show then, if it is. `text` is what was typed, for a submit alone.
     */
    function save(fieldEl, request, text = null) {
        const made = {
            assetId: assetIdOf(sectionEl()),
            fieldId: idOf(fieldEl),
            name: nameOf(fieldEl),
            text,
            // The user discarded it: it is not sent if it still waits, and a failure is not told
            isDropped: false,
        }
        const earlier = [...saves].findLast(
            ({ assetId, fieldId }) =>
                assetId === made.assetId && fieldId === made.fieldId,
        )
        made.done = Promise.resolve(earlier?.done)
            .then(() => send(made, request))
            .finally(() => saves.delete(made))
        saves.add(made)
    }

    async function send(made, request) {
        if (made.isDropped) {
            return
        }
        try {
            const config = {
                validateStatus: allowHttpStatuses(...STALE),
                timeout: Const.http.requestTimeoutMs,
            }
            const { status, data } = await request(config, shownElOf(made))
            if (STALE.includes(status)) {
                // A gate's 404, such as for a Library the account lost, is JSON
                reportFailure(made, data?.error ?? data)
                if (shownElOf(made)) {
                    reload()
                }
                return
            }
            showAnswer(made, data)
        } catch (error) {
            reportFailure(made, getHttpErrorMessage(error))
        }
    }

    /** The field on show that the save is of: none once Asset detail closed or shows another asset */
    function shownElOf({ assetId, fieldId }) {
        return isOpen() && assetIdOf(sectionEl()) === assetId
            ? fieldElOf(fieldId)
            : null
    }

    function reportFailure(made, reason) {
        if (made.isDropped) {
            return
        }
        const isKept = made.text === null || putBack(made)
        const what = isKept ? "" : `“${quoted(made.text)}” in `
        showErrorSnackBar(`Could not save ${what}“${made.name}”: ${reason}`)
    }

    function quoted(text) {
        return text.length > MAX_QUOTED_LENGTH
            ? `${text.slice(0, MAX_QUOTED_LENGTH)}…`
            : text
    }

    /** Answers whether the input has the text that was not saved: it is put back unless another is typed by now */
    function putBack(made) {
        const fieldEl = shownElOf(made)
        if (fieldEl && partOf(fieldEl, "values") && !isTyped(fieldEl)) {
            type(fieldEl, made.text)
        }
        return Boolean(fieldEl) && inputOf(fieldEl)?.value === made.text
    }

    /** Takes the answered field over into the one on show */
    function showAnswer(made, html) {
        const answerEl = new DOMParser()
            .parseFromString(html, "text/html")
            .getElementById(SECTION_ID)
        const newEl = answerEl && fieldElOf(made.fieldId, answerEl)
        const refusal = newEl ? partOf(newEl, "refusal").textContent : ""
        if (!refusal) {
            onSaved()
        }
        const isAtField =
            refusal &&
            !made.isDropped &&
            (made.text === null ? Boolean(shownElOf(made)) : putBack(made))
        if (refusal && !isAtField) {
            reportFailure(made, refusal)
        }

        const shownEl = shownElOf(made)
        if (!shownEl) {
            return
        }
        const kind = Const.attributes.customFieldKind
        if (newEl?.getAttribute(kind) !== shownEl.getAttribute(kind)) {
            // The field's switches or Presets were changed elsewhere
            reload()
            return
        }

        replaceParts(shownEl, newEl)
        settleInput(shownEl, newEl, refusal ? null : made.text)
        if (isAtField) {
            showRefusal(shownEl, refusal)
        }
        if (!refusal || isAtField) {
            sectionEl().querySelector(
                `[${Const.attributes.customFieldsStatus}]`,
            ).textContent = refusal || `Saved “${made.name}”`
        }
    }

    function replaceParts(shownEl, newEl) {
        const focusedEl = shownEl.contains(document.activeElement)
            ? document.activeElement
            : null
        for (const name of ["values", "buttons", "link"]) {
            const newPartEl = partOf(newEl, name)
            if (newPartEl) {
                partOf(shownEl, name).replaceChildren(...newPartEl.childNodes)
            }
        }
        if (focusedEl && !focusedEl.isConnected) {
            const value = focusedEl.getAttribute(
                Const.attributes.customFieldValue,
            )
            focusBack(
                buttonOf(shownEl, value) ?? inputOf(shownEl),
                isLastPressByPointer(),
                { preventScroll: true },
            )
        }
    }

    /** `saved` is the text that the save stored, which the input shows as the server reads it unless more is typed by now */
    function settleInput(shownEl, newEl, saved) {
        const inputEl = inputOf(shownEl)
        if (!inputEl) {
            return
        }
        const { defaultValue, placeholder } = inputOf(newEl)
        const isAsSaved = !partOf(shownEl, "values") && inputEl.value === saved
        if (inputEl.defaultValue !== defaultValue) {
            inputEl.defaultValue = defaultValue
        }
        if (isAsSaved && inputEl.value !== defaultValue) {
            inputEl.value = defaultValue
        }
        inputEl.placeholder = placeholder
        markTyped(shownEl)
    }

    function showRefusal(fieldEl, reason) {
        partOf(fieldEl, "refusal").textContent = reason
        const inputEl = inputOf(fieldEl)
        if (reason) {
            inputEl?.setAttribute("aria-invalid", "true")
        } else {
            inputEl?.removeAttribute("aria-invalid")
        }
    }

    function buttonOf(fieldEl, value) {
        const attribute = Const.attributes.customFieldValue
        return [...fieldEl.querySelectorAll(`[${attribute}]`)].find(
            (el) => el.getAttribute(attribute) === value,
        )
    }

    /**
     * Asked before the asset or the Detail panel leaves the screen: resolves true to go on. The warning asks about a text that
     * is typed and not saved, or not answered within a moment. A second leave meanwhile resolves false.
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
        await Promise.race([
            answered(),
            new Promise((resolve) => setTimeout(resolve, SAVE_SETTLE_MS)),
        ])
        if (!hasUnsaved()) {
            return true
        }

        const choice = await askToLeave({ message: question() })
        // An answer that came while it asked may have put a text back, or read the section again
        if (choice === LeaveChoice.discard) {
            textsOnTheirWay().forEach((made) => (made.isDropped = true))
            typedEls().forEach((fieldEl) => fieldEl.reset())
            return true
        }
        if (choice !== LeaveChoice.save) {
            return false
        }
        typedEls().forEach(submit)
        await answered()
        if (!hasUnsaved()) {
            return true
        }
        sectionEl()?.querySelector("[aria-invalid]")?.focus()
        return false
    }

    function answered() {
        return Promise.all(textsOnTheirWay().map((made) => made.done))
    }

    function question() {
        const names = new Set([
            ...typedEls().map(nameOf),
            ...textsOnTheirWay().map((made) => made.name),
        ])
        const where =
            names.size === 1 ? `“${[...names][0]}”` : `${names.size} fields`
        return `Save what you typed in ${where}?`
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

    return { start, beforeLeave, hasUnsaved, keepTyped }
}
