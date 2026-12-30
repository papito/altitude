import { spawn } from "node:child_process"
import { createWriteStream } from "node:fs"
import { readdir } from "node:fs/promises"
import { createServer } from "node:net"
import path from "node:path"
import { setTimeout as sleep } from "node:timers/promises"

const START_TIMEOUT_MS = 120_000
const STOP_TIMEOUT_MS = 60_000

const PLATFORMS = {
    "darwin-arm64": "macosx-arm64",
    "linux-arm64": "linux-arm64",
    "linux-x64": "linux-x86_64",
    "win32-x64": "windows-x86_64",
}

export async function findJar(repoRoot) {
    if (process.env.JAR) {
        return path.resolve(process.env.JAR)
    }

    const folder = path.join(repoRoot, "out/altitude/platformJar.dest")
    const suffix = `-${PLATFORMS[`${process.platform}-${process.arch}`]}.jar`
    const names = await readdir(folder).catch(() => [])
    const jars = names.filter((name) => name.endsWith(suffix))

    if (jars.length !== 1) {
        throw new Error(
            `Expected one altitude-<version>${suffix} in ${folder}, found ${jars.length}: run ./mill altitude.platformJar, or name a jar in JAR`,
        )
    }

    return path.join(folder, jars[0])
}

export async function startServer({ jar, dataDir, logFile, look }) {
    const port = await freePort()
    const url = `http://localhost:${port}`
    const java = process.env.JAVA_HOME
        ? path.join(process.env.JAVA_HOME, "bin/java")
        : "java"

    const env = Object.fromEntries(
        Object.entries(process.env).filter(
            ([name]) =>
                !name.startsWith("ALTITUDE_") || name === "ALTITUDE_MODELS_DIR",
        ),
    )

    const server = spawn(java, ["-jar", jar], {
        cwd: path.dirname(dataDir),
        env: {
            ...env,
            ALTITUDE_ENV: "prod",
            ALTITUDE_DATA_DIR: dataDir,
            ALTITUDE_DB_ENGINE: "sqlite",
            ALTITUDE_PORT: String(port),
            ALTITUDE_UI_LOOK: look,
        },
        stdio: ["ignore", "pipe", "pipe"],
    })
    const log = createWriteStream(logFile)
    server.stdout.pipe(log, { end: false })
    server.stderr.pipe(log, { end: false })

    let failure = null
    const exited = new Promise((resolve) => {
        server.once("error", (error) => {
            failure = error
            resolve()
        })
        server.once("exit", resolve)
    })
    const isRunning = () =>
        !failure && server.exitCode === null && server.signalCode === null

    async function stop() {
        if (isRunning()) {
            server.kill("SIGTERM")
            await Promise.race([
                exited,
                sleep(STOP_TIMEOUT_MS, null, { ref: false }),
            ])
        }

        if (isRunning()) {
            throw new Error(
                `The server (process ${server.pid}) has not stopped within ${STOP_TIMEOUT_MS / 1000} s: see ${logFile}`,
            )
        }
    }

    const deadline = Date.now() + START_TIMEOUT_MS
    while (!(await isHealthy(url))) {
        if (!isRunning()) {
            throw new Error(
                `The server ended before it answered (${failure?.message ?? `status ${server.exitCode}`}): see ${logFile}`,
            )
        }

        if (Date.now() > deadline) {
            await stop()
            throw new Error(
                `The server did not answer within ${START_TIMEOUT_MS / 1000} s: see ${logFile}`,
            )
        }

        await sleep(300)
    }

    return { url, stop }
}

async function isHealthy(url) {
    try {
        return (await fetch(`${url}/api/health`)).ok
    } catch {
        return false
    }
}

function freePort() {
    return new Promise((resolve, reject) => {
        const probe = createServer()
        probe.once("error", reject)
        probe.listen(0, "localhost", () => {
            const { port } = probe.address()
            probe.close(() => resolve(port))
        })
    })
}
