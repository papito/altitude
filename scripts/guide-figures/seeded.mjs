import { createHash } from "node:crypto"
import { constants } from "node:fs"
import { cp, mkdir, readFile, rm, writeFile } from "node:fs/promises"
import path from "node:path"
import { fileURLToPath } from "node:url"

import {
    LIBRARY_KEY,
    fetchPhotos,
    importPhotos,
    organizePhotos,
    setUp,
    signIn,
} from "./library.mjs"
import { startServer } from "./server.mjs"

const here = path.dirname(fileURLToPath(import.meta.url))
export const repoRoot = path.resolve(here, "../..")
export const outFolder = path.join(repoRoot, "out/guide-figures")

export async function seededLibrary(jar) {
    const schema = await readFile(
        path.join(repoRoot, "altitude/resources/migrations/sqlite/all.sql"),
    )
    const key = createHash("sha256")
        .update(LIBRARY_KEY)
        .update(schema)
        .digest("hex")
        .slice(0, 12)
    const folder = path.join(outFolder, `library-${key}`)
    const dataDir = path.join(folder, "data")
    const stamp = path.join(folder, "seeded.json")

    if (process.env.FRESH !== "1") {
        const seeded = await readFile(stamp, "utf8").catch(() => null)
        if (seeded) {
            return { dataDir, ...JSON.parse(seeded) }
        }
    }

    const photos = await fetchPhotos(path.join(outFolder, "photos"))
    await rm(folder, { recursive: true, force: true })
    await mkdir(dataDir, { recursive: true })

    console.log(`Importing ${photos.length} photos into a blank Library`)
    const server = await startServer({
        jar,
        dataDir,
        logFile: path.join(folder, "server.log"),
    })
    let session
    try {
        session = await setUp(server.url)
        await importPhotos(session, photos)
        await organizePhotos(session)
    } finally {
        await server.stop()
    }

    const { libraryId } = session
    await writeFile(stamp, JSON.stringify({ libraryId }))
    return { dataDir, libraryId }
}

export async function withLibrary(
    jar,
    { dataDir, libraryId },
    { folder, look },
    work,
) {
    const copy = path.join(folder, "data")
    await rm(folder, { recursive: true, force: true })
    await mkdir(folder, { recursive: true })
    await cp(dataDir, copy, {
        recursive: true,
        mode: constants.COPYFILE_FICLONE,
    })

    const server = await startServer({
        jar,
        dataDir: copy,
        logFile: path.join(folder, "server.log"),
        look,
    })
    try {
        const token = await signIn(server.url)
        await work({ url: server.url, libraryId, token })
    } finally {
        await server.stop()
    }
}
