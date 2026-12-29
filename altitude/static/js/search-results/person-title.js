export function reloadPersonTitle(repoId, personId) {
    if (document.getElementById("person")?.dataset.personId !== personId) {
        return
    }

    htmx.ajax("GET", `/htmx/people/r/${repoId}/p/${personId}/title`, {
        target: "#personTitle",
        swap: "innerHTML",
    })
}
