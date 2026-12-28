import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { leaveSelection } from "./leave-selection.js"
import { runSearch } from "./search.js"

export function bindSearchInput() {
    const formEl = document.getElementById("searchForm")

    if (!formEl) {
        return
    }

    const inputEl = formEl.elements.q
    const searchParams = Alpine.store(Const.state.searchParams)

    const submit = () => {
        const q = inputEl.value.trim()

        if (q === "" && searchParams.q === null) {
            return
        }

        leaveSelection(
            () => searchText(q),
            () => {
                if (q === "") {
                    inputEl.value = searchParams.q ?? ""
                }
            },
        )
    }

    formEl.addEventListener("submit", (event) => {
        event.preventDefault()
        submit()
    })

    formEl.querySelector(".clear").addEventListener("click", () => {
        inputEl.value = ""
        submit()
    })

    // Clearing the field with Escape fires this non-standard event and no
    // `submit`; Enter fires both, so text is left to `submit`
    inputEl.addEventListener("search", () => {
        if (inputEl.value === "") {
            submit()
        }
    })

    Alpine.effect(() => {
        inputEl.value = searchParams.q ?? ""
    })
}

function searchText(q) {
    if (!Alpine.store(Const.state.currentView).isTrashBinView()) {
        runSearch({ params: { q } })
        return
    }

    const searchParams = Alpine.store(Const.state.searchParams)
    searchParams.merge({ q })

    window.location.assign(
        `/r/${window.ctx.getRepoId()}?${searchParams.toQueryString()}`,
    )
}
