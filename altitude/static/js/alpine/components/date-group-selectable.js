import { Alpine } from "../../lib/alpine.esm.min.js"
import { Const } from "../../constants.js"

export function initDateGroupSelectable() {
    return {
        get store() {
            return Alpine.store(Const.state.selectedAssets)
        },

        get allSelected() {
            const loaded = this.loadedCount

            return (
                this.selectedCount === loaded &&
                (this.store.isAll ||
                    (loaded > 0 && loaded >= this.totalCount()))
            )
        },

        get someSelected() {
            return (
                !this.allSelected &&
                (this.selectedCount > 0 ||
                    (this.store.isAll && this.loadedCount < this.totalCount()))
            )
        },

        get loadedCount() {
            return this.cellIds().length
        },

        get selectedCount() {
            return this.cellIds().filter((id) => this.store.contains(id)).length
        },

        paint(checkboxEl) {
            checkboxEl.checked = this.allSelected
            checkboxEl.indeterminate = this.someSelected
        },

        toggle() {
            const ids = this.cellIds()

            if (ids.every((id) => this.store.contains(id))) {
                this.store.deselect(ids)
            } else {
                ids.forEach((id) => this.store.select(id))
            }
        },

        totalCount() {
            return (
                Number(this.$root.querySelector(".count")?.dataset.count) || 0
            )
        },

        cellIds() {
            // Alpine cannot track the DOM read below; without this read the box
            // goes stale as cells come and go
            this.store.gridVersion

            const ids = []
            let el = this.$root.nextElementSibling

            while (el && !el.classList.contains("result-group")) {
                const id = el.querySelector?.(`[${Const.attributes.assetId}]`)
                    ?.dataset.assetId

                if (id) {
                    ids.push(id)
                }

                el = el.nextElementSibling
            }

            return ids
        },
    }
}
