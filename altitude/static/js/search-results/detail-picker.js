import { Alpine } from "../lib/alpine.esm.min.js"
import { focusBack, isLastPressByPointer } from "../common/focus.js"
import { getActiveModalHost, ModalHost } from "../common/modal.js"
import { Const } from "../constants.js"

const OPEN_PICKER = `[${Const.attributes.detailPickerOpen}]`

export function pickerSelector(kind) {
    return `[${Const.attributes.detailPicker}="${kind}"]`
}

export function createDetailPicker({
    kind,
    only,
    detailPanel,
    detailStack,
    afterChange,
    onPick,
    focusTargets,
    follow,
}) {
    const PICKER = pickerSelector(kind)
    const OPEN_BUTTON = `${PICKER} [${Const.attributes.detailPick}]`
    const saving = new Set()
    const unfollowed = new Set()
    let hasUndone = false

    function start() {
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
        // Captured, or the page's own Escape would close Asset detail
        document.addEventListener("keydown", pressKey, true)
        document.addEventListener("reset", (event) => {
            const pickerEl = pickerOf(event)
            if (pickerEl) {
                closePicker(pickerEl)
            }
        })
        document.addEventListener("submit", (event) => {
            const pickerEl = pickerOf(event)
            const option = pickerEl && pickedOption(pickerEl)
            if (option) {
                pickerEl.reset()
                onPick(option, pickerEl)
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

    function openPicker(pickerEl) {
        document.querySelector(OPEN_PICKER)?.reset()
        pickerEl.setAttribute(Const.attributes.detailPickerOpen, "")
        pickerEl.dispatchEvent(new CustomEvent("detail-picker-open"))
    }

    function closePicker(pickerEl) {
        pickerEl.removeAttribute(Const.attributes.detailPickerOpen)
        focusBack(
            pickerEl.querySelector(`[${Const.attributes.detailPick}]`),
            isLastPressByPointer(),
            { preventScroll: true },
        )
    }

    function pressKey(event) {
        const pickerEl = pickerOf(event)
        if (
            event.key !== "Escape" ||
            !pickerEl?.hasAttribute(Const.attributes.detailPickerOpen) ||
            document.fullscreenElement
        ) {
            return
        }
        const inputEl = pickerEl.querySelector("input")
        const isListOpen = inputEl.getAttribute("aria-expanded") === "true"
        if (isListOpen && event.target === inputEl) {
            return
        }
        event.preventDefault()
        event.stopPropagation()
        if (isListOpen) {
            Alpine.$data(pickerEl).hideListbox()
        } else {
            pickerEl.reset()
        }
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

    async function showChanged({ assetIds }) {
        afterChange({ assetIds: [], only })

        const { assetId, stack } = detailStack.shown()
        if (!(stack?.ids ?? [assetId]).some((id) => assetIds.includes(id))) {
            return
        }
        const byPointer = isLastPressByPointer()
        const targets = focusTargets(document.activeElement)
        await detailPanel.reload()
        if (targets && document.activeElement === document.body) {
            focusBack(
                [...targets, OPEN_BUTTON]
                    .map((selector) => document.querySelector(selector))
                    .find(Boolean),
                byPointer,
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

    return { start, isOpen, isSaving, save }
}
