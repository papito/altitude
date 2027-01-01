import { pressedShortcut, Shortcut } from "../../common/shortcuts.js"

export function createCopyViewer(dialogEl, { onClosed }) {
    const stageEl = dialogEl.querySelector("[data-app-stage]")
    const factsEl = dialogEl.querySelector("[data-app-facts]")
    const previousEl = dialogEl.querySelector("[data-app-previous]")
    const nextEl = dialogEl.querySelector("[data-app-next]")
    const detailEl = dialogEl.querySelector("a")
    let copyEls = []
    let index = 0

    dialogEl.addEventListener("keydown", (event) => {
        // The page behind has Undo and Escape keys of its own
        event.stopPropagation()
        const id = pressedShortcut(event, [
            Shortcut.previousAsset,
            Shortcut.nextAsset,
        ])
        if (id) {
            event.preventDefault()
            show(index + (id === Shortcut.nextAsset ? 1 : -1))
        }
    })

    dialogEl.addEventListener("close", () => {
        stageEl.replaceChildren()
        onClosed(copyEls[index])
    })

    function show(shownIndex) {
        const copyEl = copyEls[shownIndex]
        if (!copyEl) {
            return
        }
        index = shownIndex

        const { appPicture, appDetailUrl } =
            copyEl.querySelector("button").dataset
        // A reused image shows the former picture until the next one has loaded
        const imageEl = new Image()
        imageEl.alt = copyEl.querySelector("img").alt
        imageEl.src = appPicture
        stageEl.replaceChildren(imageEl)

        factsEl.textContent = ["[data-app-size]", "[data-app-dimensions]"]
            .map((selector) => copyEl.querySelector(selector).textContent)
            .join(" · ")
        detailEl.href = appDetailUrl
        previousEl.classList.toggle("unavailable", index === 0)
        nextEl.classList.toggle("unavailable", index === copyEls.length - 1)
    }

    return {
        open(setCopyEls, copyEl) {
            copyEls = setCopyEls
            show(copyEls.indexOf(copyEl))
            dialogEl.showModal()
        },
    }
}
