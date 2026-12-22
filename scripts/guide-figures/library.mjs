/**
 * The Library in the figures: the sample photos, and the calls that take a blank Altitude to a Library that holds them. The calls
 * are the Import page's own, in the order scripts/smoke-common.sh makes them.
 */
import { execFile } from "node:child_process"
import { mkdir, readFile, readdir } from "node:fs/promises"
import path from "node:path"
import { setTimeout as sleep } from "node:timers/promises"
import { promisify } from "node:util"

import { ALBUMS, FOLDERS, LOCATIONS, ROAD_TRIP } from "./example-library.mjs"

const run = promisify(execFile)

const PHOTOS_REPOSITORY =
    "https://github.com/renegade-otter/altitude-doc-images.git"
// Git checks what it fetches against the commit's hash, so the photos are these or none
export const PHOTOS_COMMIT = "23fba28dd032262b5cf4432230de9ebc21aa7f6f"
const PHOTOS_FOLDER = "images"
const CARS_FOLDER = "vintage-cars"
// Three people photographed many times, some twice within a moment: left in Triage, they provide Sequences and People to merge
const TRIAGED_FOLDERS = ["people/keanu", "people/sam", "people/sandra"]

const IMPORT_TIMEOUT_MS = 600_000

// Made up, and known to nobody but a server that listens on localhost for as long as a run lasts
export const ADMIN = {
    name: "Sam Rivera",
    username: "sam",
    email: "sam@example.com",
    password: "guide-figures-password",
}
const LIBRARY_NAME = "Personal"

/** Changes whenever the seeded Library would: part of what names a seeded Data directory (build.mjs) */
export const LIBRARY_KEY = JSON.stringify([
    PHOTOS_COMMIT,
    PHOTOS_FOLDER,
    TRIAGED_FOLDERS,
    ADMIN,
    LIBRARY_NAME,
    FOLDERS,
    LOCATIONS,
    ALBUMS,
])

/**
 * The sample photos in the order to import them, each `{ file, relPath }`: those that stay in Triage first, their `relPath` the
 * file's name alone, then the others, which `relPath` puts in one of `FOLDERS`; fetched once into `folder`
 */
export async function fetchPhotos(folder) {
    await mkdir(folder, { recursive: true })
    const git = (...args) => run("git", ["-C", folder, ...args])

    // A repository of its own, or git would answer for Altitude's, which the folder is inside
    await git("init", "--quiet", ".")
    const head = await git("rev-parse", "--verify", "--quiet", "HEAD").catch(
        () => ({ stdout: "" }),
    )
    if (head.stdout.trim() !== PHOTOS_COMMIT) {
        console.log("Fetching the sample photos (about 70 MB)")
        await git(
            "fetch",
            "--quiet",
            "--depth",
            "1",
            PHOTOS_REPOSITORY,
            PHOTOS_COMMIT,
        )
        await git("checkout", "--quiet", "--detach", PHOTOS_COMMIT)
    }

    const photosFolder = path.join(folder, PHOTOS_FOLDER)
    const names = (await readdir(photosFolder, { recursive: true }))
        .filter((name) => name.endsWith(".jpg"))
        .map((name) => name.replaceAll(path.sep, "/"))

    const isTriaged = (name) =>
        TRIAGED_FOLDERS.includes(path.posix.dirname(name))
    const photo = (name, into) => ({
        file: path.join(photosFolder, name),
        relPath: path.posix.join(into, path.posix.basename(name)),
    })
    const inOrder = names.sort(byImportOrder)

    return [
        // Reversed: an unnamed Person is numbered when its first photo arrives, so the first two are the same woman
        ...inOrder
            .filter(isTriaged)
            .reverse()
            .map((name) => photo(name, "")),
        ...inOrder
            .filter((name) => !isTriaged(name))
            .map((name, index) => photo(name, folderOf(name, index))),
    ]
}

/** The cars go on the road trip, and the other sorted photos evenly into the other folders */
function folderOf(name, index) {
    if (path.posix.dirname(name) === CARS_FOLDER) {
        return ROAD_TRIP
    }

    const others = FOLDERS.filter((folder) => folder !== ROAD_TRIP)
    return others[index % others.length]
}

/**
 * The sample photos' own folders in order, the photos of each from the last to the first. The results open with the newest
 * import, so a figure opens with the first photos of the last folder, the vintage cars.
 */
function byImportOrder(a, b) {
    const [folderA, folderB] = [a, b].map((name) => path.posix.dirname(name))

    if (folderA !== folderB) {
        return folderA < folderB ? -1 : 1
    }

    return a < b ? 1 : -1
}

/** Runs Setup on a blank Altitude: the Admin, and an empty Library */
export async function setUp(url) {
    const response = await post(`${url}/htmx/setup`, {
        repositoryName: LIBRARY_NAME,
        adminName: ADMIN.name,
        adminUsername: ADMIN.username,
        adminEmail: ADMIN.email,
        password: ADMIN.password,
        password2: ADMIN.password,
    })
    const libraryId = response.headers
        .get("hx-redirect")
        ?.match(/^\/r\/(.+)$/)?.[1]

    if (!libraryId) {
        throw new Error("Setup led to no Library")
    }

    return { url, libraryId, token: tokenOf(response) }
}

/** Signs the Admin in to an Altitude that has been set up: a start signs everyone out */
export async function signIn(url) {
    const response = await fetch(`${url}/login`, {
        method: "POST",
        redirect: "manual",
        body: new URLSearchParams({
            login: ADMIN.username,
            password: ADMIN.password,
        }),
    })

    return tokenOf(response)
}

