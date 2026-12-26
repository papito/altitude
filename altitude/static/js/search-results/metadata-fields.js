import { Const } from "../constants.js"

export const TRIAGE_TODOS_FIELD = "triageTodos"

export const LOCATION_FIELD = "location"

export function readShownFields(storage) {
    const names = savedNames(
        storage.getItem(Const.localStore.gridMetadataFields),
    ).filter((name) => name && name !== TRIAGE_TODOS_FIELD)

    if (storage.getItem(Const.localStore.hideTriageTodos) !== "true") {
        names.push(TRIAGE_TODOS_FIELD)
    }

    return names
}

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
