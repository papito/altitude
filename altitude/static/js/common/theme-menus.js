import { DEFAULT_THEME, shownTheme } from "./theme.js"

export function markShownTheme() {
    document
        .querySelectorAll("[data-choice-menu]:has([data-app-theme])")
        .forEach((hostEl) => {
            const optionEls = [...hostEl.querySelectorAll("[data-app-theme]")]
            const optionOf = (theme) =>
                optionEls.find(
                    (optionEl) => optionEl.dataset.appTheme === theme,
                )
            const checkedEl = optionOf(shownTheme()) ?? optionOf(DEFAULT_THEME)

            optionEls.forEach((optionEl) =>
                optionEl.setAttribute(
                    "aria-checked",
                    String(optionEl === checkedEl),
                ),
            )

            const triggerEl = hostEl.querySelector('[aria-haspopup="menu"]')
            if (triggerEl) {
                const label = `${hostEl.dataset.choiceMenu}: ${checkedEl.textContent.trim()}`
                triggerEl.setAttribute("aria-label", label)
                triggerEl.title = label
            }
        })
}
