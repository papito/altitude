import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { ALL } from "../search-results/row-refresh.js"
import { isSearchOut, searchAgain } from "../search-results/search.js"

/**
 * AFTER A CHANGE TO ASSETS
 *
 * What the page updates once a write to assets has succeeded: the grid's cells, the Selection, the search on
 * show, the TODO and Location rows of the cells, and the counts. A caller says what it knows of the change and
 * nothing of the updates:
 *
 * - `assetIds`: the assets the change names, minus those its answer says were left where they were
 * - `search`: the search whose every match the change took (`dialogSubject`)
 * - neither: the change does not say which assets it touched
 * - `left`: the assets left the displayed results, or may have
 * - `keptIds`: those of `assetIds` whose cells stay, though the others `left`
 * - `stayed`: how many of `assetIds` stayed where they were, where the answer does not say which
 * - `came`: assets came back to the Library, or an Undo put them back as they were, and the change does not say which
 * - `only`: `ALBUMS` or `LOCATIONS`, where memberships alone changed, or `FIELDS`, where values in Custom fields alone did
 *
 * | The change says                           | The Selection                      | The grid              | Rows read again              |
 * |-------------------------------------------|------------------------------------|-----------------------|------------------------------|
 * | `assetIds`                                | Those are unpicked (`unpickTaken`) | Stays                 | Theirs                       |
 * | `assetIds`, `left`                        | The same                           | Their cells leave     | None: no cell is left        |
 * | `assetIds`, `left`, `keptIds`             | Those are unpicked                 | All but these leave   | Theirs                       |
 * | `assetIds`, `left`, `stayed`              | Those are unpicked                 | Kept where possible   | Every loaded cell's, or none |
 * | `search`                                  | The all state made over it ends    | Stays                 | Every loaded cell's          |
 * | `search`, `left`, the same search on show | Goes at once                       | The search runs again | None                         |
 * | `search`, `left`, another search on show  | Kept where possible                | Kept where possible   | Every loaded cell's, or none |
 * | Nothing                                   | Stays                              | Stays                 | Every loaded cell's          |
 * | `left`                                    | Goes at once                       | The search runs again | None                         |
 * | `came`, without `left`                    | Kept where possible                | Kept where possible   | Every loaded cell's, or none |
 *
 * - **Kept where possible.** The grid holds cells of assets that are gone, or lacks some that came, and nothing says
 *   which. With something selected and no search out, the Selection and the grid stay and every loaded cell's rows are
 *   read again: a change has no time limit, so what is selected may have been picked since, and a search would clear
 *   it. Otherwise the search runs again, as for `left` alone: a search that is already out clears the Selection as it
 *   lands anyway.
 * - **The search runs again** as `searchAgain` has it, and the Selection goes first: until the new results land it
 *   would stand over the old cells, and a second Batch op could be started from it. No row is read, as the search
 *   renders every cell anew.
 * - **The counts** are each asked for once. After `ALBUMS` or `FIELDS` only those counts are asked for, and no row is
 *   read, since no row says either. After `LOCATIONS` the Location counts and the Triage summary are asked for,
 *   with the TODO rows and the Location rows: an asset can have joined its first Location or left its last, which the
 *   summary counts and a TODO row says.
 * - **Location rows** are otherwise read only where every loaded cell's rows are: a change that names its assets and
 *   is no change of Locations leaves their Locations as they were.
 *
 * It touches no DOM of its own, so `scripts/test-js/` runs it under Node.
 */

export const ALBUMS = "albums"
export const LOCATIONS = "locations"
export const FIELDS = "fields"

// Album and Location counts too: recycling drops an asset from its albums and Locations, and a restore puts it back.
// A sort out of Triage moves an asset from Triage's counts to the sorted Library's, its Sequence cleared. A sort, a
// move or an add to a Location can also take a Triaged folder or Location into Browse, and an Undo can bring a row of
// the explorer back or take one away: the explorer's lists then render in full from the answer their count refresh
// fetched
const EVERY_COUNT = [
    "nav",
    "folders",
    "albums",
    "locations",
    "fields",
    "triage",
    "sequences",
    "people",
]
const COUNTS_OF = {
    [ALBUMS]: ["albums"],
    [LOCATIONS]: ["locations", "triage"],
    [FIELDS]: ["fields"],
}

const selectedAssets = () => Alpine.store(Const.state.selectedAssets)

/**
 * What every action leaves of the Selection: the assets it took are no longer picked, with a cell
 * in the grid or not, and what was picked while it ran stays. After Select all it changes nothing:
 * the action took an excluded asset alone, or started on picked assets before Select all, and
 * unpicking those would end it, leaving every loaded cell picked
 */
function unpickTaken(assetIds) {
    if (!selectedAssets().isAll) {
        selectedAssets().deselect(assetIds)
    }
}

const isSelectedSince = () => !selectedAssets().isEmpty && !isSearchOut()

/**
 * - `removeFromGrid(assetIds)`: takes the assets' cells off the grid
 * - `reloads`: the request of each count (`nav`, `folders`, `albums`, `locations`, `fields`, `triage`, `sequences`,
 *   `people`), and of each kind of row (`todoRows`, `locationRows`), which takes the assets as `ask` of `row-refresh.js` does
 */
export function createAfterChange({ removeFromGrid, reloads }) {
    /** Asks for the counts of `only`, or for every count, then for the `rows`: asset IDs, `ALL`, or null for none */
    function reload(only, rows) {
        for (const count of COUNTS_OF[only] ?? EVERY_COUNT) {
            reloads[count]()
        }

        if (rows && only !== ALBUMS && only !== FIELDS) {
            reloads.todoRows(rows)
            if (only === LOCATIONS || rows === ALL) {
                reloads.locationRows(rows)
            }
        }
    }

    /** Updates the page after a successful asset write. Returns the search it ran, or null. */
    function afterChange({
        assetIds,
        search,
        left = false,
        keptIds = [],
        stayed = 0,
        came = false,
        only,
    } = {}) {
        let searches
        let rows = ALL

        if (assetIds) {
            const isEachNamed = !(left && stayed > 0)
            if (left && isEachNamed) {
                removeFromGrid(assetIds.filter((id) => !keptIds.includes(id)))
            }
            unpickTaken(assetIds)
            searches = !isEachNamed && !isSelectedSince()
            if (isEachNamed) {
                rows = assetIds
            }
        } else if (search) {
            const isOnShow = Alpine.store(Const.state.searchParams).shows(
                search,
            )
            // The all state made over the search, and no other: the answer can come once its dialog is closed,
            // and what was selected since, on other results or by hand, stays
            if (isOnShow && selectedAssets().isAll) {
                selectedAssets().reset()
            }
            searches = left && (isOnShow || !isSelectedSince())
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

    /** Clears the Selection and reloads all counts, for a caller whose own answer or search replaces the results. */
    function afterResultsReplaced() {
        selectedAssets().reset()
        reload(undefined, null)
    }

    return { afterChange, afterResultsReplaced }
}
