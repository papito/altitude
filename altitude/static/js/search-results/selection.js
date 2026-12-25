import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { totalLabel } from "../common/total-label.js"
import {
    loadedAssetIds,
    loadedThumbnails,
    thumbnailOf,
    thumbnailsOf,
} from "./cells.js"
import { hiddenBy } from "./stack-badges.js"

/**
 * SELECTION
 *
 * The `selectedAssets` store holds the Selection, the one place it changes, in one of two forms:
 * - Picked assets: a reactive `Set` of their IDs.
 * - The all state (`isAll`), after Select all: everything the results hold, shown in the grid or not,
 *   but the Exclusions. It has no picked IDs, so whoever sends IDs asks `isAll` first, and how many
 *   it holds is the results' total, which may be capped: `label` and `countLabel` word it.
 * Unpicking an asset ends the all state: the cells the grid holds stay picked, without that one and
 * without the Exclusions. Excluding one keeps it. An asset that leaves the results by an action leaves
 * the store too, picked or excluded (`forget`).
 *
 * Each change paints every thumbnail it touches (a Location grouping holds an asset once per
 * Location), so the DOM never has to be asked what is selected. The server renders a cell with no
 * paint, so a page arriving in the grid is painted as it lands (`paintCells`). The DOM is not
 * reactive, so cells entering or leaving the grid bump a counter (`noteGridChange`) for group
 * headers to recount.
 *
 * What a click on a thumbnail does:
 * - On its image, plain: opens the asset's detail (the image's own htmx request).
 * - On its checkmark, or on its image with Shift: toggles its asset. The minus of an excluded cell is
 *   the checkmark element too, so a click on it puts the asset back.
 * - Anywhere on it with Shift and Ctrl or Cmd: excludes its asset from the all state, or puts it back.
 *   Either modifier counts on every platform; a Mac's browser turns Ctrl+click into its context menu
 *   and reports no click, so there it is Cmd.
 */

const SELECTED_CLASS = "selected"
const EXCLUDED_CLASS = "excluded"
const DRAGGED_CLASS = "masked"

export function createSelectedAssetsStore() {
    return {
        // The picked assets, none in the all state
        ids: new Set(),

        isAll: false,

        // The Exclusions' asset IDs, none outside the all state
        exclusions: new Set(),

        // How many assets each picked one hides in its Stack, noted as its cell is painted: the cell may be folded away later
        hidden: new Map(),

        // Whether the Selection is being dragged as a batch, which dims its thumbnails
        dragging: false,

        // Bumped whenever cells enter or leave the grid
        gridVersion: 0,

        get isEmpty() {
            return !this.isAll && this.ids.size === 0
        },

        /** How many assets are picked, as `toArray` holds them: 0 in the all state, which `isEmpty` tells from nothing */
        get size() {
            return this.ids.size
        },

        /** How many more assets the Stacks of the picked ones hold, which an op on these takes too: 0 in the all state */
        get hiddenCount() {
            return this.toArray().reduce(
                (count, id) => count + (this.hidden.get(id) ?? 0),
                0,
            )
        },

        get excludedCount() {
            return this.exclusions.size
        },

        /**
         * Whether Select all has something to do: the results hold something, and not all of it is
         * selected. Picked assets count as not all, even when they are every match
         */
        get canSelectAll() {
            return (
                resultsTotal().count > 0 &&
                (!this.isAll || this.excludedCount > 0)
            )
        },

        /**
         * Whether the Exclusions are everything the results hold, so nothing is left of it for an op to take.
         * A capped total says that more match than it counts, so something is left whatever is excluded
         */
        get isAllExcluded() {
            const { count, isCapped } = resultsTotal()
            return (
                this.excludedCount > 0 &&
                !isCapped &&
                this.excludedCount >= count
            )
        },

        get label() {
            if (!this.isAll) {
                const more =
                    this.hiddenCount > 0
                        ? `, ${this.hiddenCount} more in stacks`
                        : ""
                return `${this.size} selected${more}`
            }
            const except =
                this.excludedCount > 0 ? ` except ${this.excludedCount}` : ""
            return `All ${resultsTotal().label} selected${except}`
        },

        /**
         * What follows "all" wherever everything the results hold is worded, in the all state or not:
         * their total, a capped one with its "+", and the Exclusions if any. "1234", "1234 but 3"
         */
        get allLabel() {
            const but =
                this.excludedCount > 0 ? ` but ${this.excludedCount}` : ""
            return `${resultsTotal().label}${but}`
        },

        /** How many the Selection holds, where only a number fits: "12", "1231", "10000+" */
        get countLabel() {
            if (!this.isAll) {
                return `${this.size}`
            }

            const { count, isCapped } = resultsTotal()
            return totalLabel(count - this.excludedCount, isCapped)
        },

        /** `countLabel`, with what the picked Stacks hide where they do: "3 +12" */
        get shortLabel() {
            return this.hiddenCount > 0
                ? `${this.countLabel} +${this.hiddenCount}`
                : this.countLabel
        },

        contains(id) {
            return this.isAll ? !this.excludes(id) : this.ids.has(id)
        },

        excludes(id) {
            return this.exclusions.has(id)
        },

        /** The picked assets alone: empty in the all state */
        toArray() {
            return Array.from(this.ids)
        },

        excludedIds() {
            return Array.from(this.exclusions)
        },

        /** Enters the all state, or clears its Exclusions */
        selectAll() {
            this.isAll = true
            this.ids.clear()
            this.exclusions.clear()
            paintGrid(this)
        },

        /** In the all state this puts an Exclusion back */
        select(id) {
            if (this.contains(id)) {
                return
            }

            if (this.isAll) {
                this.exclusions.delete(id)
            } else {
                this.ids.add(id)
            }
            paint(this, id)
        },

        /**
         * Unpicks these assets. In the all state this ends it, with none given as well: a group with
         * no cell loaded has none to name
         */
        deselect(ids) {
            if (this.isAll) {
                endAll(this, ids)
                return
            }

            ids.forEach((id) => this.ids.delete(id))
            paintGrid(this)
        },

        /** In the all state this ends it, but for an Exclusion, which goes back into the Selection */
        toggle(id) {
            if (this.contains(id)) {
                this.deselect([id])
            } else {
                this.select(id)
            }
        },

        /** Marks or clears an Exclusion. With picked assets there is nothing to exclude from, so it toggles the pick */
        toggleExclusion(id) {
            if (!this.isAll || this.excludes(id)) {
                this.toggle(id)
                return
            }

            this.exclusions.add(id)
            paint(this, id)
        },

        /**
         * Marks these assets as Exclusions, in one pass over the grid; one marked already stays so. With
         * picked assets there is nothing to exclude from, and nothing changes
         */
        exclude(ids) {
            if (!this.isAll) {
                return
            }

            ids.forEach((id) => this.exclusions.add(id))
            paintGrid(this)
        },

        /**
         * Forgets assets that have left the results and taken their cells along: a Batch op must not
         * take a picked one that is no longer shown, and the total no longer counts an excluded one
         */
        forget(ids) {
            ids.forEach((id) => {
                this.ids.delete(id)
                this.exclusions.delete(id)
            })
        },

        reset() {
            this.isAll = false
            this.ids.clear()
            this.exclusions.clear()
            paintGrid(this)
        },

        /**
         * Dims every selected thumbnail until the drag ends, those selected and those landing in the
         * grid meanwhile too
         */
        setDragging(dragging) {
            this.dragging = dragging
            paintGrid(this)
        },

        /** Paints cells that have just entered the grid, and no other, as the store holds their assets */
        paintCells(cellEls) {
            cellEls.forEach((cellEl) =>
                paintThumbnail(this, thumbnailOf(cellEl)),
            )
        },

        noteGridChange() {
            this.gridVersion++
        },
    }
}

