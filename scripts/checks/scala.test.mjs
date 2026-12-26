import { test } from "node:test"
import assert from "node:assert/strict"
import { basename } from "node:path"

import {
    SCALA_COMMENT,
    files,
    lineOf,
    matches,
    read,
    withoutComments,
} from "./sources.mjs"

const sources = files(/^altitude\/src\/.*\.scala$/)
const suites = files(/^altitude\/test\/src\/.*\.scala$/)

// Classes from before the rule. The list only gets shorter
const TAKES_ALTITUDE = [
    "AlbumService",
    "AssetEditService",
    "AssetService",
    "AuditService",
    "Availability",
    "BackupForm",
    "BackupService",
    "BackupWriter",
    "BaseService",
    "CurationService",
    "DatabaseCopy",
    "DestinationCheck",
    "EditRenderService",
    "ExportService",
    "ExternalFolderService",
    "ExternalHistory",
    "ExternalMemory",
    "ExternalMoves",
    "ExternalOriginals",
    "ExternalPurges",
    "ExternalRefreshes",
    "ExternalRemovals",
    "ExternalReturns",
    "ExternalRun",
    "ExternalRuns",
    "ExternalScan",
    "FaceDetectionService",
    "FaceRecognitionService",
    "FaceScanService",
    "FileStores",
    "FileSystemStoreService",
    "FolderService",
    "ImportPipelineService",
    "ImportService",
    "LocationService",
    "ObjectStoreService",
    "OwnerRules",
    "PersonService",
    "PurgePipelineService",
    "Recoverables",
    "RefreshPipelineService",
    "RepositoryService",
    "ScanRun",
    "SearchService",
    "SequenceService",
    "SettingsService",
    "ShortcutService",
    "ShownFiles",
    "StackService",
    "StagingService",
    "StatsService",
    "SystemService",
    "UserService",
    "WatchFolderService",
]

const SECTIONS = ["Setup", "Mocks", "Assertions", "Edge cases"]

test("Every Scala test opens with a comment in the sections of altitude/AGENTS.md", () => {
    let tests = 0
    const wrong = suites.flatMap((path) => {
        const text = read(path)
        const code = withoutComments(text, SCALA_COMMENT)
        return [...code.matchAll(/^ {2}test\(/gm)].flatMap(({ index }) => {
            tests++
            const body = text.slice(index).match(/\{\s*\n([\s\S]*)/)?.[1] ?? ""
            const comment = body.match(/^\s*\/\*\*[\s\S]*?\*\//)?.[0]
            const found = [
                ...(comment ?? "").matchAll(/^\s*\* ([A-Z][A-Za-z ]+):$/gm),
            ].map((match) => match[1])
            const isRight =
                found.includes("Setup") &&
                found.includes("Assertions") &&
                found.every((name) => SECTIONS.includes(name)) &&
                found.join() ===
                    SECTIONS.filter((name) => found.includes(name)).join()
            return isRight
                ? []
                : [
                      `${path}:${lineOf(text, index)} ${found.join(", ") || "no comment"}`,
                  ]
        })
    })
    assert.ok(tests > 1000, `Only ${tests} tests were found`)
    assert.deepEqual(wrong, [])
})

test("Every Scala suite is in a bundle's list, or it never runs", () => {
    const lists = files(
        /^altitude\/test\/src\/altitude\/core\/suites\/.*\.scala$/,
    )
        .map(read)
        .join("\n")
    const classes = suites.flatMap((path) =>
        [...read(path).matchAll(/^(@DoNotDiscover )?class (\w+Tests)\b/gm)].map(
            ([, annotation, name]) => ({ path, annotation, name }),
        ),
    )
    assert.notEqual(classes.length, 0)
    assert.deepEqual(
        classes
            .filter(({ name }) => !new RegExp(`\\bnew ${name}\\b`).test(lists))
            .map(({ path }) => path),
        [],
        "Add the suite to its list in altitude/core/suites",
    )
    assert.deepEqual(
        classes.filter(({ annotation }) => !annotation).map(({ path }) => path),
        [],
        "Annotate the suite @DoNotDiscover, or it runs twice",
    )
})

test("No Scala test is left tagged Focused", () => {
    assert.deepEqual(
        matches(
            suites.filter((path) => basename(path) !== "TestFocus.scala"),
            /^ {2}test\([^\n]*\bFocused\b/gm,
            SCALA_COMMENT,
        ),
        [],
    )
})

const FORBIDDEN = [
    {
        name: "A route reads its body with @formPost or unscrubbedJson, not cask's own, which answers a stack trace",
        paths: sources,
        pattern: /@cask\.post(?:Form|Json)\b/g,
    },
    {
        name: "The pipelines of an import keep the order of the files",
        paths: sources.filter(
            (path) =>
                path.includes("/pipeline/") &&
                basename(path) !== "RenderQueue.scala",
        ),
        pattern: /\bmapAsyncUnordered\b/g,
    },
    {
        name: "What the server closes is in Altitude.cleanup, not in a JVM shutdown hook, which runs beside the drain of the queues",
        paths: sources,
        pattern: /\baddShutdownHook\b/g,
    },
    {
        name: "A Setting is read in the service, never in a DAO",
        paths: sources.filter((path) => path.includes("/core/dao/")),
        pattern: /\bapp\.settings\b|\bSettingsService\b/g,
    },
    {
        name: "ONNX Runtime is opened through OnnxEnvironment and OnnxSessions, or it sends telemetry",
        paths: sources.filter(
            (path) => basename(path) !== "SceneEmbedder.scala",
        ),
        pattern: /\bOrtEnvironment\.getEnvironment\b|\.createSession\(/g,
    },
    {
        name: "A test builds its Altitude with TestAltitudeApp, never with the real models",
        paths: suites.filter(
            (path) => basename(path) !== "TestAltitudeApp.scala",
        ),
        pattern: /\bnew Altitude\(/g,
    },
]

for (const { name, paths, pattern } of FORBIDDEN)
    test(name, () => {
        assert.notEqual(paths.length, 0)
        assert.deepEqual(matches(paths, pattern, SCALA_COMMENT), [])
    })

test("No new class of a service takes app: Altitude", () => {
    const taking = sources
        .filter((path) => path.includes("/core/service/"))
        .flatMap((path) => {
            const code = withoutComments(read(path), SCALA_COMMENT)
            return [...code.matchAll(/\bapp: Altitude\b/g)].flatMap(
                ({ index }) => {
                    const [, kind, name] = [
                        ...code
                            .slice(0, index)
                            .matchAll(/\b(class|trait|def) (\w+)/g),
                    ].at(-1)
                    return kind === "class" ? [name] : []
                },
            )
        })
    assert.deepEqual(
        taking.filter((name) => !TAKES_ALTITUDE.includes(name)),
        [],
        "Give the class each service and DAO that it needs (Wiring a service, altitude/AGENTS.md)",
    )
    assert.deepEqual(
        TAKES_ALTITUDE.filter((name) => !taking.includes(name)),
        [],
        "Remove the converted class from TAKES_ALTITUDE",
    )
})
