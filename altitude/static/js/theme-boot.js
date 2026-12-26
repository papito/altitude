;(() => {
    "use strict"

    let theme = null
    try {
        theme = localStorage.getItem(
            document.currentScript?.dataset.key ?? "theme",
        )
    } catch {
        // Browsers can block storage; the stylesheet's theme applies then
    }

    if (theme === "light" || theme === "dark") {
        document.documentElement.style.colorScheme = theme
        document.documentElement.dataset.theme = theme
    }
})()
