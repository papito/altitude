import { Const } from "../constants.js"

const WEAKER_MATCHES_CLASS = "weaker-matches"

export function decrementDateGroupOf(cellEl) {
    const headerEl = headerBefore(cellEl, "result-group")
    if (!headerEl) {
        return
    }

    decrement(headerEl)

    if (!headerEl.classList.contains(WEAKER_MATCHES_CLASS)) {
        const weakerEl = headerBefore(headerEl, WEAKER_MATCHES_CLASS)
        if (weakerEl) {
            decrement(weakerEl)
        }
    }
}

function decrement(headerEl) {
    const countEl = headerEl.querySelector(".count")
    const count = Math.max(0, Number(countEl?.dataset.count) - 1)

    if (count === 0) {
        headerEl.remove()
        return
    }

    countEl.dataset.count = String(count)
    countEl.textContent = itemCountText(count)

    const curateEl = headerEl.querySelector(`[${Const.attributes.sequenceId}]`)
    if (curateEl && count < Number(curateEl.dataset.minFrames)) {
        curateEl.remove()
    }
}

export function removeCurateButtons(sequenceIds) {
    sequenceIds.forEach((sequenceId) => {
        document
            .querySelectorAll(
                `[${Const.attributes.sequenceId}="${CSS.escape(sequenceId)}"]`,
            )
            .forEach((buttonEl) => buttonEl.remove())
    })
}

function itemCountText(count) {
    return count === 1 ? "(1 item)" : `(${count} items)`
}

function headerBefore(el, className) {
    let previous = el.previousElementSibling

    while (previous && !previous.classList.contains(className)) {
        previous = previous.previousElementSibling
    }

    return previous
}
