const SEPARATOR = "/"

export function ignoresName(ignored, name) {
    const folded = name.toLowerCase()

    return (
        ignored.names.includes(folded) ||
        ignored.prefixes.some((prefix) => folded.startsWith(prefix)) ||
        ignored.suffixes.some((suffix) => folded.endsWith(suffix))
    )
}

function inPathOrder(files) {
    const collator = new Intl.Collator(undefined, { numeric: true })

    return files.sort((a, b) =>
        collator.compare(a.path.join(SEPARATOR), b.path.join(SEPARATOR)),
    )
}

function picked(files, topFolders) {
    return {
        files: inPathOrder(files),
        folder: topFolders.length === 1 ? topFolders[0] : null,
        folders: topFolders.length,
    }
}

export function filesOfInput(inputEl, ignored) {
    const below = inputEl.webkitdirectory ? 1 : 0
    const files = [...inputEl.files]
        .map((file) => ({
            file,
            path: (file.webkitRelativePath || file.name).split(SEPARATOR),
        }))
        .filter(
            ({ file, path }) =>
                file.size > 0 &&
                !path.slice(below).some((name) => ignoresName(ignored, name)),
        )
    const isFolder = inputEl.webkitdirectory && files.length > 0

    return picked(files, isFolder ? [files[0].path[0]] : [])
}

function readFile(entry) {
    return new Promise((resolve, reject) => entry.file(resolve, reject))
}

async function childrenOf(directoryEntry) {
    const reader = directoryEntry.createReader()
    const children = []

    // One readEntries() call may return only part of a large folder
    for (;;) {
        const batch = await new Promise((resolve, reject) =>
            reader.readEntries(resolve, reject),
        )
        if (batch.length === 0) {
            return children
        }
        children.push(...batch)
    }
}

async function walk(entry, parents, ignored, files) {
    const path = [...parents, entry.name]

    if (entry.isDirectory) {
        for (const child of await childrenOf(entry)) {
            if (!ignoresName(ignored, child.name)) {
                await walk(child, path, ignored, files)
            }
        }
    } else {
        try {
            const file = await readFile(entry)
            if (file.size > 0) {
                files.push({ file, path })
            }
        } catch (error) {
            console.warn(`Could not read ${path.join(SEPARATOR)}`, error)
        }
    }
}

/** Call before the `drop` handler returns or awaits: `items` is empty after */
export function entriesOfDrop(dataTransfer) {
    return [...dataTransfer.items]
        .filter((item) => item.kind === "file")
        .map((item) => item.webkitGetAsEntry())
        .filter(Boolean)
}

export async function filesOfEntries(entries, ignored) {
    const files = []
    const isOneFolder = entries.length === 1 && entries[0].isDirectory
    const tops = isOneFolder
        ? entries
        : entries.filter((entry) => !ignoresName(ignored, entry.name))

    for (const entry of tops) {
        await walk(entry, [], ignored, files)
    }

    return picked(
        files,
        tops.filter((entry) => entry.isDirectory).map((entry) => entry.name),
    )
}

export function uploadOf(kind, { files, folder, folders }) {
    if (kind === "file") {
        return {
            name: null,
            files: files.map(({ file, path }) => ({
                file,
                relPath: path.at(-1),
            })),
        }
    }

    const isTop = folders === 1 && files.every(({ path }) => path.length > 1)
    const counted = folders === 1 ? "1 folder" : `${folders} folders`

    return {
        name: isTop ? folder : folders > 0 ? counted : null,
        files: files.map(({ file, path }) => ({
            file,
            relPath: path.slice(isTop ? 1 : 0).join(SEPARATOR),
        })),
    }
}
