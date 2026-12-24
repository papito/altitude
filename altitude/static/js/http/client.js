import { goToLogin, isUnauthorized } from "../common/session.js"

/** A failed request. It has no `response` if it timed out (`isTimeout`), was cancelled or lost its connection */
export class HttpError extends Error {
    constructor(message, { config, response, isTimeout = false }) {
        super(message)
        this.name = "HttpError"
        this.config = config
        this.response = response
        this.isTimeout = isTimeout
    }
}

/**
 * The client for every request that is not htmx's. `config` takes `params` (a null is left out), `data` (`delete` alone), `headers`,
 * `responseType: "text"` (an answer is otherwise parsed where it is JSON), `timeout` in ms, `signal`, `validateStatus`,
 * `onUploadProgress` and `isUnasked`. Resolves with the answer's `status`, `headers` (by lowercase name) and `data`, or
 * rejects with an `HttpError`.
 */
export const http = {
    get: (url, config) => request("GET", url, undefined, config),
    post: (url, data, config) => request("POST", url, data, config),
    put: (url, data, config) => request("PUT", url, data, config),
    delete: (url, config) => request("DELETE", url, config?.data, config),
}

const isSuccess = (status) => status >= 200 && status < 300

// By XMLHttpRequest, since fetch() does not report an upload's progress
function request(method, url, data, options) {
    const config = { ...options, url }
    const {
        params,
        headers,
        responseType,
        timeout = 0,
        signal,
        validateStatus = isSuccess,
        onUploadProgress = null,
        isUnasked = false,
    } = config

    return new Promise((resolve, reject) => {
        const fail = (message, outcome) =>
            reject(new HttpError(message, { config, ...outcome }))

        if (signal?.aborted) {
            fail("Request cancelled")
            return
        }

        const xhr = new XMLHttpRequest()
        const cancel = () => xhr.abort()

        xhr.open(method, withParams(url, params))
        xhr.timeout = timeout
        const sentHeaders = {
            // Some routes answer JSON only to a request that names it
            Accept: "application/json, text/plain, */*",
            ...(data !== undefined && { "Content-Type": "application/json" }),
            ...headers,
        }
        for (const [name, value] of Object.entries(sentHeaders)) {
            xhr.setRequestHeader(name, value)
        }

        xhr.upload.onprogress = onUploadProgress
        xhr.ontimeout = () =>
            fail(`No answer within ${timeout} ms`, { isTimeout: true })
        xhr.onerror = () => fail("Connection failed")
        xhr.onabort = () => fail("Request cancelled")
        xhr.onloadend = () => signal?.removeEventListener("abort", cancel)
        xhr.onload = () => {
            const { status, responseText } = xhr
            const response = {
                status,
                headers: responseHeaders(xhr),
                data:
                    responseType === "text"
                        ? responseText
                        : parsedIfJson(responseText),
            }

            if (validateStatus(status)) {
                resolve(response)
                return
            }
            // The caller still sees the failure, made moot by the page leaving. A request nobody asked for leaves the page
            // alone, with its Selection, scroll and typed text, until somebody does something
            if (isUnauthorized(status) && !isUnasked) {
                goToLogin()
            }
            fail(`Request failed with status ${status}`, { response })
        }

        signal?.addEventListener("abort", cancel)
        xhr.send(data instanceof Blob ? data : JSON.stringify(data))
    })
}

function withParams(url, params = {}) {
    const query = new URLSearchParams(
        Object.entries(params).filter(([, value]) => value != null),
    ).toString()
    return query ? `${url}${url.includes("?") ? "&" : "?"}${query}` : url
}

function responseHeaders(xhr) {
    const lines = xhr.getAllResponseHeaders().matchAll(/^([^:\n]+): ?(.*)$/gm)
    return Object.fromEntries(
        Array.from(lines, ([, name, value]) => [name, value]),
    )
}

function parsedIfJson(text) {
    try {
        return JSON.parse(text)
    } catch {
        return text
    }
}

/** The root element of a route's partial, not yet in the page; null if empty */
export async function readPartial(url, signal = undefined) {
    const { data } = await http.get(url, { responseType: "text", signal })
    // Parsing in a template leaves out the doctype before the partial
    const template = document.createElement("template")
    template.innerHTML = data
    return template.content.firstElementChild
}

export function allowHttpStatuses(...statuses) {
    return (status) => isSuccess(status) || statuses.includes(status)
}

/**
 * The reason of a JSON refusal (`{"error": ...}`, every JSON route's shape), else plain words for the
 * kind of failure, with the error itself written to the console.
 */
export function getHttpErrorMessage(error) {
    const reason = error?.response?.data?.error

    if (typeof reason === "string" && reason) {
        return reason
    }

    console.error(error)

    if (error?.response) {
        return "The server could not complete the request"
    }

    if (error?.isTimeout) {
        return "The server took too long to answer"
    }

    if (error instanceof HttpError) {
        return "The server could not be reached"
    }

    return "Something went wrong on this page"
}
