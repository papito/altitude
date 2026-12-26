import { Const } from "../constants.js"
import { context } from "../context.js"
import { http } from "../http/client.js"
import { buildAssetCountEl, setAssetCount, shapeOf } from "./asset-count.js"
import { keepFocusWithin } from "./focus.js"
import { showErrorSnackBar } from "./snackbar.js"
import { readStoredObject, writeStoredFields } from "./stored-state.js"

const EXPANDED = Const.attributes.expanded

/**
 * The explorer's Fields tab: each Custom field with the values that a drop gives. A field is open unless this browser has closed
 * it (`Const.localStore.closedFields`). A field whose values are typed has none, and takes the drop itself.
 */

// The fields as the server last listed them, which the rows were built from
let _fields = []

// What a later one has overtaken is dropped. A refresh stands down for a reload, and never the other way round: only a reload
// builds the rows of a tab just opened
let _latestReload = 0
let _latestRefresh = 0

/** Fetches nothing while another explorer tab is active: the Fields tab fetches its list when shown */
export async function reloadFieldList(repoId) {
    const reload = ++_latestReload
    await _read(repoId, {
        failure: "Failed to load fields",
        isLatest: () => reload === _latestReload,
        show: (fields) => _render(fields, repoId),
    })
}

/** Patches the counts in place. A list that differs in more, as after a change on another page, is rendered in full. */
export async function refreshFieldCounts(repoId) {
    const reload = _latestReload
    const refresh = ++_latestRefresh
    await _read(repoId, {
        failure: "Failed to refresh field counts",
        isLatest: () => reload === _latestReload && refresh === _latestRefresh,
        show: (fields) => {
            const isSame = shapeOf(fields) === shapeOf(_fields)
            if (!isSame || !_patchCounts(fields)) {
                _render(fields, repoId)
            }
        },
    })
}

/** What a drop on or of an element of the tab gives: its field, and its value if it is in a value's row */
export function offeredBy(el) {
    const fieldId = el
        .closest(`[${Const.attributes.customFieldId}]`)
        .getAttribute(Const.attributes.customFieldId)
    const field = _fields.find(({ id }) => id === fieldId)
    const valueId = el
        .closest(`[${Const.attributes.valueId}]`)
        ?.getAttribute(Const.attributes.valueId)

    return { field, value: field.values.find(({ id }) => id === valueId) }
}

/** Opens a closed field for as long as the tab is shown, and leaves it closed for the next time */
export function openField(fieldEl) {
    _setExpanded(fieldEl, true)
}

async function _read(repoId, { failure, isLatest, show }) {
    if (!document.getElementById("fieldList")) return

    try {
        const { data } = await http.get(`/api/custom-field/r/${repoId}/list`, {
            params: context.triagedVals(),
        })
        if (isLatest() && document.getElementById("fieldList")) {
            show(data)
        }
    } catch (error) {
        if (!isLatest()) return

        console.error(failure, error)
        showErrorSnackBar(failure)
    }
}

function _render(fields, repoId) {
    const listEl = document.getElementById("fieldList")
    const closedIds = _closedIds(repoId)
    const refocus = keepFocusWithin(listEl)

    _fields = fields
    listEl.replaceChildren(
        ...fields.map((field) =>
            _buildField(field, !closedIds.includes(field.id), repoId),
        ),
    )
    refocus()
}

const _countId = (field, value) => `fieldValueCount-${field.id}-${value.id}`

/** Returns false as soon as a value has no row, as when the tab was opened again and its first render is still to come */
function _patchCounts(fields) {
    return fields.every((field) =>
        field.values.every((value) => {
            const el = document.getElementById(_countId(field, value))
            if (!el) return false

            setAssetCount(el, value.numOfAssets)
            return true
        }),
    )
}

function _closedIds(repoId) {
    const ids = readStoredObject(Const.localStore.closedFields)[repoId]
    return Array.isArray(ids) ? ids : []
}

function _setExpanded(fieldEl, isExpanded) {
    fieldEl.toggleAttribute(EXPANDED, isExpanded)
    fieldEl.querySelector(".values").hidden = !isExpanded
    fieldEl
        .querySelector(".expand-ctrl")
        .setAttribute("aria-expanded", String(isExpanded))
}

function _toggle(field, repoId) {
    const fieldEl = document.getElementById(`customField-${field.id}`)
    const isExpanded = !fieldEl.hasAttribute(EXPANDED)
    _setExpanded(fieldEl, isExpanded)

    const others = _closedIds(repoId).filter((id) => id !== field.id)
    writeStoredFields(Const.localStore.closedFields, {
        [repoId]: isExpanded ? others : [...others, field.id],
    })
}

function _buildField(field, isExpanded, repoId) {
    const fieldEl = _build("div", "field")
    fieldEl.id = `customField-${field.id}`
    fieldEl.setAttribute(Const.attributes.customFieldId, field.id)

    const controlsEl = _build("div", "controls")
    const dotEl = _build("span", "custom-field-dot")
    dotEl.setAttribute("aria-hidden", "true")
    _tint(dotEl, field)
    const nameEl = _build("span", "name", field.name)
    fieldEl.append(controlsEl)

    if (field.values.length === 0) {
        controlsEl.append(dotEl, nameEl)
        if (field.takesAnyValue) {
            controlsEl.classList.add("dropzone")
            controlsEl.append(_verbEl(field, "…"))
        } else {
            controlsEl.append(_build("span", "note", "No Presets"))
        }
        return fieldEl
    }

    const valuesEl = _build("div", "values")
    valuesEl.id = `customFieldValues-${field.id}`
    valuesEl.append(...field.values.map((value) => _buildValue(field, value)))

    const expandEl = _build("button", "expand-ctrl")
    expandEl.type = "button"
    expandEl.id = `customFieldExpand-${field.id}`
    expandEl.setAttribute("aria-controls", valuesEl.id)
    expandEl.append(_build("i", "fas fa-caret-right"), dotEl, nameEl)
    expandEl.addEventListener("click", () => _toggle(field, repoId))
    controlsEl.append(expandEl)
    fieldEl.append(valuesEl)
    _setExpanded(fieldEl, isExpanded)

    return fieldEl
}

function _buildValue(field, value) {
    const rowEl = _build("div", "value dropzone")
    rowEl.setAttribute(Const.attributes.valueId, value.id)

    const chipEl = _build("span", "custom-field-value drag-drop draggable")
    _tint(chipEl, field)
    chipEl.append(_build("span", "name", value.label))

    rowEl.append(
        chipEl,
        buildAssetCountEl(_countId(field, value), value.numOfAssets),
        _verbEl(field, ""),
    )
    return rowEl
}

/** What a drop on the row would do, shown while a drag is over it */
const _verbEl = (field, after) =>
    _build("span", "verb", `${field.isMultiple ? "Add" : "Set"}${after}`)

function _tint(el, field) {
    if (field.color) {
        el.setAttribute(Const.attributes.fieldColor, field.color)
    }
}

function _build(tag, className, text = "") {
    const el = document.createElement(tag)
    el.className = className
    el.textContent = text
    return el
}
