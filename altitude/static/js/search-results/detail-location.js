import { Alpine } from "../lib/alpine.esm.min.js"
import { LOCATIONS } from "../assets/after-change.js"
import { numberOfAssets } from "../common/asset-count.js"
import { askInDialog, STAY } from "../common/choice-dialog.js"
import { focusBack, isLastPressByPointer } from "../common/focus.js"
import { getActiveModalHost, ModalHost } from "../common/modal.js"
import { Const } from "../constants.js"

const PICKER = `[${Const.attributes.detailPicker}="location"]`
const OPEN_BUTTON = `${PICKER} [${Const.attributes.detailPick}]`
const LINK = `[${Const.attributes.detailLocation}]`

export function createDetailLocation({
    detailPanel,
    detailStack,
    assetActions,
    afterChange,
}) {
    const savingIds = new Set()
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
            if (
                event.target.closest?.(OPEN_BUTTON) &&
                !savingIds.has(detailStack.shown().assetId)
            ) {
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
            if (pickerEl) {
                pick(pickerEl)
            }
        })
    }

    function isOpen() {
        return getActiveModalHost() === ModalHost.assetDetail
    }

    function pickerOf(event) {
        return event.target.closest?.(PICKER)
    }

    function openPicker(pickerEl) {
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

    async function pick(pickerEl) {
        const { assetId, stack } = detailStack.shown()
        const locationId = pickerEl.querySelector("input").value
        const name = pickerEl
            .querySelector(
                `[${Const.attributes.optionId}="${CSS.escape(locationId)}"]`,
            )
            .getAttribute(Const.attributes.optionOwnName)
        const others = JSON.parse(
            pickerEl.getAttribute(Const.attributes.stackOthers),
        )
        pickerEl.reset()

        const choice = await chooseAssets({ locationId, name, stack, others })
        if (
            choice === STAY ||
            !isOpen() ||
            detailStack.shown().assetId !== assetId
        ) {
            return
        }
        const alone = choice === "alone"
        save(assetId, {
            locationId,
            name,
            assetIds: alone ? [assetId] : stack.ids,
            alone,
        })
    }

    async function chooseAssets({ locationId, name, stack, others }) {
        const { [locationId]: alreadyThere = 0, ...elsewhere } = others
        if (!stack || alreadyThere === stack.ids.length - 1) {
            return "alone"
        }

        const leaving = Object.values(elsewhere).reduce(
            (sum, count) => sum + count,
            0,
        )
        const dialogEl = document.getElementById("detailLocationDialog")
        dialogEl.querySelector(
            `[${Const.attributes.detailLocationMessage}]`,
        ).textContent =
            `Set the Location to “${name}” for this asset only, or for all ${stack.ids.length} in the stack?`
        dialogEl.querySelector(
            `[${Const.attributes.detailLocationWarning}]`,
        ).textContent = leaving
            ? `Setting the whole stack takes ${numberOfAssets(leaving)} out of another Location.`
            : ""
        document.getElementById("detailLocationWarning").hidden = !leaving
        return askInDialog(dialogEl, { destructive: "stack" })
    }

    async function save(assetId, change) {
        savingIds.add(assetId)
        try {
            const answer = await assetActions.putAssetsLocation(change)
            if (!answer) {
                return
            }
            assetActions.reportSetLocation({ ...change, ...answer }, (undone) =>
                afterUndo(change, undone),
            )
            unfollowed.add(change)
            if (isOpen()) {
                await showChanged(change)
            } else {
                flush()
            }
        } finally {
            savingIds.delete(assetId)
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
        afterChange({ assetIds: [], only: LOCATIONS })

        const { assetId, stack } = detailStack.shown()
        if (!(stack?.ids ?? [assetId]).some((id) => assetIds.includes(id))) {
            return
        }
        const byPointer = isLastPressByPointer()
        const hadFocus = document.activeElement?.closest(`${PICKER}, ${LINK}`)
        await detailPanel.reload()
        if (hadFocus && document.activeElement === document.body) {
            focusBack(
                document.querySelector(`${LINK}, ${OPEN_BUTTON}`),
                byPointer,
                { preventScroll: true },
            )
        }
    }

    function flush() {
        if (unfollowed.size === 0 && !hasUndone) {
            return
        }
        const searchParams = Alpine.store(Const.state.searchParams)
        const assetIds = [...unfollowed].flatMap((change) => change.assetIds)
        const regrouped =
            hasUndone ||
            searchParams.isGroupedByLocation() ||
            Boolean(searchParams.shownParams().locationId)
        unfollowed.clear()
        hasUndone = false
        afterChange({ assetIds, regrouped, only: LOCATIONS })
    }

    return { start }
}
