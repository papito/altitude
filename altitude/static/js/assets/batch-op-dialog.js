import { Const } from "../constants.js"
import { context } from "../context.js"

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
