/**
 * What the page says of a request that failed (`js/common/request-failure.js`, `js/http/client.js`): plain words, with the
 * path, the status and the browser's own words left to the console, and the server's words where it wrote them for a person.
 * Run by `make test-js`.
 */
import { beforeEach, test } from "node:test"
import assert from "node:assert/strict"
import { standInForBrowser } from "./stand-ins.mjs"

standInForBrowser()

const js = "../../altitude/static/js/"
const { Alpine } = await import(`${js}lib/alpine.esm.min.js`)
const { Const } = await import(`${js}constants.js`)
const { reportFailure, reportUnaskedReadFailure } = await import(
    `${js}common/request-failure.js`
)
const { getHttpErrorMessage } = await import(`${js}http/client.js`)

/** What the snackbar was told, as [type, message] */
let told

beforeEach(() => {
    told = []
    Alpine.store(Const.state.snackbar, {
        add: (type, message) => told.push([type, message]),
    })
})

const PATH = "/htmx/search/r/2321fb8c?view=repository&sort=created_at"

/** Asserts that `message` holds none of `internals`, the words of a failure that are not for a person */
function assertPlain(message, internals, why) {
    assert.ok(message, why)
    for (const internal of ["HTTP", ...internals]) {
        assert.ok(
            !message.includes(internal),
            `${why}: "${message}" holds "${internal}"`,
        )
    }
}

/** Whether a call to the console's `logged` method held `detail` */
function logs(logged, detail) {
    return logged.mock.calls.some((call) =>
        call.arguments.some(
            (argument) =>
                argument === detail || String(argument).includes(detail),
        ),
    )
}

test("Failures without a user-facing message show a plain one and log details", (t) => {
    const logged = t.mock.method(console, "error", () => {})
    const failures = {
        "a 500": {
            status: 500,
            contentType: "text/plain",
            text: "Error 500: Internal Server Error",
        },
        "a 404 that names a table": {
            status: 404,
            contentType: "text/plain",
            text: "Cannot find record in 'asset' by id",
        },
        "no answer": {},
    }
    for (const [why, failure] of Object.entries(failures)) {
        told = []
        logged.mock.resetCalls()

        reportFailure({ ...failure, path: PATH })

        assert.equal(told.length, 1, why)
        assert.equal(told[0][0], "error", why)
        assertPlain(
            told[0][1],
            [PATH, String(failure.status), failure.text].filter(Boolean),
            why,
        )
        assert.ok(logs(logged, PATH), why)
    }
})

test("Failed axios calls show a plain message and log details", (t) => {
    const logged = t.mock.method(console, "error", () => {})
    const url = "/api/asset/r/2321fb8c/move"
    const failures = {
        "a 500": Object.assign(
            new Error("Request failed with status code 500"),
            {
                isAxiosError: true,
                config: { url },
                response: {
                    status: 500,
                    statusText: "Internal Server Error",
                    data: "Error 500: Internal Server Error",
                },
            },
        ),
        "a timeout": Object.assign(new Error("timeout of 60000ms exceeded"), {
            isAxiosError: true,
            code: "ECONNABORTED",
            config: { url },
            request: {},
        }),
        "a lost connection": Object.assign(new Error("Network Error"), {
            isAxiosError: true,
            code: "ERR_NETWORK",
            config: { url },
            request: {},
        }),
        "a script error": new TypeError(
            "Cannot read properties of undefined (reading 'id')",
        ),
    }
    const said = Object.entries(failures).map(([why, error]) => {
        logged.mock.resetCalls()

        const message = getHttpErrorMessage(error)

        assertPlain(message, [url, "500", error.message], why)
        assert.ok(logs(logged, error), why)
        return message
    })
    assert.equal(new Set(said).size, said.length)
})

test("The server's user-facing rejection message is shown as is", (t) => {
    const logged = t.mock.method(console, "error", () => {})
    const refusals = [
        [409, "warning", "The folder was moved meanwhile"],
        [403, "error", "Forbidden: Requires Organize in this Library."],
        [503, "error", "The search took too long. Narrow it and try again."],
    ]
    for (const [status, type, text] of refusals) {
        told = []
        reportFailure({ status, contentType: "text/plain", text, path: PATH })
        assert.deepEqual(told, [[type, text]], `${status}`)
    }

    const reason = "The destination folder is in the Trash"
    assert.equal(
        getHttpErrorMessage({
            isAxiosError: true,
            response: { status: 400, data: { error: reason } },
        }),
        reason,
    )
    assert.equal(logged.mock.callCount(), 0)
})

test("A read that nobody asked for tells of a refusal, and only logs that no answer came", (t) => {
    const logged = t.mock.method(console, "error", () => {})
    const config = { url: PATH }

    reportUnaskedReadFailure({ config })
    assert.deepEqual(told, [])
    assert.ok(logs(logged, PATH))

    reportUnaskedReadFailure({
        config,
        response: {
            status: 503,
            headers: { "content-type": "text/plain" },
            data: "The search took too long",
        },
    })
    assert.deepEqual(told, [["error", "The search took too long"]])
})
