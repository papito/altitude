;(() => {
    "use strict"

    let theme = null
    try {
        theme = localStorage.getItem(
            document.currentScript?.dataset.key ?? "theme",
        )
    } catch {
        // Browsers can block storage; the page then keeps its default theme
    }

    if (theme) {
        document.documentElement.style.colorScheme =
            theme === "light" ? "light" : "dark"
        document.documentElement.dataset.theme = theme
    }
})()
