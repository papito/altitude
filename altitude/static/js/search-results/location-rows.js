import { Const } from "../constants.js"
import { context } from "../context.js"
import { createRowReload } from "./cell-rows.js"
import { LOCATION_FIELD } from "./metadata-fields.js"

export const reloadLocationRows = createRowReload({
    isOn: () =>
        context.hasFeature(Const.features.locations) &&
        context.getGridMetadataFields().has(LOCATION_FIELD) &&
        context.seesTriaged(),
    path: () => `/htmx/location/r/${context.getRepoId()}/rows`,
    rowClass: LOCATION_FIELD,
    swap: (metadataEl, rowEl) => {
        if (rowEl) {
            metadataEl
                .querySelector(`:scope > .${LOCATION_FIELD}`)
                ?.replaceWith(rowEl)
        }
    },
})
