import { Alpine } from "../lib/alpine.esm.min.js"
import { announcePolitely, showErrorSnackBar } from "../common/snackbar.js"
import { Const } from "../constants.js"
import { context } from "../context.js"
import { getHttpErrorMessage, http } from "../http/client.js"
import { isSearchOut } from "./search.js"

const selectedAssets = () => Alpine.store(Const.state.selectedAssets)
const searchParams = () => Alpine.store(Const.state.searchParams)

export async function selectMatches({ strongOnly }) {
    if (selectedAssets().isListing) {
        return
    }

    const results = searchParams().shown
    const picked = pickedNow()
    selectedAssets().listing = { results }
    const { listing } = selectedAssets()
    const isStale = () =>
        selectedAssets().listing !== listing ||
        searchParams().shown !== results ||
        isSearchOut() ||
        pickedNow() !== picked

    try {
        const { data } = await http.get(
            `/api/search/r/${context.getRepoId()}/matches`,
            { params: { ...searchParams().shownParams(), strongOnly } },
        )
        if (!isStale()) {
            selectedAssets().replaceWithMatches(data.matches)
            announcePolitely(selectedAssets().label)
        }
    } catch (error) {
        if (!isStale()) {
            showErrorSnackBar(
                `Could not select the results: ${getHttpErrorMessage(error)}`,
            )
        }
    } finally {
        if (selectedAssets().listing === listing) {
            selectedAssets().listing = null
        }
    }
}

const pickedNow = () => selectedAssets().toArray().join(",")