function resultsTotal() {
    return Alpine.store(Const.state.resultsTotal)
}

/** Ends the all state: the assets the grid holds become the picked ones, without `unpickedIds` and the Exclusions */
function endAll(store, unpickedIds) {
    const unpicked = new Set(unpickedIds)
    const picked = loadedAssetIds().filter(
        (id) => store.contains(id) && !unpicked.has(id),
    )

    store.isAll = false
    store.exclusions.clear()
    picked.forEach((id) => store.ids.add(id))
    paintGrid(store)
}

/** Paints every thumbnail box of the asset as the store holds it */
function paint(store, id) {
    thumbnailsOf(id).forEach((thumbnailEl) =>
        paintThumbnail(store, thumbnailEl),
    )
}

/** Paints the whole grid in one pass, where a query per asset would search it up to 600 times over */
function paintGrid(store) {
    loadedThumbnails().forEach((thumbnailEl) =>
        paintThumbnail(store, thumbnailEl),
    )
}

function paintThumbnail(store, thumbnailEl) {
    const { assetId } = thumbnailEl.dataset
    const selected = store.contains(assetId)
    if (selected && !store.isAll) {
        store.hidden.set(assetId, hiddenBy(thumbnailEl))
    }
    thumbnailEl.classList.toggle(SELECTED_CLASS, selected)
    thumbnailEl.classList.toggle(EXCLUDED_CLASS, store.excludes(assetId))
    thumbnailEl.classList.toggle(DRAGGED_CLASS, selected && store.dragging)
}

/**
 * Binds the grid's one click listener. `#assets` is replaced on every search, so this runs once per
 * displayed grid; the guard keeps a re-hydration of the same grid from binding a second one.
 */
export function bindAssetSelection({ assetsElement }) {
    if (assetsElement.dataset.appSelectionBound === "true") {
        return
    }

    assetsElement.dataset.appSelectionBound = "true"

    assetsElement.addEventListener("click", (event) => {
        const target = event.target instanceof Element ? event.target : null
        const assetId = target?.closest(`[${Const.attributes.assetId}]`)
            ?.dataset.assetId

        if (!assetId) {
            return
        }

        const selectedAssets = Alpine.store(Const.state.selectedAssets)

        if (event.shiftKey && (event.ctrlKey || event.metaKey)) {
            selectedAssets.toggleExclusion(assetId)
        } else if (
            target.closest(".checkmark") ||
            (target.matches("img") && event.shiftKey)
        ) {
            selectedAssets.toggle(assetId)
        }
    })
}
