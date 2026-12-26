import { Const } from "../constants.js"
import { focusBack, isLastPressByPointer } from "../common/focus.js"
import { showErrorSnackBar } from "../common/snackbar.js"
import { http } from "../http/client.js"
import { dialogSubject } from "./dialog-subject.js"
import { parseFragmentDetail } from "./helpers.js"

const LOAD_DELAY_MS = 150

const ROW = "[data-app-edit-field]"
const CHOICES = "[data-app-choices]"
const TYPED = "[data-app-typed]"
const CHOICE = `[${Const.attributes.optionId}]`

const isChosen = (choiceEl) => choiceEl.getAttribute("aria-pressed") === "true"
const choose = (choiceEl, on) =>
    choiceEl.setAttribute("aria-pressed", String(on))

const choicesIn = (el) => [...(el?.querySelectorAll(CHOICE) ?? [])]

/** The part of the row that goes with the action chosen in it; none while its field is left as it is */
const shownPart = (rowEl) =>
    rowEl.querySelector("[data-app-edit-part]:not([hidden])")

/** What the row changes in its field, or null where it changes nothing yet */
function changeOf(rowEl) {
    const partEl = shownPart(rowEl)
    if (!partEl) {
        return null
    }

    const action = partEl.dataset.appEditPart
    const typedEl = partEl.querySelector(TYPED)
    const typed =
        typedEl && typedEl.dataset.appTyped !== "search" ? typedEl.value : ""
    const values = choicesIn(partEl)
        .filter(isChosen)
        .map((choiceEl) => choiceEl.getAttribute(Const.attributes.optionId))

    return action === "clear" || values.length > 0 || typed.trim()
        ? { fieldId: rowEl.dataset.appEditField, action, values, typed }
        : null
}

/**
 * The dialog that changes the values of many assets. A row shows the part of the action chosen in it, whose values are toggles
 * and one text field. The rows that change something are written into the one field that the form submits, and the action is
 * enabled once there is one. The success detail names their fields, for the snackbar, and the assets or the search changed.
 *
 * Where a field has more values than the row lists, its text field also searches them.
 */
export function hydrateEditFieldsFragment({ fragmentEl }) {
    const rowEls = [...fragmentEl.querySelectorAll(ROW)]
    if (rowEls.length === 0) {
        return
    }

    const { changes: changesEl, assetIds: assetIdsEl } = fragmentEl.elements
    const applyEl = fragmentEl.querySelector('[type="submit"]')
    const detail = {
        ...parseFragmentDetail(fragmentEl.dataset.appSuccessDetail),
        ...dialogSubject(fragmentEl),
        // A drop can be of an asset outside the Selection
        ...(assetIdsEl && { assetIds: assetIdsEl.value.split(",") }),
    }

    function refresh() {
        const changes = []
        const fieldNames = []

        for (const rowEl of rowEls) {
            const change = changeOf(rowEl)
            rowEl.classList.toggle("idle", !change)
            if (change) {
                changes.push(change)
                fieldNames.push(rowEl.querySelector(".field .name").textContent)
            }
        }

        changesEl.value = JSON.stringify(changes)
        applyEl.disabled = changes.length === 0
        fragmentEl.dataset.appSuccessDetail = JSON.stringify({
            ...detail,
            fieldNames,
        })
    }

    for (const rowEl of rowEls) {
        const loadOptions = createOptionsLoader(rowEl)

        // The values of a field without Presets come only once they are to be picked from
        function loadFirstOptions() {
            const partEl = shownPart(rowEl)
            if (loadOptions && partEl && choicesIn(partEl).every(isChosen)) {
                loadOptions(partEl, partEl.querySelector(TYPED).value, 0)
            }
        }
        loadFirstOptions()

        rowEl.querySelector("select").addEventListener("change", (event) => {
            for (const partEl of rowEl.querySelectorAll(
                "[data-app-edit-part]",
            )) {
                partEl.hidden =
                    partEl.dataset.appEditPart !== event.target.value
            }
            loadFirstOptions()
            refresh()
        })

        rowEl.addEventListener("click", (event) => {
            const choiceEl = event.target.closest(CHOICE)
            if (!choiceEl) {
                return
            }

            const partEl = shownPart(rowEl)
            const typedEl = partEl.querySelector(TYPED)
            const takesOne = !isMultiple(partEl)
            const wasChosen = isChosen(choiceEl)

            if (takesOne) {
                choicesIn(partEl).forEach((el) => choose(el, false))
            }
            choose(choiceEl, !wasChosen)
            // What was typed found the value, or gives way to it
            if (
                !wasChosen &&
                typedEl?.value &&
                (takesOne || (loadOptions && isAdd(partEl)))
            ) {
                typedEl.value = ""
                loadOptions?.(partEl, "")
            }
            refresh()
        })

        rowEl.addEventListener("input", (event) => {
            if (!event.target.matches(TYPED)) {
                return
            }

            const partEl = shownPart(rowEl)
            if (event.target.value && !isMultiple(partEl)) {
                choicesIn(partEl).forEach((el) => choose(el, false))
            }
            loadOptions?.(partEl, event.target.value)
            refresh()
        })

        // Enter must not submit: only the Apply button does. In a field of several values it finishes the one being typed
        rowEl.addEventListener("keydown", (event) => {
            const typedEl = event.target
            if (
                event.key !== "Enter" ||
                event.isComposing ||
                !typedEl.matches(`input${TYPED}`)
            ) {
                return
            }

            event.preventDefault()
            const partEl = shownPart(rowEl)
            const text = typedEl.value.trim()
            if (
                text &&
                isMultiple(partEl) &&
                typedEl.dataset.appTyped === "value"
            ) {
                chooseTyped(partEl, text)
                typedEl.value = ""
                loadOptions?.(partEl, "")
                refresh()
            }
        })
    }

    // Once a submit is over htmx enables every button, right after it tells of it here
    fragmentEl.addEventListener("htmx:finally:request", () =>
        queueMicrotask(refresh),
    )
    refresh()
}

