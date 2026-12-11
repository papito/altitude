import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { reportFailure } from "../common/request-failure.js"
import { context } from "../context.js"
import { http } from "../http/client.js"
import { cellsOf, loadedAssetIds, thumbnailsOf } from "./cells.js"
import { TRIAGE_TODOS_FIELD } from "./metadata-fields.js"
import { keepingGridViewport } from "./page-window.js"
import { ALL, createTodoRefresh } from "./todo-refresh.js"

/**
 * TODO ROWS
 *
 * The TODO rows of Triage's cells read again after a change of their to-dos. When and of which
 * assets is `todo-refresh.js`'s; this module reads the rows and puts them in the cells.
 *
 * The refresh is on in Triage while the "Triage To-dos" switch is, whatever the results show, since
 * narrowed results (a Triage subset among them) have rows to keep current and no summary. Rows hidden
 * by the switch are not read; turning it on reads every loaded cell's (`viewSettings`).
 */
const todoRefresh = createTodoRefresh({
    isOn: () =>
        Boolean(Alpine.store(Const.state.currentView)?.isTriageView()) &&
        context.getGridMetadataFields().has(TRIAGE_TODOS_FIELD),
    assetIdsOf: (asked) =>
        asked === ALL
            ? loadedAssetIds()
            : asked.filter((assetId) => thumbnailsOf(assetId).length > 0),
    refresh: readTodoRows,
    onFailure: reportTodoRowsFailure,
    batchSize: Const.triage.maxTodoAssets,
})

/**
 * Reads the TODO rows of `assetIds` (any iterable) again; with none given, those of every loaded
 * cell, and with `NONE`, or an empty list, none (`todo-refresh.js`). A change asks after its own
 * write has answered, so the read sees it; one that touched no loaded cell asks for nothing.
 */
export function reloadTriageTodos(assetIds) {
    todoRefresh.ask(assetIds)
}

/**
 * One request for the rows of up to `Const.triage.maxTodoAssets` assets: an entry per asset, its row
 * or nothing. It gives up after `Const.http.requestTimeoutMs` (60 s), so one that never answers fails
 * and the reads after it go on. The server's own limit is PostgreSQL's read statement timeout, a
 * Setting (30 s by default), past which it answers a 503 that says so; under a longer one, or on
 * SQLite, which has none, the client's time can run out first, and the read is then logged as
 * getting no answer. The answer is parsed apart from the page, never swapped in: its entries are
 * templates, which the parser puts in the head when they come before any content of the body.
 */
async function readTodoRows(assetIds) {
    const response = await http.post(
        `/htmx/triage/r/${context.getRepoId()}/todos`,
        { assetIds },
        { responseType: "text", timeout: Const.http.requestTimeoutMs },
    )
    const answerDoc = new DOMParser().parseFromString(
        response.data,
        "text/html",
    )
    const entryEls = answerDoc.querySelectorAll(
        `template[${Const.attributes.appAssetId}]`,
    )

    // A row's height follows its badges, so cells anywhere above the screen can grow or shrink
    keepingGridViewport(document.getElementById("assets"), () => {
        for (const entryEl of entryEls) {
            swapTodoRow(
                entryEl.getAttribute(Const.attributes.appAssetId),
                entryEl.content.querySelector(`.${TRIAGE_TODOS_FIELD}`),
            )
        }
    })
}

/**
 * Every cell of the asset (one per Location under a Location grouping) takes the row anew at the
 * top of its metadata, or loses its row when the asset has none (`rowEl` null). A row's to-do fixed
 * inside its own Triage subset leaves the cell in the grid: only its badge goes.
 */
function swapTodoRow(assetId, rowEl) {
    for (const cellEl of cellsOf(assetId)) {
        const metadataEl = cellEl.querySelector(":scope > .metadata")
        if (!metadataEl) {
            continue
        }

        metadataEl.querySelector(`:scope > .${TRIAGE_TODOS_FIELD}`)?.remove()
        if (rowEl) {
            metadataEl.prepend(document.importNode(rowEl, true))
        }
    }
}

/**
 * A failed read is reported as a failed htmx request is, by the same rule (`reportFailure`). A read
 * that got no answer (its time ran out, the connection was lost) is logged alone, as htmx leaves one
 * unreported.
 */
function reportTodoRowsFailure(error) {
    const response = error?.response
    if (!response) {
        console.error("Reading the TODO rows got no answer", error)
        return
    }

    reportFailure({
        status: response.status,
        contentType: response.headers?.["content-type"],
        text: response.data,
        path: error.config?.url,
    })
}
