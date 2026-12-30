import { Alpine } from "../lib/alpine.esm.min.js"
import { carriedBy } from "../alpine/components/filter-combobox.js"
import { LOCATIONS } from "../assets/after-change.js"
import { numberOfAssets } from "../common/asset-count.js"
import { askInDialog, STAY } from "../common/choice-dialog.js"
import { Const } from "../constants.js"
import { createDetailPicker } from "./detail-picker.js"

const KIND = "location"
const LINE = `[${Const.attributes.detailLine}="${KIND}"]`
const REMOVE_BUTTON = `${LINE} [${Const.attributes.chipRemove}]`

function stackOthers() {
    return JSON.parse(
        document
            .querySelector(`${LINE} [${Const.attributes.stackOthers}]`)
            .getAttribute(Const.attributes.stackOthers),
    )
}

function ask({ title, message, warning = "" }) {
    const dialogEl = document.getElementById("detailLocationDialog")
    const write = (attribute, text) => {
        dialogEl.querySelector(`[${attribute}]`).textContent = text
    }
    document.getElementById("detailLocationDialogTitle").textContent = title
    write(Const.attributes.detailLocationMessage, message)
    write(Const.attributes.detailLocationWarning, warning)
    document.getElementById("detailLocationWarning").hidden = !warning
    return askInDialog(dialogEl, { destructive: "stack" })
}

export function createDetailLocation({
    detailPanel,
    detailStack,
    assetActions,
    afterChange,
}) {
    const picker = createDetailPicker({
        kind: KIND,
        only: LOCATIONS,
        detailPanel,
        detailStack,
        afterChange,
        onPick: set,
        focusTargets: (focusedEl) =>
            focusedEl?.closest(LINE)
                ? [`${LINE} [${Const.attributes.detailLocation}]`]
                : null,
        follow,
    })

    function start() {
        picker.start()
        document.addEventListener("click", (event) => {
            const buttonEl = event.target.closest?.(REMOVE_BUTTON)
            if (buttonEl) {
                remove(buttonEl)
            }
        })
    }

    function set({ id: locationId, name }) {
        change({
            choose: (stack) => chooseToSet({ locationId, name, stack }),
            send: (assets) =>
                assetActions.putAssetsLocation({ locationId, ...assets }),
            report: (answer, afterUndo) =>
                assetActions.reportSetLocation(
                    { locationId, name, ...answer },
                    afterUndo,
                ),
        })
    }

    function remove(buttonEl) {
        const { id: locationId, label: name } = carriedBy(
            buttonEl.closest(`[${Const.attributes.optionId}]`),
        )
        change({
            choose: () => chooseToRemove({ locationId, name }),
            send: (assets) =>
                assetActions.deleteAssetsFromLocation({
                    locationId,
                    ...assets,
                }),
            report: (answer, afterUndo) =>
                assetActions.reportRemovedFromLocation(
                    { ...answer, name },
                    afterUndo,
                ),
        })
    }

    async function change({ choose, send, report }) {
        const { assetId, stack } = detailStack.shown()
        const choice = await choose(stack)
        if (
            choice === STAY ||
            !picker.isOpen() ||
            detailStack.shown().assetId !== assetId ||
            picker.isSaving((saving) => saving.assetId === assetId)
        ) {
            return
        }
        const alone = choice === "alone"
        const assetIds = alone ? [assetId] : stack.ids
        picker.save(
            { assetId, assetIds },
            { send: () => send({ assetIds, alone }), report },
        )
    }

    function chooseToSet({ locationId, name, stack }) {
        const { [locationId]: alreadyThere = 0, ...elsewhere } = stackOthers()
        if (!stack || alreadyThere === stack.ids.length - 1) {
            return "alone"
        }

        const leaving = Object.values(elsewhere).reduce(
            (sum, count) => sum + count,
            0,
        )
        return ask({
            title: "Set location",
            message: `Set the Location to “${name}” for this asset only, or for all ${stack.ids.length} in the stack?`,
            warning: leaving
                ? `Setting the whole stack takes ${numberOfAssets(leaving)} out of another Location.`
                : "",
        })
    }

    function chooseToRemove({ locationId, name }) {
        const others = stackOthers()[locationId]
        return others
            ? ask({
                  title: "Remove from location",
                  message: `Remove this asset only from “${name}”, or all ${others + 1} in the stack that are there?`,
              })
            : "alone"
    }

    function follow({ changes, hasUndone }) {
        const searchParams = Alpine.store(Const.state.searchParams)
        afterChange({
            assetIds: changes.flatMap((change) => change.assetIds),
            regrouped:
                hasUndone ||
                searchParams.isGroupedByLocation() ||
                Boolean(searchParams.shownParams().locationId),
            only: LOCATIONS,
        })
    }

    return { start }
}
