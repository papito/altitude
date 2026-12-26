import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"

const CLASS_PREFIX = "show-"

let currentEffect = null

export function bindMetadataVisibility({ assetsElement }) {
    if (currentEffect) {
        Alpine.release(currentEffect)
    }

    currentEffect = Alpine.effect(() => {
        const fields = Alpine.store(Const.context.gridMetadataFields)
        const shown = new Set([...fields].map((name) => CLASS_PREFIX + name))

        ;[...assetsElement.classList]
            .filter((name) => name.startsWith(CLASS_PREFIX) && !shown.has(name))
            .forEach((name) => assetsElement.classList.remove(name))

        shown.forEach((name) => assetsElement.classList.add(name))
    })
}
