import { Const } from "../../constants.js"
import { context } from "../../context.js"
import Split from "../../lib/split.es.js"
import { effectiveSide, isVerticalAxis } from "../../common/explorer-dock.js"

const DEFAULT_SIZES = [50, 50]
const MIN_SIZE = 120
const { main: MAIN, duplicate: DUPLICATE } = Const.people.panes
const KNOWN_BUCKETS = Object.values(Const.people.buckets)

const LEGACY_PANES = { [MAIN]: "top", [DUPLICATE]: "bottom" }

const STACKED = "stacked"
const SIDE_BY_SIDE = "sideBySide"
const DIRECTIONS = { [STACKED]: "vertical", [SIDE_BY_SIDE]: "horizontal" }

export function peopleTab() {
    let splitInstance = null
    let onPeopleChanged = null
    let onDockSideChanged = null

    return {
        split: false,
        buckets: { [MAIN]: [Const.people.buckets.matched] },
        paneSizes: { [STACKED]: DEFAULT_SIZES, [SIDE_BY_SIDE]: DEFAULT_SIZES },

        init() {
            Object.assign(this, rememberedView())

            onPeopleChanged = () => this.reloadPanes()
            document.body.addEventListener(
                Const.events.peopleChanged,
                onPeopleChanged,
            )

            onDockSideChanged = () => {
                if (!this.split) {
                    return
                }
                this.closeSplit()
                this.$nextTick(() => this.openSplit())
            }
            document.body.addEventListener(
                Const.events.dockSideChanged,
                onDockSideChanged,
            )

            this.$watch("$store.searchParams.triaged", () => this.reloadPanes())

            this.loadPane(MAIN)
            if (this.split) {
                this.$nextTick(() => this.openSplit())
            }
        },

        destroy() {
            document.body.removeEventListener(
                Const.events.peopleChanged,
                onPeopleChanged,
            )
            document.body.removeEventListener(
                Const.events.dockSideChanged,
                onDockSideChanged,
            )
            onPeopleChanged = null
            onDockSideChanged = null
            this.closeSplit()
        },

        isOn(pane, bucket) {
            return this.bucketsOf(pane).includes(bucket)
        },

        toggle(pane, bucket) {
            const on = this.bucketsOf(pane)
            this.buckets[pane] = this.isOn(pane, bucket)
                ? on.filter((name) => name !== bucket)
                : [...on, bucket]
            this.remember()
            this.loadPane(pane)
        },

        toggleSplit() {
            if (this.split) {
                this.closeSplit()
                this.split = false
            } else {
                this.split = true
                if (!this.buckets[DUPLICATE]) {
                    this.buckets[DUPLICATE] = [...this.buckets[MAIN]]
                }
                this.$nextTick(() => this.openSplit())
            }
            this.remember()
        },

        loadPane(pane) {
            const listEl = this.paneEl(pane)?.querySelector(".list")
            if (!listEl) {
                return
            }

            htmx.ajax("GET", `/htmx/people/r/${context.getRepoId()}/list`, {
                target: listEl,
                swap: "innerHTML",
                values: {
                    pane,
                    buckets: this.bucketsOf(pane).join(","),
                    ...context.triagedVals(),
                },
            })
        },

        reloadPanes() {
            this.loadPane(MAIN)
            if (this.split) {
                this.loadPane(DUPLICATE)
            }
        },

        bucketsOf(pane) {
            return this.buckets[pane] ?? []
        },

        paneEl(pane) {
            return this.$root.querySelector(`[data-app-people-pane="${pane}"]`)
        },

        openSplit() {
            const panes = [this.paneEl(MAIN), this.paneEl(DUPLICATE)]
            if (panes.some((pane) => !pane)) {
                return
            }

            const axis = currentAxis()
            splitInstance = Split(panes, {
                direction: DIRECTIONS[axis],
                sizes: this.paneSizes[axis],
                minSize: MIN_SIZE,
                gutter: buildGutter,
                onDragEnd: (sizes) => {
                    this.paneSizes[axis] = sizes
                    this.remember()
                },
            })
            this.loadPane(DUPLICATE)
        },

        closeSplit() {
            splitInstance?.destroy()
            splitInstance = null
        },

        remember() {
            localStorage.setItem(
                Const.localStore.peopleView,
                JSON.stringify({
                    split: this.split,
                    buckets: this.buckets,
                    paneSizes: this.paneSizes,
                }),
            )
        },
    }
}

function currentAxis() {
    return isVerticalAxis(effectiveSide()) ? SIDE_BY_SIDE : STACKED
}

function buildGutter(index, direction) {
    const gutterEl = document.createElement("div")
    // Split.js names the direction the panes are stacked in, so its "vertical"
    // gutter is a horizontal line
    gutterEl.className = `gutter gutter-${direction} divider ${
        direction === "vertical" ? "horizontal" : "vertical"
    }`
    return gutterEl
}

function rememberedView() {
    const saved = remembered(Const.localStore.peopleView, null)
    const savedBuckets = (pane) =>
        saved?.buckets?.[pane] ?? saved?.buckets?.[LEGACY_PANES[pane]]

    const paneSizes = {
        [STACKED]: sizesOrDefault(saved?.paneSizes?.[STACKED]),
        [SIDE_BY_SIDE]: sizesOrDefault(saved?.paneSizes?.[SIDE_BY_SIDE]),
    }

    if (!Array.isArray(savedBuckets(MAIN))) {
        return {
            split: false,
            buckets: { [MAIN]: [Const.people.buckets.matched] },
            paneSizes,
        }
    }
    const buckets = { [MAIN]: knownBuckets(savedBuckets(MAIN)) }
    if (Array.isArray(savedBuckets(DUPLICATE))) {
        buckets[DUPLICATE] = knownBuckets(savedBuckets(DUPLICATE))
    }
    return { split: saved.split === true, buckets, paneSizes }
}

function knownBuckets(names) {
    return names.filter((name) => KNOWN_BUCKETS.includes(name))
}

function sizesOrDefault(sizes) {
    const isPercentage = (size) =>
        Number.isFinite(size) && size >= 0 && size <= 100
    return Array.isArray(sizes) &&
        sizes.length === 2 &&
        sizes.every(isPercentage)
        ? sizes
        : DEFAULT_SIZES
}

function remembered(key, fallback) {
    try {
        return JSON.parse(localStorage.getItem(key)) ?? fallback
    } catch {
        return fallback
    }
}
