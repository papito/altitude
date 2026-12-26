import { Const } from "../constants.js"
import { readStoredObject, writeStoredFields } from "../common/stored-state.js"

const MAX_RECENT_DESTINATIONS = 5

export function readRecentDestinations(repoId) {
    const folderIds = readStoredObject(Const.localStore.recentDestinations)[
        repoId
    ]

    return Array.isArray(folderIds) ? folderIds : []
}

export function recordRecentDestination(repoId, folderId) {
    const others = readRecentDestinations(repoId).filter(
        (id) => id !== folderId,
    )

    writeStoredFields(Const.localStore.recentDestinations, {
        [repoId]: [folderId, ...others].slice(0, MAX_RECENT_DESTINATIONS),
    })
}
