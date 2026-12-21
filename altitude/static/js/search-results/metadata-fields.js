import { Const } from "../constants.js"

/**
 * METADATA FIELDS REMEMBERED
 *
 * Which metadata fields the grid shows, as this browser remembers them. Every field starts off and
 * is kept, once shown, in a list of the shown fields' names (`Const.localStore.gridMetadataFields`),
 * but for the TODO row's (`triageTodos`), which starts on: it is remembered by its own key,
 * `Const.localStore.hideTriageTodos`, set when it is turned off and removed when it is turned on.
 * So a list saved before the row existed leaves it on. DOM-free, so `scripts/test-js/` runs it
 * under Node against a stand-in for `localStorage`.
 */

// The TODO row's field: its row's class, its `show-` class on #assets and its View settings switch
export const TRIAGE_TODOS_FIELD = "triageTodos"

// The Location row's field: its row's class, its `show-` class on #assets and its View settings switch
export const LOCATIONS_FIELD = "locations"

/**
 * The names of the fields shown, from `storage`: the saved list, a JSON array of names (an older
 * comma-separated value still loads), then the TODO row's unless it was turned off. A list that
 * names the TODO row's field is not its source, so the name is dropped from it.
 */
export function readShownFields(storage) {
    const names = savedNames(
        storage.getItem(Const.localStore.gridMetadataFields),
    ).filter((name) => name && name !== TRIAGE_TODOS_FIELD)

    if (storage.getItem(Const.localStore.hideTriageTodos) !== "true") {
        names.push(TRIAGE_TODOS_FIELD)
    }

    return names
}

/** Remembers `fields` (any iterable of names) in `storage`: the TODO row's by its key, the rest as the list */
export function writeShownFields(storage, fields) {
    const names = Array.from(fields)

    storage.setItem(
        Const.localStore.gridMetadataFields,
        JSON.stringify(names.filter((name) => name !== TRIAGE_TODOS_FIELD)),
    )

    if (names.includes(TRIAGE_TODOS_FIELD)) {
        storage.removeItem(Const.localStore.hideTriageTodos)
    } else {
        storage.setItem(Const.localStore.hideTriageTodos, "true")
    }
}

/** The names a saved list holds: none for nothing saved, or for a value that is no list */
function savedNames(saved) {
    if (!saved) {
        return []
    }

    let names
    try {
        names = JSON.parse(saved)
    } catch {
        names = saved.split(",")
    }

    return Array.isArray(names) ? names : []
}
