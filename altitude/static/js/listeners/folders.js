import { Const } from "../constants.js"
import { Folder } from "../models/folder.js"
import { refreshFieldCountsBy } from "../common/field-list.js"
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

        if (!folder || !newParent || movedFolderId === newParentId) {
            return
        }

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
                refreshFieldCountsBy("folderId")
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

        const parentPath = Folder.find(event.detail.parentId)?.path() ?? []
        parentPath.forEach((id) => Folder.find(id).expand())

        const { adoptedNames } = event.detail
        if (adoptedNames.length > 0) {
            showSuccessSnackBar(adoptionMessage(adoptedNames))
        }
    })

    document.body.addEventListener(
        Const.events.folderDeleted,
        async (event) => {
            const { id, undo } = event.detail
            const name = Folder.find(id)?.name() ?? id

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

function nameInMessage(folder) {
    return folder.isRoot ? "the root folder" : `"${folder.name()}"`
}

// "en" would put a comma before the last "and"
const LIST = new Intl.ListFormat("en-GB")

function adoptionMessage(names) {
    const quoted = LIST.format(names.map((name) => `“${name}”`))

    return names.length === 1
        ? `${quoted} is now available in Browse.`
        : `${quoted} are now available in Browse.`
}
