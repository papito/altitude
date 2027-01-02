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

const SELECTED_CLASS = "selected"
const EXCLUDED_CLASS = "excluded"
const DRAGGED_CLASS = "masked"

export function createSelectedAssetsStore() {
    return {
        ids: new Set(),

        isAll: false,

        isListed: false,

        exclusions: new Set(),

        hidden: new Map(),

        dragging: false,

        gridVersion: 0,

        canSelectVisible: false,

        listing: null,

        get isEmpty() {
            return !this.isAll && this.ids.size === 0
        },

        get mayIncludeUnseen() {
            return this.isListed && this.ids.size > 0
        },

        get isListing() {
            const { shown } = Alpine.store(Const.state.searchParams)
            return this.listing?.results === shown
        },

        get size() {
            return this.ids.size
        },

        get hiddenCount() {
            return this.toArray().reduce(
                (count, id) => count + (this.hidden.get(id) ?? 0),
                0,
            )
        },

        get canStack() {
            return !this.mayIncludeUnseen && this.size > 1
        },

        get canUnstack() {
            return !this.mayIncludeUnseen && this.hiddenCount > 0
        },

        get excludedCount() {
            return this.exclusions.size
        },

        get canSelectAll() {
            return (
                resultsTotal().count > 0 &&
                (!this.isAll || this.excludedCount > 0)
            )
        },

        get isAllExcluded() {
            const { count, isCapped } = resultsTotal()
            return (
                this.excludedCount > 0 &&
                !isCapped &&
                this.excludedCount >= count
            )
        },

        get labelParts() {
            if (!this.isAll) {
                return [
                    { kind: "words", text: "Selected:" },
                    { kind: "count", text: this.shortLabel },
                    ...(this.hiddenCount > 0
                        ? [{ kind: "stacked", text: "stacked" }]
                        : []),
                ]
            }

            const all = [
                { kind: "words", text: "All" },
                { kind: "count", text: resultsTotal().label },
            ]
            return this.excludedCount > 0
                ? [
                      ...all,
                      { kind: "words", text: "selected except" },
                      { kind: "count", text: this.excludedCount },
                  ]
                : [...all, { kind: "words", text: "selected" }]
        },

        get label() {
            return this.labelParts.map(({ text }) => text).join(" ")
        },

        get allLabel() {
            const but =
                this.excludedCount > 0 ? ` but ${this.excludedCount}` : ""
            return `${resultsTotal().label}${but}`
        },

        get countLabel() {
            if (!this.isAll) {
                return `${this.size}`
            }

            const { count, isCapped } = resultsTotal()
            return totalLabel(count - this.excludedCount, isCapped)
        },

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

        toArray() {
            return Array.from(this.ids)
        },

        excludedIds() {
            return Array.from(this.exclusions)
        },

        selectAll() {
            this.isAll = true
            this.ids.clear()
            this.exclusions.clear()
            paintGrid(this)
        },

        replaceWith(ids) {
            this.isAll = false
            this.isListed = false
            this.ids = new Set(ids)
            this.exclusions.clear()
            paintGrid(this)
        },

        replaceWithMatches(matches) {
            this.hidden = new Map(matches.map(({ id, hidden }) => [id, hidden]))
            this.replaceWith(matches.map(({ id }) => id))
            this.isListed = true
        },

        select(id) {
            if (this.contains(id)) {
                return
            }

            if (this.isAll) {
                this.exclusions.delete(id)
            } else {
                this.isListed = this.mayIncludeUnseen
                this.ids.add(id)
            }
            paint(this, id)
        },

        deselect(ids) {
            if (this.isAll) {
                endAll(this, ids)
                return
            }

            ids.forEach((id) => this.ids.delete(id))
            paintGrid(this)
        },

        toggle(id) {
            if (this.contains(id)) {
                this.deselect([id])
            } else {
                this.select(id)
            }
        },

        toggleExclusion(id) {
            if (!this.isAll || this.excludes(id)) {
                this.toggle(id)
                return
            }

            this.exclusions.add(id)
            paint(this, id)
        },

        exclude(ids) {
            if (!this.isAll) {
                return
            }

            ids.forEach((id) => this.exclusions.add(id))
            paintGrid(this)
        },

        forget(ids) {
            ids.forEach((id) => {
                this.ids.delete(id)
                this.exclusions.delete(id)
            })
        },

        reset() {
            this.replaceWith([])
        },

        setDragging(dragging) {
            this.dragging = dragging
            paintGrid(this)
        },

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

function endAll(store, unpickedIds) {
    const unpicked = new Set(unpickedIds)
    store.replaceWith(
        loadedAssetIds().filter(
            (id) => store.contains(id) && !unpicked.has(id),
        ),
    )
}

function paint(store, id) {
    thumbnailsOf(id).forEach((thumbnailEl) =>
        paintThumbnail(store, thumbnailEl),
    )
}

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

        if (!event.shiftKey && (event.ctrlKey || event.metaKey)) {
            selectedAssets.toggleExclusion(assetId)
        } else if (
            target.closest(".checkmark") ||
            (target.matches("img") && event.shiftKey)
        ) {
            selectedAssets.toggle(assetId)
        }
    })
}
