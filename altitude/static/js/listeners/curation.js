import { Alpine } from "../lib/alpine.esm.min.js"
import { requestCuration } from "../alpine/components/curation.js"
import { isModalActiveOrOpening } from "../common/modal.js"
import { showWarningSnackBar } from "../common/snackbar.js"
import { Const } from "../constants.js"
import { context } from "../context.js"
import { removeAssetsFromGrid } from "../search-results/cell-removal.js"
import {
    assetIdOf,
    cellsOf,
    isExternalAsset,
    thumbnailOf,
} from "../search-results/cells.js"
import { removeCurateButtons } from "../search-results/date-groups.js"
import { searchAgain } from "../search-results/search.js"
import { hiddenBy } from "../search-results/stack-badges.js"

const CURATE_PARAM = "curate"

export function openCurationInLocation(app) {
    const sequenceId = new URLSearchParams(window.location.search).get(
        CURATE_PARAM,
    )

    if (
        sequenceId &&
        context.holds(Const.permission.curateOwn, Const.permission.curateAll)
    ) {
        app.dispatch(Const.events.curateRequested, { sequenceId })
    }
}

function detailAfterCuration({ assetId, cellEl }, recycledIds) {
    const recycled = new Set(recycledIds)

    if (!recycled.has(assetId)) {
        return { assetId, cellEl }
    }

    const nearestCell = (direction) => {
        let el = cellEl?.[direction]

        while (
            el &&
            !(el.classList.contains("cell") && !recycled.has(assetIdOf(el)))
        ) {
            el = el[direction]
        }

        return el ?? null
    }

    const neighbourEl =
        nearestCell("nextElementSibling") ??
        nearestCell("previousElementSibling")

    return neighbourEl
        ? { assetId: assetIdOf(neighbourEl), cellEl: neighbourEl }
        : null
}

async function resumeAssetDetail(app, { assetId, cellEl }, searching) {
    if (searching) {
        try {
            await searching
        } catch (error) {
            console.debug("The grid's search after Curation failed", error)
        }
    }
    if (isModalActiveOrOpening()) {
        return
    }

    const resumedCellEl =
        searching && !cellEl?.isConnected
            ? (cellsOf(assetId)[0] ?? null)
            : cellEl
    htmx.ajax(
        "GET",
        `/htmx/asset/r/${app.context.getRepoId()}/modals/asset-detail/${assetId}`,
        {
            source: resumedCellEl?.querySelector("img[hx-get]"),
            target: "#imageDetailModalContent",
            swap: "innerHTML",
        },
    )
}

function loadCurationShell(app) {
    const hostEl = document.getElementById("curationModalContent")
    const timingOut = (event) => {
        if (event.target === hostEl) {
            hostEl.removeEventListener("htmx:config:request", timingOut)
            event.detail.ctx.request.timeout = Const.http.requestTimeoutMs
        }
    }
    // htmx.ajax() has no timeout option
    hostEl.addEventListener("htmx:config:request", timingOut)

    htmx.ajax("GET", `/htmx/curation/r/${app.context.getRepoId()}`, {
        target: "#curationModalContent",
        swap: "innerHTML",
    })
}

function leavesCellsUntold(assetId) {
    const [cellEl] = cellsOf(assetId)
    return !cellEl || hiddenBy(thumbnailOf(cellEl)) > 0
}

export function registerCurationListeners(app) {
    let resumeDetail = null

    document.body.addEventListener("click", async (event) => {
        const linkEl = event.target.closest?.(
            `[${Const.attributes.curateSequence}]`,
        )

        if (
            !linkEl ||
            event.ctrlKey ||
            event.metaKey ||
            event.shiftKey ||
            event.altKey
        ) {
            return
        }

        event.preventDefault()
        const detail = {
            sequenceId: linkEl.getAttribute(Const.attributes.curateSequence),
            resumeDetail: {
                assetId: linkEl
                    .closest(`[${Const.attributes.appAssetId}]`)
                    .getAttribute(Const.attributes.appAssetId),
                cellEl: app.searchDetailCoordinator.currentCellEl(),
            },
        }
        if (await app.detailPanel.beforeLeave()) {
            app.dispatch(Const.events.curateRequested, detail)
        }
    })

    document.body.addEventListener(Const.events.curateRequested, (event) => {
        const { resumeDetail: place = null, ...entry } = event.detail ?? {}
        resumeDetail = place
        requestCuration(entry)
        loadCurationShell(app)
    })

    document.body.addEventListener(
        Const.events.batchCurateRequested,
        (event) => {
            const assetIds = Alpine.store(Const.state.selectedAssets).toArray()
            const maxSelection = Number(event.target.dataset.maxSelection)

            if (assetIds.length > maxSelection) {
                showWarningSnackBar(
                    `Select up to ${maxSelection} images to compare.`,
                )
                return
            }

            const externalCount = assetIds.filter(isExternalAsset).length
            if (externalCount > 0 && assetIds.length - externalCount < 2) {
                showWarningSnackBar(
                    "Select at least two images outside External folders to compare.",
                )
                return
            }

            app.dispatch(Const.events.curateRequested, { assetIds })
        },
    )

    document.body.addEventListener(Const.events.curationChanged, () => {
        app.afterChange()
    })

    document.body.addEventListener(Const.events.curationWriteSettled, () => {
        app.afterChange({ left: true })
    })

    document.body.addEventListener(Const.events.curationClosed, (event) => {
        const { recycledIds, clearedSequenceIds, searchesAgain } = event.detail
        const detail =
            resumeDetail && detailAfterCuration(resumeDetail, recycledIds)
        resumeDetail = null

        Alpine.store(Const.state.selectedAssets).reset()

        let searching = null
        if (searchesAgain) {
            searching = app.afterChange({ left: true })
        } else if (recycledIds.length > 0 || clearedSequenceIds.length > 0) {
            const cellsCannotTell =
                Alpine.store(Const.state.searchParams).showsMap() ||
                recycledIds.some(leavesCellsUntold) ||
                !context.holds(Const.permission.curateAll)
            if (cellsCannotTell) {
                searching = searchAgain()
            } else {
                removeAssetsFromGrid(recycledIds)
                removeCurateButtons(clearedSequenceIds)
            }
        }

        if (detail) {
            resumeAssetDetail(app, detail, searching)
        }
    })
}
