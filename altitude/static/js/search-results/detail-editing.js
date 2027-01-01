import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { focusBack, isLastPressByPointer } from "../common/focus.js"
import { getActiveModalHost, ModalHost } from "../common/modal.js"
import { showErrorSnackBar } from "../common/snackbar.js"
import { allowHttpStatuses, getHttpErrorMessage } from "../http/client.js"
import { askToLeave, LeaveChoice } from "./leave-dialog.js"

const PANEL_ID = "detailPanelSections"
const FIELD = `[${Const.attributes.detailField}]`

const STALE = [404, 409]

const SAVE_SETTLE_MS = 1000

const MAX_QUOTED_LENGTH = 60

export function inputOf(fieldEl) {
    return fieldEl.querySelector("input, textarea")
}

export function partOf(fieldEl, name) {
    return fieldEl.querySelector(
        `[${Const.attributes.detailFieldPart}="${name}"]`,
    )
}

export function editButtonOf(fieldEl) {
    return fieldEl.querySelector(`[${Const.attributes.detailFieldEdit}]`)
}

export function isEditing(fieldEl) {
    return fieldEl.hasAttribute(Const.attributes.detailFieldOpen)
}

export function showRefusal(fieldEl, reason) {
    partOf(fieldEl, "refusal").textContent = reason
    const inputEl = inputOf(fieldEl)
    if (reason) {
        inputEl?.setAttribute("aria-invalid", "true")
    } else {
        inputEl?.removeAttribute("aria-invalid")
    }
}

function nameOf(fieldEl) {
    return fieldEl.getAttribute(Const.attributes.detailFieldName)
}