const isAdd = (partEl) => partEl.dataset.appEditPart === "add"

const isMultiple = (partEl) =>
    partEl.querySelector(CHOICES)?.hasAttribute(Const.attributes.multiple) ??
    false

/** Chooses the value typed, as a choice of its own where the row does not list it */
function chooseTyped(partEl, text) {
    const listedEl = choicesIn(partEl).find(
        (el) => el.getAttribute(Const.attributes.optionId) === text,
    )
    const choiceEl = listedEl ?? buildChoice(partEl, { id: text, label: text })
    if (!listedEl) {
        partEl.querySelector(CHOICES).prepend(choiceEl)
    }
    choose(choiceEl, true)
}

function buildChoice(partEl, { id, label }) {
    const choiceEl = partEl
        .querySelector("template")
        .content.firstElementChild.cloneNode(true)
    choiceEl.setAttribute(Const.attributes.optionId, id)
    choiceEl.querySelector(".name").textContent = label
    return choiceEl
}

/** Lists the values of the row's field that match a text, beside those chosen; null for a row that has them all from the start */
function createOptionsLoader(rowEl) {
    const url = rowEl
        .querySelector(`[${Const.attributes.optionsUrl}]`)
        ?.getAttribute(Const.attributes.optionsUrl)
    if (!url) {
        return null
    }

    let latest = 0
    let timer = null

    return (partEl, text, delay = LOAD_DELAY_MS) => {
        // Only Add picks from all the field's values. Remove picks from those that the assets have
        if (!isAdd(partEl)) {
            return
        }

        const token = ++latest
        clearTimeout(timer)
        timer = setTimeout(async () => {
            try {
                const { data } = await http.get(url, {
                    params: { fieldId: rowEl.dataset.appEditField, q: text },
                })
                if (token === latest) {
                    showOptions(partEl, data)
                }
            } catch (error) {
                if (token === latest) {
                    console.error("Error loading the values of a field", error)
                    showErrorSnackBar("Could not load the options")
                }
            }
        }, delay)
    }
}

function showOptions(partEl, html) {
    const answerEl = document.createElement("template")
    answerEl.innerHTML = html

    const chosenEls = choicesIn(partEl).filter(isChosen)
    const chosenIds = chosenEls.map((el) =>
        el.getAttribute(Const.attributes.optionId),
    )
    const offeredEls = choicesIn(answerEl.content)
        .map((el) => ({
            id: el.getAttribute(Const.attributes.optionId),
            label: el.getAttribute(Const.attributes.optionLabel),
        }))
        .filter(({ id }) => !chosenIds.includes(id))
        .map((option) => buildChoice(partEl, option))

    const listEl = partEl.querySelector(CHOICES)
    const refocus = keepFocusOnChoice(listEl, partEl.querySelector(TYPED))
    listEl.replaceChildren(...chosenEls, ...offeredEls)
    refocus()
}

/** Focuses the same value again once the list is built anew, or the text field where that value is gone */
function keepFocusOnChoice(listEl, typedEl) {
    const focusedEl = document.activeElement
    if (!listEl.contains(focusedEl)) {
        return () => {}
    }
    const id = focusedEl.getAttribute(Const.attributes.optionId)

    return () => {
        const sameEl = choicesIn(listEl).find(
            (el) => el.getAttribute(Const.attributes.optionId) === id,
        )
        focusBack(sameEl ?? typedEl, isLastPressByPointer())
    }
}
