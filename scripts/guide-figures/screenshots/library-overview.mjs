import { FOLDERS } from "../example-library.mjs"
import { expect, folderRow, previewsOf } from "../helpers.mjs"

export const proseHash = "ee999de9792f"

export const viewport = { width: 1240, height: 960 }

export async function play({ page }) {
    await previewsOf(page)

    for (const folder of FOLDERS) {
        expect(
            await folderRow(page, folder).isVisible(),
            `the explorer does not list ${folder}`,
        )
    }
}