function setEditing(fieldEl, isOpened) {
    fieldEl.toggleAttribute(Const.attributes.detailFieldOpen, isOpened)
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

function markTyped(fieldEl) {
    fieldEl.toggleAttribute(Const.attributes.detailFieldTyped, isTyped(fieldEl))
    const focusedEl = document.activeElement
    if (fieldEl.contains(focusedEl) && !focusedEl.checkVisibility()) {
        focusBack(inputOf(fieldEl), isLastPressByPointer(), {
            preventScroll: true,
        })
    }
}

function type(fieldEl, text) {
    inputOf(fieldEl).value = text
    markTyped(fieldEl)
}

function startEditing(fieldEl) {
    setEditing(fieldEl, true)
    const inputEl = inputOf(fieldEl)
    if (inputEl) {
        inputEl.focus({ preventScroll: true })
        inputEl.select()
    } else {
        focusBack(
            fieldEl.querySelector(`[aria-pressed="true"]`) ??
                fieldEl.querySelector("[aria-pressed]"),
            isLastPressByPointer(),
            { preventScroll: true },
        )
    }
    fieldEl.dispatchEvent(new CustomEvent("detail-field-open"))
}

function stopEditing(fieldEl) {
    const hadFocus = fieldEl.contains(document.activeElement)
    setEditing(fieldEl, false)
    if (hadFocus) {
        focusBack(editButtonOf(fieldEl), isLastPressByPointer(), {
            preventScroll: true,
        })
    }
}

function quoted(text) {
    return text.length > MAX_QUOTED_LENGTH
        ? `${text.slice(0, MAX_QUOTED_LENGTH)}…`
        : text
}

function keyOf(fieldEl) {
    return fieldEl.getAttribute(Const.attributes.detailField)
}

export function createDetailEditing({ reload }) {
    const kinds = []
    const forms = []
    const saves = new Set()
    let isLeaving = false

    function addKind(kind) {
        kinds.push(kind)
    }

    function addForm(form) {
        forms.push(form)
    }

    function kindOf(fieldEl) {
        return kinds.find(({ attribute }) => fieldEl.hasAttribute(attribute))
    }

    function start() {
        document.addEventListener("click", (event) => {
            const fieldEl = fieldOf(event)
            if (
                fieldEl &&
                !isEditing(fieldEl) &&
                event.target.closest(
                    `[${Const.attributes.detailFieldEdit}], label`,
                )
            ) {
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
                // A row that closes under a press would move what is pressed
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
        typedEls().forEach((typedEl) => {
            submitTyped(typedEl)
            typedEl.reset()
        })
    }

    function isOpen() {
        return getActiveModalHost() === ModalHost.assetDetail
    }

    function shownAssetId() {
        return document
            .getElementById(PANEL_ID)
            ?.getAttribute(Const.attributes.appAssetId)
    }

    function fieldOf(event) {
        return event.target.closest?.(`#${PANEL_ID} ${FIELD}`)
    }

    function fieldEls() {
        return [...document.querySelectorAll(`#${PANEL_ID} ${FIELD}`)]
    }

    function fieldElOf(key) {
        return fieldEls().find((fieldEl) => keyOf(fieldEl) === key)
    }

    function pressKey(event) {
        const fieldEl = fieldOf(event)
        if (
            event.key === "Escape" &&
            fieldEl &&
            isEditing(fieldEl) &&
            // The combobox closes its own listbox
            inputOf(fieldEl)?.getAttribute("aria-expanded") !== "true" &&
            !document.fullscreenElement
        ) {
            event.preventDefault()
            event.stopPropagation()
            fieldEl.reset()
        }
    }

    function leaveField(fieldEl) {
        // The press or the dialog that leaves the asset takes the focus too
        if (isLeaving && isTyped(fieldEl)) {
            return
        }
        if (!fieldEl.isConnected || fieldEl.contains(document.activeElement)) {
            return
        }
        if (isTyped(fieldEl) && fieldEl.querySelector("textarea")) {
            submit(fieldEl)
        } else {
            closeIfLeft(fieldEl)
        }
    }

    function closeIfLeft(fieldEl) {
        if (
            !fieldEl.contains(document.activeElement) &&
            !isTyped(fieldEl) &&
            savesOf(fieldEl).length === 0
        ) {
            stopEditing(fieldEl)
        }
    }

    function savesOf(fieldEl) {
        return [...saves].filter((made) => shownElOf(made) === fieldEl)
    }

    function typedEls() {
        return [
            ...fieldEls().filter(isTyped),
            ...forms.map((form) => form.typedEl()).filter(Boolean),
        ]
    }

    function textsOnTheirWay() {
        return [...saves].filter(
            (save) =>
                save.text !== null &&
                !save.isDropped &&
                save.assetId === shownAssetId(),
        )
    }

    function hasUnsaved() {
        return typedEls().length > 0 || textsOnTheirWay().length > 0
    }

    function submitTyped(typedEl) {
        if (typedEl.matches(FIELD)) {
            submit(typedEl)
        } else {
            typedEl.requestSubmit()
        }
    }

    function submit(fieldEl) {
        if (!isTyped(fieldEl)) {
            stopEditing(fieldEl)
            return
        }
        if (!fieldEl.reportValidity()) {
            return
        }
        const text = inputOf(fieldEl).value
        if (savesOf(fieldEl).at(-1)?.text === text) {
            return
        }
        const isBlank = !text.trim()
        showRefusal(fieldEl, "")
        if (partOf(fieldEl, "values")) {
            type(fieldEl, "")
            if (isBlank) {
                return
            }
        }
        save(fieldEl, kindOf(fieldEl).requestOf(fieldEl, text), { text })
    }

    function save(
        fieldEl,
        request,
        {
            text = null,
            staysOpen = fieldEl.hasAttribute(Const.attributes.multiple),
        } = {},
    ) {
        const made = {
            kind: kindOf(fieldEl),
            assetId: shownAssetId(),
            key: keyOf(fieldEl),
            name: nameOf(fieldEl),
            text,
            staysOpen,
            isDropped: false,
        }
        const earlier = [...saves].findLast(
            ({ assetId, key }) => assetId === made.assetId && key === made.key,
        )
        made.done = Promise.resolve(earlier?.done)
            .then(() => send(made, request))
            .finally(() => {
                saves.delete(made)
                const shownEl = shownElOf(made)
                if (shownEl) {
                    closeIfLeft(shownEl)
                }
            })
        saves.add(made)
    }

    function saveForm(formEl, { send, putBack }) {
        const made = {
            assetId: shownAssetId(),
            name: nameOf(formEl),
            isDropped: false,
        }
        made.done = send()
            .then((answer) => {
                if (!answer && !made.isDropped) {
                    putBack()
                }
                return answer
            })
            .finally(() => saves.delete(made))
        saves.add(made)
        return made.done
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
            showAnswer(made, made.kind.read(data, made))
        } catch (error) {
            const reason = getHttpErrorMessage(error)
            if (error.response?.status === 400) {
                showAnswer(made, { refusal: reason })
            } else {
                reportFailure(made, reason)
            }
        }
    }

    function shownElOf({ assetId, key }) {
        return isOpen() && shownAssetId() === assetId ? fieldElOf(key) : null
    }

    function reportFailure(made, reason) {
        if (made.isDropped) {
            return
        }
        const isKept = made.text === null || putBack(made)
        const what = isKept ? "" : `“${quoted(made.text)}” in `
        showErrorSnackBar(`Could not save ${what}“${made.name}”: ${reason}`)
    }

    function putBack(made) {
        const fieldEl = shownElOf(made)
        if (fieldEl && partOf(fieldEl, "values") && !isTyped(fieldEl)) {
            type(fieldEl, made.text)
        }
        const inputEl = fieldEl && inputOf(fieldEl)
        const isBack = Boolean(inputEl) && inputEl.value === made.text
        if (isBack) {
            setEditing(fieldEl, true)
        }
        return isBack
    }

    function showAnswer(made, { refusal = "", input = null, showIn = null }) {
        if (!refusal) {
            made.kind.onSaved?.()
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
        if (showIn && !showIn(shownEl)) {
            reload()
            return
        }

        if (input) {
            settleInput(shownEl, input, refusal ? null : made)
        }
        if (isAtField) {
            showRefusal(shownEl, refusal)
        }
        if (!refusal && !made.staysOpen && !isTyped(shownEl)) {
            stopEditing(shownEl)
        }
        if (!refusal || isAtField) {
            shownEl
                .closest("section")
                .querySelector(
                    `[${Const.attributes.detailFieldStatus}]`,
                ).textContent = refusal || `Saved “${made.name}”`
        }
    }

    function settleInput(shownEl, { defaultValue, placeholder = "" }, made) {
        const inputEl = inputOf(shownEl)
        const isAsSaved =
            !partOf(shownEl, "values") && inputEl.value === made?.text
        const isLeft =
            !isEditing(shownEl) &&
            !textsOnTheirWay().some(
                (save) => save !== made && save.key === keyOf(shownEl),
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
        typedEls().forEach(submitTyped)
        await answered()
        if (!hasUnsaved()) {
            return true
        }
        document.querySelector(`#${PANEL_ID} ${FIELD} [aria-invalid]`)?.focus()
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
        const putFormsBack = forms.map((form) => form.keep())
        const kept = fieldEls()
            .filter((fieldEl) => isTyped(fieldEl) || isInUse(fieldEl))
            .map((fieldEl) => {
                const { value, selectionStart, selectionEnd } = inputOf(fieldEl)
                return {
                    key: keyOf(fieldEl),
                    text: isTyped(fieldEl) ? value : null,
                    selection: [selectionStart, selectionEnd],
                    hadFocus: isInUse(fieldEl),
                }
            })

        return () => {
            putFormsBack.forEach((putBack) => putBack())
            kept.forEach(({ key, text, selection, hadFocus }) => {
                const fieldEl = fieldElOf(key)
                const inputEl = fieldEl && inputOf(fieldEl)
                if (!inputEl) {
                    return
                }
                setEditing(fieldEl, true)
                if (text !== null) {
                    type(fieldEl, text)
                }
                if (hadFocus) {
                    inputEl.focus({ preventScroll: true })
                    if (selection[0] !== null) {
                        inputEl.setSelectionRange(...selection)
                    }
                }
            })
        }
    }

    function isInUse(fieldEl) {
        return (
            isEditing(fieldEl) &&
            inputOf(fieldEl) !== null &&
            fieldEl.contains(document.activeElement)
        )
    }

    return {
        start,
        addKind,
        addForm,
        save,
        saveForm,
        beforeLeave,
        hasUnsaved,
        keepTyped,
    }
}
