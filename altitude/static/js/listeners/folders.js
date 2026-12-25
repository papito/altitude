import { Const } from "../constants.js"
import { Folder } from "../models/folder.js"
import { reloadFolderTree } from "../common/folder-tree.js"
import {
    showErrorSnackBar,
    showSuccessSnackBar,
    showWarningSnackBar,
} from "../common/snackbar.js"
import { allowHttpStatuses, getHttpErrorMessage, http } from "../http/client.js"

export function registerFolderListeners(app) {
    document.body.addEventListener(Const.events.folderMoved, async (event) => {
        const { movedFolderId, newParentId } = event.detail
        const folder = Folder.find(movedFolderId)
        const newParent = Folder.find(newParentId)

        // A rebuild of the tree during the drag can have taken a row away
        if (!folder || !newParent || movedFolderId === newParentId) {
            return
        }

        // Capture the names before the tree is rebuilt
        const name = folder.name()
        const from = nameInMessage(folder.parent())
        const into = nameInMessage(newParent)

        try {
            const response = await http.put(
                `/htmx/folder/r/${app.context.getRepoId()}/move`,
                null,
                {
                    params: { movedFolderId, newParentId },
                    validateStatus: allowHttpStatuses(409),
                },
            )

            if (response.status === 409) {
                showWarningSnackBar(response.data)
                return
            }
            await reloadFolderTree(app.context.getRepoId())

            const { undo } = response.data
            if (undo) {
                showSuccessSnackBar(
                    `Folder "${name}" moved from ${from} into ${into}`,
                    app.undoAction(undo),
                )
            } else {
                showWarningSnackBar(`Folder "${name}" is already in ${into}`)
            }
        } catch (error) {
            showErrorSnackBar(
                `Error moving folder "${name}": ${getHttpErrorMessage(error)}`,
            )
        }
    })

    document.body.addEventListener(Const.events.folderAdded, async (event) => {
        await reloadFolderTree(app.context.getRepoId())

        // Expand the parent and every branch above it so the newly added folder is visible; `expand()` ignores root. A move
        // can add one under collapsed branches, since its dialog has a tree of its own
        const parentPath = Folder.find(event.detail.parentId)?.path() ?? []
        parentPath.forEach((id) => Folder.find(id).expand())

        // In Browse, a name a Triaged folder holds adds nothing: that folder enters Browse instead
        const { adoptedNames } = event.detail
        if (adoptedNames.length > 0) {
            showSuccessSnackBar(adoptionMessage(adoptedNames))
        }
    })

    document.body.addEventListener(
        Const.events.folderDeleted,
        async (event) => {
            const { id, undo } = event.detail
            // Capture the name before the tree is rebuilt
            const name = Folder.find(id)?.name() ?? id

            // Which assets the delete recycled is not known here. Called before the tree's reload, for which
            // the folder counts' read stands down
            app.afterChange()
            await reloadFolderTree(app.context.getRepoId())
            showSuccessSnackBar(
                `Folder "${name}" deleted`,
                app.undoAction(undo),
            )
        },
    )

    document.body.addEventListener(Const.events.folderRenamed, async () => {
        await reloadFolderTree(app.context.getRepoId())
    })
}

/** The root folder's row says "/", and the name it is stored under is shown nowhere */
function nameInMessage(folder) {
    return folder.isRoot ? "the root folder" : `"${folder.name()}"`
}

// British English has no comma before the last "and": “Trips”, “Work” and “Inbox”
const LIST = new Intl.ListFormat("en-GB")

/** What is said of the Triaged folders an add adopted, one or several, by their names */
function adoptionMessage(names) {
    const quoted = LIST.format(names.map((name) => `“${name}”`))

    return names.length === 1
        ? `${quoted} is now available in Browse.`
        : `${quoted} are now available in Browse.`
}
