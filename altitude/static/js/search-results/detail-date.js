import { Const } from "../constants.js"
import { createDetailPicker, pickerSelector } from "./detail-picker.js"

const KIND = "dateTaken"
const LINE = `[${Const.attributes.detailLine}="${KIND}"]`
const FORM = pickerSelector(KIND)
const OFFER = `[${Const.attributes.detailOffer}]`
const ALL_DETAILS_ROWS = `[${Const.attributes.allDetails}] dl`

function openFormEl() {
    return document.querySelector(
        `${FORM}[${Const.attributes.detailPickerOpen}]`,
    )
}

function assetIdOf(formEl) {
    return formEl
        .closest(`[${Const.attributes.appAssetId}]`)
        .getAttribute(Const.attributes.appAssetId)
}

function storedIn(formEl) {
    return formEl.querySelector(OFFER).dataset
}

function typedIn(formEl) {
    return Object.fromEntries(new FormData(formEl))
}

function isTyped(formEl) {
    const { takenDate, takenTime } = formEl.elements
    const stored = storedIn(formEl)
    return [takenDate, takenTime].some(
        (inputEl) =>
            inputEl.value !== stored[inputEl.name] ||
            // The `value` of a half-typed date or time is empty
            inputEl.validity.badInput,
    )
}

function typedEl() {
    const formEl = openFormEl()
    return formEl && isTyped(formEl) ? formEl : null
}

function fillIn(formEl, { takenDate, takenTime }) {
    formEl.elements.takenDate.value = takenDate
    formEl.elements.takenTime.value = takenTime
}

function prefill(formEl) {
    fillIn(formEl, storedIn(formEl))
    formEl.elements.takenDate.focus({ preventScroll: true })
}

function keep() {
    const formEl = openFormEl()
    const focusedEl = document.activeElement
    return () => {
        const newFormEl = formEl && document.querySelector(FORM)
        if (!newFormEl) {
            return
        }
        newFormEl.replaceWith(formEl)
        formEl.querySelector(OFFER).replaceWith(newFormEl.querySelector(OFFER))
        if (formEl.contains(focusedEl)) {
            focusedEl.focus({ preventScroll: true })
        }
    }
}

export function createDetailDate({
    detailPanel,
    detailStack,
    assetActions,
    afterChange,
}) {
    const picker = createDetailPicker({
        kind: KIND,
        detailPanel,
        detailStack,
        afterChange,
        onOpen: prefill,
        readPick: typedIn,
        onPick: set,
        focusTargets: (focusedEl) => (focusedEl?.closest(LINE) ? [] : null),
        follow: ({ changes }) =>
            afterChange({
                assetIds: changes.map((change) => change.assetId),
                regrouped: true,
            }),
    })

    function start() {
        picker.start()
        detailPanel.addForm({ typedEl, keep })
        detailPanel.onLinesRead(showAllDetails)
    }

    function set(taken, formEl) {
        const stored = storedIn(formEl)
        if (Object.keys(taken).every((name) => taken[name] === stored[name])) {
            return
        }
        const assetId = assetIdOf(formEl)
        picker.save(
            { assetId, assetIds: [assetId] },
            {
                send: () =>
                    detailPanel.saveForm(formEl, {
                        send: () =>
                            assetActions.putDateTaken({ assetId, ...taken }),
                        putBack: () => putBack(assetId, taken),
                    }),
                report: assetActions.reportDateTaken,
            },
        )
    }

    function putBack(assetId, taken) {
        const formEl = document.querySelector(FORM)
        if (!picker.isOpen() || !formEl || assetIdOf(formEl) !== assetId) {
            return
        }
        const focusedEl = document.activeElement
        picker.openPicker(formEl, () => fillIn(formEl, taken))
        if (formEl.contains(focusedEl) && !focusedEl.checkVisibility()) {
            formEl.elements.takenDate.focus({ preventScroll: true })
        }
    }

    function showAllDetails(newPanelEl) {
        const [shownEl, newEl] = [document, newPanelEl].map((el) =>
            el.querySelector(ALL_DETAILS_ROWS),
        )
        shownEl.replaceWith(newEl)
    }

    return { start }
}
