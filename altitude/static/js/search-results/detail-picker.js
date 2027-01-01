import { Alpine } from "../lib/alpine.esm.min.js"
import { focusBack, isLastPressByPointer } from "../common/focus.js"
import { getActiveModalHost, ModalHost } from "../common/modal.js"
import { Const } from "../constants.js"

const OPEN_PICKER = `[${Const.attributes.detailPickerOpen}]`
const OFFER = `[${Const.attributes.detailOffer}]`

export function pickerSelector(kind) {
    return `[${Const.attributes.detailPicker}="${kind}"]`
}

export function closeOpenDetailPicker() {
    const pickerEl = document.querySelector(OPEN_PICKER)
    if (!pickerEl?.checkVisibility()) {
        return false
    }
    const picker = Alpine.$data(pickerEl)
    if (picker.expanded) {
        picker.hideListbox()
    } else {
        pickerEl.reset()
    }
    return true
}

function pickedOption(pickerEl) {
    const id = pickerEl.querySelector("input").value
    const optionEl = pickerEl.querySelector(
        `[role="option"][${Const.attributes.optionId}="${CSS.escape(id)}"]`,
    )
    return (
        optionEl && {
            id,
            name: optionEl.getAttribute(Const.attributes.optionOwnName),
        }
    )
}

export function createDetailPicker({
    kind,
    only,
    detailPanel,
    detailStack,
    afterChange,
    onOpen,
    readPick = pickedOption,
    onPick,
    focusTargets,
    follow,
}) {
    const LINE = `[${Const.attributes.detailLine}="${kind}"]`
    const PICKER = pickerSelector(kind)
    const OPEN_BUTTON = `${PICKER} [${Const.attributes.detailPick}]`
    const saving = new Set()
    const unfollowed = new Set()
    let hasUndone = false

    function start() {
        detailPanel.onLinesRead(showLine)

        Alpine.effect(() => {
            if (!isOpen()) {
                // Called directly, the stores it reads would rerun the effect
                queueMicrotask(flush)
            }
        })

        document.addEventListener("click", (event) => {
            if (event.target.closest?.(OPEN_BUTTON) && !isSaving(isOfShown)) {
                openPicker(pickerOf(event))
            }
        })
        document.addEventListener("reset", (event) => {
            const pickerEl = pickerOf(event)
            if (pickerEl) {
                closePicker(pickerEl)
            }
        })
        document.addEventListener("submit", (event) => {
            const pickerEl = pickerOf(event)
            if (!pickerEl) {
                return
            }
            event.preventDefault()
            const picked = readPick(pickerEl)
            if (picked) {
                pickerEl.reset()
                onPick(picked, pickerEl)
            }
        })
    }

    function isOpen() {
        return getActiveModalHost() === ModalHost.assetDetail
    }

    function isSaving(matches) {
        return [...saving].some(matches)
    }

    function isOfShown({ assetId }) {
        return assetId === detailStack.shown().assetId
    }

    function pickerOf(event) {
        return event.target.closest?.(PICKER)
    }

    function openPicker(pickerEl, fill = onOpen) {
        document.querySelector(OPEN_PICKER)?.reset()
        pickerEl.setAttribute(Const.attributes.detailPickerOpen, "")
        pickerEl.dispatchEvent(new CustomEvent("detail-picker-open"))
        fill?.(pickerEl)
    }

    function closePicker(pickerEl) {
        pickerEl.removeAttribute(Const.attributes.detailPickerOpen)
        focusBack(
            pickerEl.querySelector(`[${Const.attributes.detailPick}]`),
            isLastPressByPointer(),
            { preventScroll: true },
        )
    }

    async function save(change, { send, report }) {
        saving.add(change)
        try {
            const answer = await send()
            if (!answer) {
                return
            }
            report(answer, (undone) => afterUndo(change, undone))
            unfollowed.add(change)
            if (isOpen()) {
                await showChanged(change)
            } else {
                flush()
            }
        } finally {
            saving.delete(change)
        }
    }

    function afterUndo(change, { isUndone }) {
        if (!isOpen()) {
            afterChange({ came: true })
            return
        }

        if (!unfollowed.has(change)) {
            hasUndone = true
        } else if (isUndone) {
            unfollowed.delete(change)
        }
        showChanged(change)
    }

    function showChanged({ assetIds }) {
        afterChange({ assetIds: [], only })

        const { assetId, stack } = detailStack.shown()
        if ((stack?.ids ?? [assetId]).some((id) => assetIds.includes(id))) {
            return detailPanel.reloadLines()
        }
    }

    function showLine(newPanelEl) {
        const lines = [document, newPanelEl].map((el) => el.querySelector(LINE))
        if (!lines.every(Boolean)) {
            return
        }
        const offers = lines.map((lineEl) => lineEl.querySelector(OFFER))
        const [shownEl, newEl] = offers.every(Boolean) ? offers : lines
        if (shownEl.isEqualNode(newEl)) {
            return
        }

        const targets = focusTargets(document.activeElement)
        shownEl.replaceWith(newEl)
        if (targets && document.activeElement === document.body) {
            focusBack(
                [...targets, OPEN_BUTTON, `${PICKER} input`]
                    .map((selector) => document.querySelector(selector))
                    .find((el) => el?.checkVisibility()),
                isLastPressByPointer(),
                { preventScroll: true },
            )
        }
    }

    function flush() {
        if (unfollowed.size === 0 && !hasUndone) {
            return
        }
        const followed = { changes: [...unfollowed], hasUndone }
        unfollowed.clear()
        hasUndone = false
        follow(followed)
    }

    return { start, isOpen, isSaving, openPicker, save }
}
