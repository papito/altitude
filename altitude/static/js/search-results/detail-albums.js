import { Alpine } from "../lib/alpine.esm.min.js"
import { carriedBy } from "../alpine/components/filter-combobox.js"
import { ALBUMS } from "../assets/after-change.js"
import { Const } from "../constants.js"
import { cellsOf } from "./cells.js"
import { createDetailPicker, pickerSelector } from "./detail-picker.js"

const KIND = "album"
const PICKER = pickerSelector(KIND)
const REMOVE_BUTTON = `${PICKER} [${Const.attributes.chipRemove}]`
const CHIP = `[${Const.attributes.optionId}]`

const removeSelectorOf = (chipEl) =>
    `${PICKER} [${Const.attributes.optionId}="${CSS.escape(carriedBy(chipEl).id)}"] [${Const.attributes.chipRemove}]`

const isInGrid = (assetId) => cellsOf(assetId).length > 0

export function createDetailAlbums({
    detailPanel,
    detailStack,
    assetActions,
    afterChange,
}) {
    const picker = createDetailPicker({
        kind: KIND,
        only: ALBUMS,
        detailPanel,
        detailStack,
        afterChange,
        onPick: add,
        focusTargets,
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

    function shownAssets() {
        const { assetId, stack } = detailStack.shown()
        const primaryId = stack?.ids[0] ?? assetId
        return {
            assetId,
            primaryId,
            assetIds: stack && assetId === primaryId ? stack.ids : [assetId],
        }
    }

    function add({ id: albumId, name }) {
        const assets = shownAssets()
        const target = albumId ? { albumId } : { name }
        picker.save(
            { ...assets, albumId, isAdded: true },
            {
                send: () =>
                    assetActions.putAssetsInAlbum({
                        ...target,
                        assetIds: [assets.assetId],
                    }),
                report: assetActions.reportAddedToAlbum,
            },
        )
    }

    function remove(buttonEl) {
        const { id: albumId, label: name } = carriedBy(buttonEl.closest(CHIP))
        const assets = shownAssets()
        const isSaving = picker.isSaving(
            (change) =>
                change.assetId === assets.assetId && change.albumId === albumId,
        )
        if (isSaving) {
            return
        }
        picker.save(
            { ...assets, albumId, isAdded: false },
            {
                send: () =>
                    assetActions.deleteAssetsFromAlbum({
                        albumId,
                        assetIds: [assets.assetId],
                    }),
                report: (answer, afterUndo) =>
                    assetActions.reportRemovedFromAlbum(
                        { ...answer, name },
                        afterUndo,
                    ),
            },
        )
    }

    function focusTargets(focusedEl) {
        if (!focusedEl?.closest(PICKER)) {
            return null
        }
        const chipEls = [...document.querySelectorAll(REMOVE_BUTTON)].map(
            (buttonEl) => buttonEl.closest(CHIP),
        )
        const at = chipEls.indexOf(focusedEl.closest(CHIP))
        return at < 0 ? [] : chipEls.slice(at).map(removeSelectorOf)
    }

    function follow({ changes, hasUndone }) {
        const shownAlbumId = Alpine.store(
            Const.state.searchParams,
        ).shownAlbumId()
        const ofShownAlbum = changes.filter(
            (change) => change.albumId === shownAlbumId,
        )

        const leftIds = new Set()
        for (const { assetIds, isAdded } of ofShownAlbum) {
            assetIds.forEach((id) =>
                isAdded ? leftIds.delete(id) : leftIds.add(id),
            )
        }
        afterChange({ assetIds: [...leftIds], left: true, only: ALBUMS })

        const isMissing = ({ assetId, primaryId, isAdded }) =>
            isAdded &&
            !leftIds.has(assetId) &&
            ![assetId, primaryId].some(isInGrid)
        if (hasUndone || ofShownAlbum.some(isMissing)) {
            afterChange({ came: true, only: ALBUMS })
        }
    }

    return { start }
}
