import { Const } from "../constants.js"
import { refreshFieldCountsBy } from "../common/field-list.js"

const {
    peopleChanged,
    folderRenamed,
    albumRenamed,
    albumDeleted,
    locationRenamed,
    locationMoved,
} = Const.events

const CAN_CHANGE_RESULTS_BY = {
    [peopleChanged]: "personId",
    [folderRenamed]: "q",
    [albumRenamed]: "q",
    [albumDeleted]: "q",
    [locationRenamed]: "q",
    [locationMoved]: "q",
}

export function registerFieldListeners() {
    for (const [event, param] of Object.entries(CAN_CHANGE_RESULTS_BY)) {
        document.body.addEventListener(event, ({ detail }) => {
            if (!detail?.countsOnly) {
                refreshFieldCountsBy(param)
            }
        })
    }
}
