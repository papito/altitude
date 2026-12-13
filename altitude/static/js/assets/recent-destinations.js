import { Const } from "../constants.js"
import { readStoredObject, writeStoredFields } from "../common/stored-state.js"

/**
 * RECENT DESTINATIONS
 *
 * The folders assets were last moved into from this browser, for the Move to folder dialog to list. They are kept under
 * `Const.localStore.recentDestinations`, a list per Library, by the folders' IDs alone, since a folder can be renamed.
 * Each call reads what is kept, so a folder another tab recorded is not lost. DOM-free, so `scripts/test-js/` runs it
 * under Node against a stand-in for `localStorage`.
 */

const MAX_RECENT_DESTINATIONS = 5

/**
 * The IDs of a Library's Recent destinations, most recent first: none where storage holds none, or is refused. One can
 * be a folder the dialog's tree does not list (deleted, recycled, or a Triaged folder where those are not listed).
 * The dialog leaves it out, and can then show fewer than are kept. It keeps its place here until later moves push it
 * out, since another opening's tree can list it
 */
export function readRecentDestinations(repoId) {
    const folderIds = readStoredObject(Const.localStore.recentDestinations)[
        repoId
    ]

    return Array.isArray(folderIds) ? folderIds : []
}

/** Puts a folder assets have been moved into at the head of its Library's list, which drops its oldest once full */
export function recordRecentDestination(repoId, folderId) {
    const others = readRecentDestinations(repoId).filter(
        (id) => id !== folderId,
    )

    writeStoredFields(Const.localStore.recentDestinations, {
        [repoId]: [folderId, ...others].slice(0, MAX_RECENT_DESTINATIONS),
    })
}
