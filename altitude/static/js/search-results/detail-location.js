import { Alpine } from "../lib/alpine.esm.min.js"
import { LOCATIONS } from "../assets/after-change.js"
import { numberOfAssets } from "../common/asset-count.js"
import { askInDialog, STAY } from "../common/choice-dialog.js"
import { Const } from "../constants.js"
import { createDetailPicker, pickerSelector } from "./detail-picker.js"

const KIND = "location"
const LINK = `[${Const.attributes.detailLocation}]`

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
        onPick: pick,
        focusTargets: (focusedEl) =>
            focusedEl?.closest(`${pickerSelector(KIND)}, ${LINK}`)
                ? [LINK]
                : null,
        follow,
    })

    async function pick({ id: locationId, name }, pickerEl) {
        const { assetId, stack } = detailStack.shown()
        const others = JSON.parse(
            pickerEl
                .querySelector(`[${Const.attributes.stackOthers}]`)
                .getAttribute(Const.attributes.stackOthers),
        )

        const choice = await chooseAssets({ locationId, name, stack, others })
        if (
            choice === STAY ||
            !picker.isOpen() ||
            detailStack.shown().assetId !== assetId
        ) {
            return
        }
        const alone = choice === "alone"
        const assetIds = alone ? [assetId] : stack.ids
        picker.save(
            { assetId, assetIds },
            {
                send: () =>
                    assetActions.putAssetsLocation({
                        locationId,
                        assetIds,
                        alone,
                    }),
                report: (answer, afterUndo) =>
                    assetActions.reportSetLocation(
                        { locationId, name, ...answer },
                        afterUndo,
                    ),
            },
        )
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

    return { start: picker.start }
}
