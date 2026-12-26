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
    // Recompute dropzone rects on every move rather than at drag start: with autoScroll, a zone that
    // scrolls into view mid-drag would otherwise keep its stale rect and never take the drop
    interact.dynamicDrop(true)

    const dispatch = app.dispatch.bind(app)

    // A drag is bound only where the account may do what its drop does: Organize for moves, album and
    // Location adds and People merges; Edit metadata for the Fields tab, which the server renders for it; for
    // the trash, recycling in this view (the server checks each asset)
    const organizes = context.holds(Const.permission.organize)
    const recycles = context.recyclesHere()
    const editsFields = Boolean(document.getElementById("fieldsTab"))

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
