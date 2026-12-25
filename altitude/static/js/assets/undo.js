import { numberOfAssets } from "../common/asset-count.js"
import {
    showErrorSnackBar,
    showInfoSnackBar,
    showSuccessSnackBar,
    showWarningSnackBar,
} from "../common/snackbar.js"
import { getHttpErrorMessage, http } from "../http/client.js"

const UNDOING_DELAY_MS = 1000

/** The answer to an Undo that the server no longer has. It keeps one that fails for any other reason. */
const GONE_STATUS = 410

/**
 * The words have to be true of every kind of change. An asset is `left` only because of something later: another change, a purge,
 * an import of the same content, or its folder's delete.
 */
function reportUndone({ isUndone, back, left }) {
    if (!isUndone) {
        showWarningSnackBar("Nothing undone because of later changes")
        return
    }

    // The change can be of a folder, an album or a Location alone, with no asset to count
    const undone =
        back > 0 ? `Change undone for ${numberOfAssets(back)}` : "Change undone"

    if (left > 0) {
        showWarningSnackBar(
            `${undone}; ${left} skipped because of later changes`,
        )
    } else {
        showSuccessSnackBar(undone)
    }
}

async function sayingUndoing(request) {
    let dismiss
    const timer = setTimeout(() => {
        dismiss = showInfoSnackBar("Undoing…")
    }, UNDOING_DELAY_MS)

    try {
        return await request
    } finally {
        clearTimeout(timer)
        // Before the outcome shows: otherwise this message would return after it, and could push out the oldest message with
        // its Undo
        dismiss?.()
    }
}

/**
 * Answers a function that turns the `undo` ID in the server's answer into the action of the change's message. A change of nothing
 * has no ID, so its message has no action. The message of an Undo that failed offers it again, also where the connection was lost,
 * as the server may still have it.
 */
export function createUndoAction({ context, afterChange }) {
    async function undo(undoId) {
        try {
            const { data } = await sayingUndoing(
                http.post(`/api/undo/r/${context.getRepoId()}`, {
                    undo: undoId,
                }),
            )

            reportUndone(data)
            afterChange({ came: true })
        } catch (error) {
            const isGone = error.response?.status === GONE_STATUS
            showErrorSnackBar(
                `Error undoing the change: ${getHttpErrorMessage(error)}`,
                isGone ? null : undoAction(undoId),
            )
        }
    }

    const undoAction = (undoId) =>
        undoId ? { label: "Undo", isUndo: true, run: () => undo(undoId) } : null

    return undoAction
}
