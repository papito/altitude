import { context } from "../context.js"
import { createCellRows } from "./cell-rows.js"

/**
 * LOCATION ROWS
 *
 * The Location rows of the cells read again after the account's own changes (`cell-rows.js`).
 */
export const LOCATIONS_FIELD = "locations"

/** Reads the Location rows of `assetIds` again, as `reloadTriageTodos` takes them */
export const reloadLocationRows = createCellRows({
    // A member's alone: the route refuses a Guest, who changes no Location
    isOn: () =>
        context.getGridMetadataFields().has(LOCATIONS_FIELD) &&
        context.seesTriaged(),
    path: () => `/htmx/location/r/${context.getRepoId()}/rows`,
    rowClass: LOCATIONS_FIELD,
    // Every asset is answered a row, hidden and empty for one in no Location
    swap: (metadataEl, rowEl) =>
        metadataEl
            .querySelector(`:scope > .${LOCATIONS_FIELD}`)
            ?.replaceWith(rowEl),
})
