import { Const } from "../constants.js"
import { context } from "../context.js"

/**
 * Asks the server for the dialog of a Batch op (`Const.batchOps`) on what `values` name. One that is not set is left out, since
 * the server refuses an empty target. An Export's dialog has a route of its own, as the other one refuses a Guest.
 *
 * The request's source is the page's footer, which holds the Batch ops and is there whatever started the op: a button can leave
 * with its results, and a drop has none. A refusal opens nothing and is reported as any failed open is.
 */
export function postForBatchOpDialog(op, values, options = {}) {
    const repoId = context.getRepoId()
    const url =
        op === Const.batchOps.export
            ? `/htmx/export/r/${repoId}/dialog`
            : `/htmx/batch/r/${repoId}/dialogs/confirm`

    return htmx.ajax("POST", url, {
        target: "#modalContent",
        swap: "innerHTML",
        ...options,
        source: "#batchOpRequests",
        values: Object.fromEntries(
            Object.entries({ ...values, op }).filter(([, value]) => value),
        ),
    })
}
