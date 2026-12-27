import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { focusBack, isLastPressByPointer } from "../common/focus.js"
import { getActiveModalHost, ModalHost } from "../common/modal.js"
import { showErrorSnackBar } from "../common/snackbar.js"
import { allowHttpStatuses, getHttpErrorMessage, http } from "../http/client.js"
import { askToLeave, LeaveChoice } from "./leave-dialog.js"

const SECTION_ID = "detailPanelFields"
const FIELD = `[${Const.attributes.customFieldId}]`

const STALE = [404, 409]

const SAVE_SETTLE_MS = 1000
const SAVED_SHOWN_MS = 2000

const MAX_QUOTED_LENGTH = 60

export function createDetailFields({ reload, onSaved }) {
    const saves = new Set()
    const savedTimers = new WeakMap()
    let isLeaving = false

    function start() {
        document.addEventListener("click", (event) => {
            const fieldEl = fieldOf(event)
            const buttonEl = fieldEl && event.target.closest("button")
            if (buttonEl?.hasAttribute(Const.attributes.customFieldValue)) {
                press(fieldEl, buttonEl)
            } else if (buttonEl?.hasAttribute(Const.attributes.chipRemove)) {
                remove(fieldEl, buttonEl)
            } else if (fieldEl && isPressToEdit(event, fieldEl)) {
                startEditing(fieldEl)
            }
        })
        // Captured, or the page's own Escape would close Asset detail
        document.addEventListener("keydown", pressKey, true)
        document.addEventListener("focusout", (event) => {
            const fieldEl = fieldOf(event)
            // The focus also goes out as the window loses it
            if (!fieldEl || !document.hasFocus()) {
                return
            }
            if (isLastPressByPointer()) {
                // Text that shrinks under a press would move what is pressed
                document.addEventListener(
                    "pointerup",
                    () => setTimeout(() => leaveField(fieldEl)),
                    { once: true },
                )
            } else {
                setTimeout(() => leaveField(fieldEl))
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
                // `reset` fires before the browser puts the text back
                setTimeout(() => {
                    showRefusal(fieldEl, "")
                    stopEditing(fieldEl)
                    markTyped(fieldEl)
                })
            }
        })
        window.addEventListener("beforeunload", (event) => {
            if (saves.size > 0 || typedEls().length > 0) {
                event.preventDefault()
                event.returnValue = ""
            }
        })

        Alpine.effect(() => {
            if (!isOpen()) {
                queueMicrotask(saveLeft)
            }
        })
    }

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

    function inputOf(fieldEl) {
        return fieldEl.querySelector("input, textarea")
    }

    function isPressToEdit(event, fieldEl) {
        const textEl = fieldEl.querySelector("textarea[readonly]")
        if (!textEl || event.target.closest("label")) {
            return Boolean(textEl)
        }
        const isSelecting =
            textEl === document.activeElement &&
            textEl.selectionStart !== textEl.selectionEnd
        return Boolean(event.target.closest(".box")) && !isSelecting
    }

    function pressKey(event) {
        const fieldEl = fieldOf(event)
        if (!fieldEl?.querySelector("textarea")) {
            return
        }
        const { readOnly } = inputOf(fieldEl)
        if (event.key === "Enter" && readOnly) {
            event.preventDefault()
            startEditing(fieldEl)
        } else if (
            event.key === "Escape" &&
            !readOnly &&
            !document.fullscreenElement
        ) {
            event.preventDefault()
            event.stopPropagation()
            fieldEl.reset()
        }
    }

    function startEditing(fieldEl) {
        const textEl = inputOf(fieldEl)
        textEl.readOnly = false
        textEl.focus({ preventScroll: true })
    }

    function stopEditing(fieldEl) {
        const textEl = fieldEl.querySelector("textarea:not([readonly])")
        if (!textEl) {
            return
        }
        textEl.readOnly = true
        if (!fieldEl.contains(document.activeElement)) {
            return
        }
        if (isLastPressByPointer()) {
            document.activeElement.blur()
        } else {
            textEl.focus({ preventScroll: true })
        }
    }

    function leaveField(fieldEl) {
        // The press or the dialog that leaves the asset takes the focus too
        if (isLeaving && isTyped(fieldEl)) {
            return
        }
        if (fieldEl.isConnected && !fieldEl.contains(document.activeElement)) {
            finishEditing(fieldEl)
        }
    }

    function finishEditing(fieldEl) {
        if (!fieldEl.querySelector("textarea:not([readonly])")) {
            return
        }
        if (isTyped(fieldEl)) {
            submit(fieldEl)
        } else {
            stopEditing(fieldEl)
        }
    }

    function showSaved(fieldEl) {
        const savedEl = fieldEl.querySelector(
            `[${Const.attributes.customFieldSaved}]`,
        )
        if (!savedEl || isTyped(fieldEl)) {
            return
        }
        savedEl.hidden = false
        clearTimeout(savedTimers.get(savedEl))
        savedTimers.set(
            savedEl,
            setTimeout(() => (savedEl.hidden = true), SAVED_SHOWN_MS),
        )
    }

    function isTyped(fieldEl) {
        const inputEl = inputOf(fieldEl)
        return Boolean(
            inputEl &&
            (inputEl.value !== inputEl.defaultValue ||
                // The `value` of a half-typed date is empty
                inputEl.validity.badInput),
        )
    }

    function typedEls() {
        return [...(sectionEl()?.querySelectorAll(FIELD) ?? [])].filter(isTyped)
    }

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

    function partOf(fieldEl, name) {
        return fieldEl.querySelector(
            `[${Const.attributes.customFieldPart}="${name}"]`,
        )
    }

    function type(fieldEl, text) {
        inputOf(fieldEl).value = text
        markTyped(fieldEl)
    }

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
        stopEditing(fieldEl)
        save(fieldEl, isBlank ? clearOf(fieldEl) : putOf(fieldEl, text), text)
    }

    function empty(fieldEl) {
        type(fieldEl, "")
        const inputEl = inputOf(fieldEl)
        if (inputEl.type === "date" && inputEl === document.activeElement) {
            // The browser would keep the focus on the last part of the date
            inputEl.blur()
            inputEl.focus({ preventScroll: true })
        }
    }

    function save(fieldEl, request, text = null) {
        const made = {
            assetId: assetIdOf(sectionEl()),
            fieldId: idOf(fieldEl),
            name: nameOf(fieldEl),
            text,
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

    function putBack(made) {
        const fieldEl = shownElOf(made)
        if (fieldEl && partOf(fieldEl, "values") && !isTyped(fieldEl)) {
            type(fieldEl, made.text)
        }
        const inputEl = fieldEl && inputOf(fieldEl)
        const isBack = Boolean(inputEl) && inputEl.value === made.text
        if (isBack) {
            inputEl.readOnly = false
        }
        return isBack
    }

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
            reload()
            return
        }

        replaceParts(shownEl, newEl)
        settleInput(shownEl, newEl, refusal ? null : made)
        if (isAtField) {
            showRefusal(shownEl, refusal)
        }
        if (!refusal) {
            showSaved(shownEl)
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

    function settleInput(shownEl, newEl, made) {
        const inputEl = inputOf(shownEl)
        if (!inputEl) {
            return
        }
        const { defaultValue, placeholder } = inputOf(newEl)
        const isAsSaved =
            !partOf(shownEl, "values") && inputEl.value === made?.text
        const isLeft =
            inputEl.readOnly &&
            !textsOnTheirWay().some(
                (save) => save !== made && save.fieldId === idOf(shownEl),
            )
        if (inputEl.defaultValue !== defaultValue) {
            inputEl.defaultValue = defaultValue
        }
        if ((isAsSaved || isLeft) && inputEl.value !== defaultValue) {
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
        if (choice === LeaveChoice.discard) {
            textsOnTheirWay().forEach((made) => (made.isDropped = true))
            typedEls().forEach((fieldEl) => fieldEl.reset())
            return true
        }
        if (choice !== LeaveChoice.save) {
            const [fieldEl] = typedEls()
            if (fieldEl) {
                inputOf(fieldEl).focus()
            }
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
        const listed = [...names].map((name) => `“${name}”`).join(", ")
        return `You have unsaved changes in ${listed}. Save or discard them?`
    }

    function keepTyped() {
        const typed = typedEls().map((fieldEl) => [
            idOf(fieldEl),
            inputOf(fieldEl).value,
            inputOf(fieldEl).readOnly,
        ])

        return () =>
            typed.forEach(([fieldId, text, readOnly]) => {
                const fieldEl = fieldElOf(fieldId)
                if (fieldEl && inputOf(fieldEl)) {
                    inputOf(fieldEl).readOnly = readOnly
                    type(fieldEl, text)
                }
            })
    }

    return { start, beforeLeave, hasUnsaved, keepTyped }
}
