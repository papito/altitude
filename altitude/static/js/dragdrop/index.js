import { bindAssetDragDrop } from "./assets.js"
import { bindPeopleDragDrop } from "./people.js"
import { bindFolderDragDrop } from "./folders.js"
import { bindAlbumDragDrop } from "./albums.js"
import { bindFieldDragDrop } from "./fields.js"
import { bindHoldOver } from "./hold-over.js"
import { bindLocationDragDrop } from "./locations.js"
import { Const } from "../constants.js"
import { context } from "../context.js"

export function bindAppDragDrop(app) {
    // By default interact.js measures dropzones only as a drag starts, so one
    // that autoscroll brings into view would never take the drop.
    interact.dynamicDrop(true)

    const dispatch = app.dispatch.bind(app)

    const organizes = context.holds(Const.permission.organize)
    const recycles = context.recyclesHere()
    const editsFields =
        context.holds(Const.permission.editMetadata) &&
        Boolean(document.getElementById("fieldsTab"))

    if (organizes || recycles || editsFields) {
        bindAssetDragDrop({ dispatch, toTrash: recycles })
    }
    if (organizes || editsFields) {
        bindHoldOver({
            tabIds: [
                ...(organizes
                    ? ["foldersTab", "albumsTab", "locationsTab"]
                    : []),
                ...(editsFields ? ["fieldsTab"] : []),
            ],
            opensFields: editsFields,
        })
    }
    if (editsFields) {
        bindFieldDragDrop({ dispatch })
    }
    if (organizes) {
        bindPeopleDragDrop({ dispatch })
        bindFolderDragDrop({ dispatch })
        bindAlbumDragDrop({ dispatch })
        bindLocationDragDrop({ dispatch })
    }
}
