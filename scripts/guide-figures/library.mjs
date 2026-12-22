/**
 * The Library in the figures: the sample photos, and the calls that take a blank Altitude to a Library that holds them. The calls
 * are the Import page's own, in the order scripts/smoke-common.sh makes them.
 */
import { execFile } from "node:child_process"
import { mkdir, readFile, readdir } from "node:fs/promises"
import path from "node:path"
import { setTimeout as sleep } from "node:timers/promises"
import { promisify } from "node:util"

const run = promisify(execFile)

const PHOTOS_REPOSITORY =
    "https://github.com/renegade-otter/altitude-doc-images.git"
// Git checks what it fetches against the commit's hash, so the photos are these or none
export const PHOTOS_COMMIT = "d5978c42f6c910aaca66d3246a80694395bb46a7"
const PHOTOS_FOLDER = "vintage-cars"

const IMPORT_TIMEOUT_MS = 600_000

// The folder each photo goes into, by the number its name starts with
const FOLDERS = [
    { name: "Classics", from: 1, to: 1 },
    { name: "Mustangs", from: 2, to: 6 },
    { name: "Classics", from: 7, to: 20 },
    { name: "Beetles", from: 21, to: 27 },
    { name: "Fiats", from: 28, to: 30 },
    { name: "Mercedes", from: 31, to: 37 },
    { name: "Jaguars", from: 38, to: 40 },
    { name: "Havana", from: 41, to: 50 },
]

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
    FOLDERS,
    ADMIN,
    LIBRARY_NAME,
])

/** The sample photos' paths, the last one first; fetched once into `folder` */
export async function fetchPhotos(folder) {
    await mkdir(folder, { recursive: true })
    const git = (...args) => run("git", ["-C", folder, ...args])

    // A repository of its own, or git would answer for Altitude's, which the folder is inside
    await git("init", "--quiet", ".")
    const head = await git("rev-parse", "--verify", "--quiet", "HEAD").catch(
        () => ({ stdout: "" }),
    )
    if (head.stdout.trim() !== PHOTOS_COMMIT) {
        console.log("Fetching the sample photos (about 155 MB)")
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
    const names = (await readdir(photosFolder)).filter((name) =>
        name.endsWith(".jpg"),
    )

    // The results open with the newest import, so the last one uploaded is the first one shown
    return names
        .sort()
        .reverse()
        .map((name) => path.join(photosFolder, name))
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

/** Imports the photos into folders, out of Triage, and waits until the Library holds every one */
export async function importPhotos(session, photos) {
    const { url, libraryId, token } = session
    const imports = `${url}/import/r/${libraryId}/imports`

    const root = await (
        await get(`${url}/api/folder/r/${libraryId}/tree`, token)
    ).json()
    const { id } = await (
        await post(
            imports,
            { destFolderId: root.id, expectedFiles: photos.length },
            token,
        )
    ).json()

    // One at a time, so the photos are imported, and then shown, in one order on every run
    for (const photo of photos) {
        const name = path.basename(photo)
        const relPath = `${folderOf(name)}/${name}`
        const query = new URLSearchParams({ relPath })
        await post(
            `${imports}/${id}/files?${query}`,
            await readFile(photo),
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

    const { numOfAssets } = await (
        await get(`${url}/api/folder/r/${libraryId}/tree`, token)
    ).json()
    if (numOfAssets !== photos.length) {
        throw new Error(
            `${numOfAssets} of ${photos.length} photos were imported: the server's log names the others`,
        )
    }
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

function folderOf(photoName) {
    const number = Number.parseInt(photoName, 10)
    const folder = FOLDERS.find(
        ({ from, to }) => number >= from && number <= to,
    )

    if (!folder) {
        throw new Error(`${photoName} has no folder: add its number to FOLDERS`)
    }

    return folder.name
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

/** Posts bytes as they are, and anything else as JSON */
function post(url, body, token) {
    const isFile = Buffer.isBuffer(body)

    return answered(
        fetch(url, {
            method: "POST",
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
