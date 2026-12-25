import { Const } from "../constants.js"
import { context } from "../context.js"
import { createRowReload } from "./cell-rows.js"
import { LOCATION_FIELD } from "./metadata-fields.js"

/**
 * LOCATION ROWS
 *
 * The Location rows of the cells read again after the account's own changes (`cell-rows.js`).
 */

/** Reads the Location rows of `assetIds` again, as `reloadTriageTodos` takes them */
export const reloadLocationRows = createRowReload({
    // A member's alone: the route refuses a Guest, who changes no Location. The field is remembered for every Library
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
