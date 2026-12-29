import { hydrateDialogTarget } from "./dialog-target.js"

export function hydrateAddToAlbumFragment({ fragmentEl }) {
    hydrateDialogTarget({
        fragmentEl,
        idKey: "albumId",
        newTargetSelector: "#newAlbum",
    })
}
