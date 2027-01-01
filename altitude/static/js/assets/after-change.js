import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { ALL } from "../search-results/row-refresh.js"
import { isSearchOut, searchAgain } from "../search-results/search.js"

export const ALBUMS = "albums"
export const LOCATIONS = "locations"
export const FIELDS = "fields"

const EVERY_COUNT = [
    "nav",
    "folders",
    "albums",
    "locations",
    "fields",
    "triage",
    "duplicates",
    "sequences",
    "people",
]
const COUNTS_OF = {
    [ALBUMS]: ["albums"],
    [LOCATIONS]: ["locations", "triage"],
    [FIELDS]: ["fields"],
}
const PARAM_OF = { [ALBUMS]: "albumId", [LOCATIONS]: "locationId" }

const selectedAssets = () => Alpine.store(Const.state.selectedAssets)

const searchParams = () => Alpine.store(Const.state.searchParams)

function unpickTaken(assetIds) {
    if (!selectedAssets().isAll) {
        selectedAssets().deselect(assetIds)
    }
}

const isSelectedSince = () => !selectedAssets().isEmpty && !isSearchOut()

export function createAfterChange({ removeFromGrid, reloads }) {
    function reload(only, rows) {
        for (const count of COUNTS_OF[only] ?? EVERY_COUNT) {
            reloads[count]()
        }
        if (only in PARAM_OF && searchParams().showsBy(PARAM_OF[only])) {
            reloads.fields()
        }

        if (rows && only !== ALBUMS && only !== FIELDS) {
            reloads.todoRows(rows)
            if (only === LOCATIONS || rows === ALL) {
                reloads.locationRows(rows)
            }
            if (only !== LOCATIONS && rows === ALL) {
                reloads.dateRows(rows)
            }
        }
    }

    function afterChange({
        assetIds,
        search,
        left = false,
        keptIds = [],
        stayed = 0,
        came = false,
        regrouped = false,
        only,
    } = {}) {
        let searches
        let rows = ALL

        if (search) {
            const isOnShow = searchParams().shows(search)
            if (assetIds) {
                unpickTaken(assetIds)
            } else if (isOnShow && selectedAssets().isAll) {
                selectedAssets().reset()
            }
            searches = (left || regrouped) && (isOnShow || !isSelectedSince())
        } else if (assetIds) {
            const isEachNamed = !regrouped && !(left && stayed > 0)
            if (left && isEachNamed) {
                removeFromGrid(assetIds.filter((id) => !keptIds.includes(id)))
            }
            unpickTaken(assetIds)
            searches = !isEachNamed && !isSelectedSince()
            if (isEachNamed) {
                rows = assetIds
            }
        } else {
            searches = left || (came && !isSelectedSince())
        }

        if (!searches) {
            reload(only, rows)
            return null
        }

        selectedAssets().reset()
        const searching = searchAgain()
        reload(only, null)
        return searching
    }

    function afterResultsReplaced() {
        selectedAssets().reset()
        reload(undefined, null)
    }

    return { afterChange, afterResultsReplaced }
}
