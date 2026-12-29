import { hydrateDialogTarget } from "./dialog-target.js"

export function hydrateSetLocationFragment({ fragmentEl }) {
    hydrateDialogTarget({
        fragmentEl,
        idKey: "locationId",
        newTargetSelector: "#locationFields",
    })
}
