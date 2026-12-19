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
        const movedFolderId = event.detail.movedFolderId
        const newParentId = event.detail.newParentId

        if (newParentId === movedFolderId) {
            return
        }

        // Capture the names before the tree is rebuilt
        const movedFolderNameEl = document.getElementById(
            `folderName-${movedFolderId}`,
        )
        const movedFolderName = movedFolderNameEl?.innerText ?? movedFolderId

        const newParentNameEl = document.getElementById(
            `folderName-${newParentId}`,
        )
        const newParentName = newParentNameEl?.innerText ?? newParentId

        try {
            const response = await http.put(
                `/htmx/folder/r/${app.context.getRepoId()}/move`,
                null,
                {
                    params: { movedFolderId, newParentId },
                    validateStatus: allowHttpStatuses(409),
                },
            )

            if (response.status === 200) {
                await reloadFolderTree(app.context.getRepoId())
                showSuccessSnackBar(
                    `Folder "${movedFolderName}" moved into "${newParentName}"`,
                )
            } else if (response.status === 409) {
                showWarningSnackBar(response.data)
            } else {
                showErrorSnackBar(
                    `Error moving folder "${movedFolderName}". Status: ${response.status}`,
                )
            }
        } catch (error) {
            showErrorSnackBar(
                `Error moving folder "${movedFolderName}": ${getHttpErrorMessage(error)}`,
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
            // Capture name before the tree is rebuilt
            const id = event.detail.id
            const nameEl = document.getElementById(`folderName-${id}`)
            const name = nameEl?.innerText ?? id

            // The subtree's assets were recycled, so the nav's counts change; which they were is not
            // known here, so every loaded cell's TODO row is read again
            app.reloadNav()
            await reloadFolderTree(app.context.getRepoId())
            showSuccessSnackBar(`Folder "${name}" deleted`)
        },
    )

    document.body.addEventListener(Const.events.folderRenamed, async () => {
        await reloadFolderTree(app.context.getRepoId())
    })
}

// British English has no comma before the last "and": “Trips”, “Work” and “Inbox”
const LIST = new Intl.ListFormat("en-GB")

/** What is said of the Triaged folders an add adopted, one or several, by their names */
function adoptionMessage(names) {
    const quoted = LIST.format(names.map((name) => `“${name}”`))

    return names.length === 1
        ? `${quoted} already existed in Triage and is now available in Browse.`
        : `${quoted} already existed in Triage and are now available in Browse.`
}
