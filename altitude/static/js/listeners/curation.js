import { Alpine } from "../lib/alpine.esm.min.js"
import { requestCuration } from "../alpine/components/curation.js"
import { isModalActiveOrOpening } from "../common/modal.js"
import { showWarningSnackBar } from "../common/snackbar.js"
import { Const } from "../constants.js"
import { context } from "../context.js"
import { removeAssetsFromGrid } from "../search-results/cell-removal.js"
import { assetIdOf, cellsOf, thumbnailOf } from "../search-results/cells.js"
import { removeCurateButtons } from "../search-results/date-groups.js"
import { searchAgain } from "../search-results/search.js"
import { hiddenBy } from "../search-results/stack-badges.js"

const CURATE_PARAM = "curate"

/**
 * Opens Curation on the Sequence `?curate=` names, over the page's first results; the first search drops
 * the parameter from the URL, so a reload shows the grid. Without a Curate Permission the parameter is
 * ignored, since the server would refuse Curation.
 */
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

/**
 * Where Asset detail resumes when Curation closes: the asset it left or, when that was recycled, the
 * nearest remaining cell, next before previous; null when none is left. Read before the recycled cells
 * leave the grid.
 */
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

/**
 * Reopens Asset detail where Curation left it, through its cell as a click would, so stepping goes on
 * from there, unless another dialog has taken over from Curation or is taking over (one opened over
 * Curation released it a tick before it shows itself). A search the close ran (`searching`) replaces the
 * grid and its cells, so it is awaited and the detail resumes through the asset's cell in the new grid,
 * the first when a Location grouping holds several. The new grid holds its first page alone: an asset
 * further down has no cell there, and Asset detail resumes with nowhere to step, as from a map pin.
 */
async function resumeAssetDetail(app, { assetId, cellEl }, searching) {
    if (searching) {
        try {
            await searching
        } catch (error) {
            // The search reports its own failure; the old grid, and the cell, are still there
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

/**
 * Loads Curation's shell. `htmx.ajax` takes no timeout of its own, so the request's is set as htmx
 * configures it: the load gives up after `Const.http.requestTimeoutMs`, as every request of Curation does.
 */
function loadCurationShell(app) {
    const hostEl = document.getElementById("curationModalContent")
    const timingOut = (event) => {
        if (event.target === hostEl) {
            hostEl.removeEventListener("htmx:config:request", timingOut)
            event.detail.ctx.request.timeout = Const.http.requestTimeoutMs
        }
    }
    hostEl.addEventListener("htmx:config:request", timingOut)

    htmx.ajax("GET", `/htmx/curation/r/${app.context.getRepoId()}`, {
        target: "#curationModalContent",
        swap: "innerHTML",
    })
}

/** Whether the grid would be wrong with no more than the recycled asset's cells gone: it has none, or another asset takes its place */
function leavesCellsUntold(assetId) {
    const [cellEl] = cellsOf(assetId)
    return !cellEl || hiddenBy(thumbnailOf(cellEl)) > 0
}

/**
 * The Detail panel's Curation link opens Curation in place on a plain click, keeping Asset detail's
 * place; Asset detail comes back there when Curation closes (`resumeAssetDetail`). A modified or middle
 * click is left to the browser's new tab (`openCurationInLocation`).
 */
export function registerCurationListeners(app) {
    // Asset detail's place while Curation is open over it
    let resumeDetail = null

    document.body.addEventListener("click", (event) => {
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
        app.dispatch(Const.events.curateRequested, {
            sequenceId: linkEl.getAttribute(Const.attributes.curateSequence),
            resumeDetail: {
                assetId: linkEl
                    .closest(`[${Const.attributes.appAssetId}]`)
                    .getAttribute(Const.attributes.appAssetId),
                cellEl: app.searchDetailCoordinator.currentCellEl(),
            },
        })
    })

    document.body.addEventListener(Const.events.curateRequested, (event) => {
        const { resumeDetail: place = null, ...entry } = event.detail ?? {}
        resumeDetail = place
        requestCuration(entry)
        loadCurationShell(app)
    })

    /**
     * The server refuses a selection over the cap too, but the generic refusal report gives only the
     * path and status, so the reason is told here
     */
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

            app.dispatch(Const.events.curateRequested, { assetIds })
        },
    )

    document.body.addEventListener(Const.events.curationChanged, () => {
        app.afterChange()
    })

    /**
     * A write that was out when Curation closed has settled since. The close searched already, but that search may have come
     * before the write's commit, so the grid and the counts are read again; the closed session's answer itself is dropped.
     * The snackbar's Undo sends this too, as the grid has no cells for the frames it brought back.
     */
    document.body.addEventListener(Const.events.curationWriteSettled, () => {
        app.afterChange({ left: true })
    })

    /**
     * The selection is reset however Curation ended, or the next selection would be additive. The grid
     * keeps its scroll: recycled frames leave it as Recycle takes them, a cleared Sequence's group loses
     * its Curate button, and kept frames stay under their old header until the next search; a later page
     * that holds one again, under No sequence, brings no second cell (`dropRepeatedCells` in
     * `infinite-scroll.js`). The grid searches again instead when
     * it cannot tell the counts from its cells: the map has none, a recycled frame with no cell (on a
     * page not loaded, as a walk of the queue leaves most) leaves the total and its group's count where
     * they were, a recycled primary leaves its place to an asset that its Stack hid, and with Curate own alone a Curate button counts the account's frames, which a header's
     * count does not; and when a write was out as Curation closed, or gave up, whose outcome is unknown,
     * when the counts are read again too, since no `curationChanged` told them of it.
     */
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
