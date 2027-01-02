import { Const } from "../constants.js"
import { focusBack, isLastPressByPointer } from "../common/focus.js"
import { readStoredObject, writeStoredFields } from "../common/stored-state.js"
import { http } from "../http/client.js"
import {
    editButtonOf,
    inputOf,
    isEditing,
    partOf,
    showRefusal,
} from "./detail-editing.js"

const SECTION_ID = "detailPanelFields"
const FIELD = `[${Const.attributes.customFieldId}]`

export function createDetailFields({ editing, onSaved }) {
    let showsEmpty =
        readStoredObject(Const.localStore.assetDetailView).emptyFields === true
    let listed = { assetId: null, fieldIds: [] }

    function start() {
        editing.addKind({
            attribute: Const.attributes.customFieldId,
            requestOf: (fieldEl, text) =>
                text.trim() ? putOf(fieldEl, text) : clearOf(fieldEl),
            read,
            onSaved,
        })

        document.addEventListener("click", (event) => {
            if (
                event.target.closest?.(
                    `[${Const.attributes.emptyFieldsToggle}]`,
                )
            ) {
                toggleEmpty()
                return
            }
            const fieldEl = event.target.closest?.(`#${SECTION_ID} ${FIELD}`)
            const buttonEl = fieldEl && event.target.closest("button")
            if (buttonEl?.hasAttribute(Const.attributes.customFieldValue)) {
                press(fieldEl, buttonEl)
            } else if (buttonEl?.hasAttribute(Const.attributes.chipRemove)) {
                remove(fieldEl, buttonEl)
            }
        })
    }

    function toggleEmpty() {
        showsEmpty = !showsEmpty
        writeStoredFields(Const.localStore.assetDetailView, {
            emptyFields: showsEmpty,
        })
        listFields()
    }

    function onLoaded() {
        listFields(shownAssetId() === listed.assetId ? listed.fieldIds : [])
    }

    function listFields(keptIds = []) {
        fieldEls().forEach((fieldEl) =>
            fieldEl.toggleAttribute(
                Const.attributes.detailFieldUnlisted,
                !showsEmpty &&
                    isEmpty(fieldEl) &&
                    !keptIds.includes(idOf(fieldEl)),
            ),
        )
        syncListed()
    }

    function syncListed() {
        const unlisted = Const.attributes.detailFieldUnlisted
        const filledEls = fieldEls().filter((fieldEl) => !isEmpty(fieldEl))
        filledEls.forEach((fieldEl) => fieldEl.removeAttribute(unlisted))
        const listedEls = fieldEls().filter(
            (fieldEl) => !fieldEl.hasAttribute(unlisted),
        )
        listed = { assetId: shownAssetId(), fieldIds: listedEls.map(idOf) }

        const toggleEl = document.querySelector(
            `[${Const.attributes.emptyFieldsToggle}]`,
        )
        if (toggleEl) {
            toggleEl.hidden =
                (showsEmpty ? filledEls : listedEls).length ===
                fieldEls().length
            toggleEl.textContent = showsEmpty
                ? "Hide"
                : filledEls.length > 0
                  ? "Show all"
                  : "Show"
        }
    }

    function shownAssetId() {
        return document
            .getElementById(SECTION_ID)
            ?.getAttribute(Const.attributes.appAssetId)
    }

    function fieldEls() {
        return [...document.querySelectorAll(`#${SECTION_ID} ${FIELD}`)]
    }

    function isEmpty(fieldEl) {
        return partOf(fieldEl, "shown").querySelector(".empty") !== null
    }

    function idOf(fieldEl) {
        return fieldEl.getAttribute(Const.attributes.customFieldId)
    }

    function press(fieldEl, buttonEl) {
        const value = buttonEl.getAttribute(Const.attributes.customFieldValue)
        const wasPressed = buttonEl.getAttribute("aria-pressed") === "true"
        const put = putOf(fieldEl, value)
        const clear = clearOf(fieldEl)

        showRefusal(fieldEl, "")
        editing.save(fieldEl, (config, shownEl) => {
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
        editing.save(
            fieldEl,
            (config) => http.delete(url, { ...config, params }),
            {
                staysOpen: true,
            },
        )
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
        return document.getElementById(SECTION_ID).getAttribute(attribute)
    }

    function read(html, { key }) {
        const newEl = new DOMParser()
            .parseFromString(html, "text/html")
            .querySelector(
                `[${Const.attributes.detailField}="${CSS.escape(key)}"]`,
            )
        const kind = Const.attributes.customFieldKind
        return {
            refusal: newEl ? partOf(newEl, "refusal").textContent : "",
            input: newEl && inputOf(newEl),
            showIn(shownEl) {
                if (newEl?.getAttribute(kind) !== shownEl.getAttribute(kind)) {
                    return false
                }
                replaceParts(shownEl, newEl)
                syncListed()
                return true
            },
        }
    }

    function replaceParts(shownEl, newEl) {
        const focusedEl = shownEl.contains(document.activeElement)
            ? document.activeElement
            : null
        for (const name of ["shown", "values", "buttons"]) {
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
                isEditing(shownEl)
                    ? (buttonOf(shownEl, value) ?? inputOf(shownEl))
                    : editButtonOf(shownEl),
                isLastPressByPointer(),
                { preventScroll: true },
            )
        }
    }

    function buttonOf(fieldEl, value) {
        const attribute = Const.attributes.customFieldValue
        return [...fieldEl.querySelectorAll(`[${attribute}]`)].find(
            (el) => el.getAttribute(attribute) === value,
        )
    }

    return { start, onLoaded }
}
