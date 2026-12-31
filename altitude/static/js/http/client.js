import { goToLogin, isUnauthorized } from "../common/session.js"

export class HttpError extends Error {
    constructor(message, { config, response, isTimeout = false }) {
        super(message)
        this.name = "HttpError"
        this.config = config
        this.response = response
        this.isTimeout = isTimeout
    }
}

export const http = {
    get: (url, config) => request("GET", url, undefined, config),
    post: (url, data, config) => request("POST", url, data, config),
    put: (url, data, config) => request("PUT", url, data, config),
    delete: (url, config) => request("DELETE", url, config?.data, config),
}

const isSuccess = (status) => status >= 200 && status < 300

// Not fetch(), which cannot report an upload's progress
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

export async function readPartial(url, signal = undefined) {
    const { data } = await http.get(url, { responseType: "text", signal })
    const template = document.createElement("template")
    template.innerHTML = data
    return template.content.firstElementChild
}

export function allowHttpStatuses(...statuses) {
    return (status) => isSuccess(status) || statuses.includes(status)
}

export function isRefusal(error) {
    const reason = error?.response?.data?.error
    return typeof reason === "string" && reason !== ""
}

export function getHttpErrorMessage(error) {
    if (isRefusal(error)) {
        return error.response.data.error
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