/**
 * Imports the photos in their order and waits until the Library holds every one: first those that stay in Triage, then the
 * others into their folders, so that Browse opens with the others
 */
export async function importPhotos(session, photos) {
    const { url, libraryId, token } = session
    const tree = async () =>
        (await get(`${url}/api/folder/r/${libraryId}/tree`, token)).json()
    const isSorted = ({ relPath }) => relPath.includes("/")
    const sorted = photos.filter(isSorted)
    const triaged = photos.filter((photo) => !isSorted(photo))

    await runImport(session, triaged, {})
    await runImport(session, sorted, { destFolderId: (await tree()).id })

    const counts = [
        ["sorted", sorted.length, (await tree()).numOfAssets],
        ["triaged", triaged.length, await triageCount(session)],
    ]
    for (const [kind, expected, imported] of counts) {
        if (imported !== expected) {
            throw new Error(
                `${imported} of ${expected} ${kind} photos were imported: the server's log names the others`,
            )
        }
    }
}

/** Runs one Import, as the Import page does, until its last file is done: into the folder of `destination`, or into Triage */
async function runImport(session, photos, destination) {
    const { url, libraryId, token } = session
    const imports = `${url}/import/r/${libraryId}/imports`
    const { id } = await (
        await post(
            imports,
            { ...destination, expectedFiles: photos.length },
            token,
        )
    ).json()

    // One at a time, so the photos are imported, and then shown, in one order on every run
    for (const { file, relPath } of photos) {
        const query = new URLSearchParams({ relPath })
        await post(
            `${imports}/${id}/files?${query}`,
            await readFile(file),
            token,
        )
    }
    await post(`${imports}/${id}/close`, null, token)

    const deadline = Date.now() + IMPORT_TIMEOUT_MS
    while (await isInProgress(session, id)) {
        if (Date.now() > deadline) {
            throw new Error(
                `The import has not settled within ${IMPORT_TIMEOUT_MS / 1000} s`,
            )
        }

        await sleep(1000)
    }
}

/** How many assets are in Triage, as the nav says: no API counts them */
async function triageCount({ url, libraryId, token }) {
    const page = await (await get(`${url}/r/${libraryId}`, token)).text()
    const count = page.match(
        /class="menu triage"[\s\S]*?class="count">(\d+)</,
    )?.[1]

    if (!count) {
        throw new Error("The nav does not say how many assets are in Triage")
    }

    return Number(count)
}

/** Makes the Locations and the albums, and adds to each the photos of its folder */
export async function organizePhotos({ url, libraryId, token }) {
    const { children: folders } = await (
        await get(`${url}/api/folder/r/${libraryId}/tree`, token)
    ).json()

    for (const [kind, items] of [
        ["location", LOCATIONS],
        ["album", ALBUMS],
    ]) {
        const forms = `${url}/htmx/${kind}/r/${libraryId}`
        const list = async () =>
            (await get(`${url}/api/${kind}/r/${libraryId}/list`, token)).json()

        for (const { folder, ...fields } of items) {
            await post(`${forms}/add`, fields, token)
            await put(
                `${forms}/assets`,
                {
                    view: "repository",
                    folderId: named(folders, folder).id,
                    targetId: named(await list(), fields.name).id,
                },
                token,
            )
        }

        // A form that is refused answers 200 too
        const listed = await list()
        for (const { name, folder } of items) {
            const { numOfAssets } = named(listed, name)
            const expected = named(folders, folder).numOfAssets
            if (numOfAssets !== expected) {
                throw new Error(
                    `The ${kind} ${name} holds ${numOfAssets} of ${expected} photos`,
                )
            }
        }
    }
}

function named(rows, name) {
    const row = rows.find((candidate) => candidate.name === name)

    if (!row) {
        throw new Error(`The Library has no ${name}`)
    }

    return row
}

/** Whether the Import history, as the Import page shows it, has the Import as one that still runs */
async function isInProgress({ url, libraryId, token }, importId) {
    const history = await (
        await get(`${url}/htmx/import/r/${libraryId}/history`, token)
    ).text()

    if (!history.includes(`data-import-id="${importId}"`)) {
        throw new Error(`The Import history does not list Import ${importId}`)
    }

    return history.includes(
        `class="import in-progress" data-import-id="${importId}"`,
    )
}

// The session cookie's value, sent back as a Bearer token: the cookie is Secure, which a plain HTTP client would not send
function tokenOf(response) {
    const token = response.headers
        .getSetCookie()
        .map((cookie) => cookie.match(/^auth_token=([^;]+)/)?.[1])
        .find(Boolean)

    if (!token) {
        throw new Error(`No session from ${response.url}: ${response.status}`)
    }

    return token
}

function get(url, token) {
    return answered(fetch(url, { headers: authorization(token) }))
}

function post(url, body, token) {
    return send("POST", url, body, token)
}

function put(url, body, token) {
    return send("PUT", url, body, token)
}

/** Sends bytes as they are, and anything else as JSON */
function send(method, url, body, token) {
    const isFile = Buffer.isBuffer(body)

    return answered(
        fetch(url, {
            method,
            headers: {
                ...authorization(token),
                "Content-Type": isFile
                    ? "application/octet-stream"
                    : "application/json",
            },
            body: isFile ? body : body && JSON.stringify(body),
        }),
    )
}

function authorization(token) {
    return token ? { Authorization: `Bearer ${token}` } : {}
}

async function answered(request) {
    const response = await request

    if (!response.ok) {
        const text = (await response.text()).slice(0, 300)
        throw new Error(`${response.url} answered ${response.status}: ${text}`)
    }

    return response
}
