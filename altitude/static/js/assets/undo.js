import { numberOfAssets } from "../common/asset-count.js"
import {
    showErrorSnackBar,
    showInfoSnackBar,
    showSuccessSnackBar,
    showWarningSnackBar,
} from "../common/snackbar.js"
import { getHttpErrorMessage, http } from "../http/client.js"

const UNDOING_DELAY_MS = 1000

const GONE_STATUS = 410

function reportUndone({ isUndone, back, left }) {
    if (!isUndone) {
        showWarningSnackBar("Nothing undone because of later changes")
        return
    }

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
        dismiss?.()
    }
}

export function createUndoAction({ context, afterChange }) {
    async function undo(undoId, afterUndo, afterRefusal) {
        try {
            const { data } = await sayingUndoing(
                http.post(`/api/undo/r/${context.getRepoId()}`, {
                    undo: undoId,
                }),
            )

            reportUndone(data)
            afterUndo(data)
        } catch (error) {
            const isGone = error.response?.status === GONE_STATUS
            showErrorSnackBar(
                `Error undoing the change: ${getHttpErrorMessage(error)}`,
                isGone ? null : undoAction(undoId, afterUndo, afterRefusal),
            )
            if (error.response) {
                afterRefusal()
            }
        }
    }

    const undoAction = (
        undoId,
        afterUndo = () => afterChange({ came: true }),
        afterRefusal = () => {},
    ) =>
        undoId
            ? {
                  label: "Undo",
                  isUndo: true,
                  run: () => undo(undoId, afterUndo, afterRefusal),
              }
            : null

    return undoAction
}
