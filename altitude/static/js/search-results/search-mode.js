import { Const } from "../constants.js"
import { combinesFilters, countSearchFilters } from "../stores/search-params.js"

export const SearchMode = {
    keyword: "q",
    describe: "describe",
    all: "all",
}

export function modeOf(params, picked) {
    if (countSearchFilters(params) === 1) {
        if (params.q !== null) {
            return SearchMode.keyword
        }
        if (params.describe !== null) {
            return SearchMode.describe
        }
    }

    return combinesFilters(params) || params.fieldValues !== null
        ? SearchMode.all
        : picked
}

export function wordsOf(params, mode) {
    const words =
        mode === SearchMode.all ? [params.describe, params.q] : [params[mode]]

    return words
        .filter((text) => text !== null)
        .map((text) => text.replace(/\s*\n\s*/g, " "))
        .join(", ")
}

export function searchFor(mode, words) {
    const text = words.trim()

    return {
        [mode]:
            mode === SearchMode.describe
                ? text.slice(0, Const.search.maxDescriptionLength)
                : text,
    }
}
