import { goToLogin, isUnauthorized } from "../common/session.js"

// window.axios comes from lib/axios.min.js, loaded as a plain script
export const http = window.axios.create({
    headers: {
        "Content-Type": "application/json",
    },
})

// A 401 sends the window to the login; the caller still sees the failure, made moot by the page leaving. Not that of a request made
// with `isUnasked`: nobody did anything, and the page has the Selection, the scroll and what was typed until somebody does
http.interceptors.response.use(
    (response) => response,
    (error) => {
        if (
            isUnauthorized(error?.response?.status) &&
            !error.config?.isUnasked
        ) {
            goToLogin()
        }
        return Promise.reject(error)
    },
)

/** The element of the partial a route answers, not yet in the page; null for an empty one */
export async function readPartial(url, signal = undefined) {
    const { data } = await http.get(url, { responseType: "text", signal })
    // Parsing in a template leaves out the doctype before the partial
    const template = document.createElement("template")
    template.innerHTML = data
    return template.content.firstElementChild
}

const defaultValidateStatus =
    http.defaults.validateStatus ?? ((status) => status >= 200 && status < 300)

export function allowHttpStatuses(...statuses) {
    return (status) =>
        defaultValidateStatus(status) || statuses.includes(status)
}

// What axios names a call that ran out of time: `ETIMEDOUT` where its `transitional.clarifyTimeoutError` is on
const TIMEOUT_CODES = ["ECONNABORTED", "ETIMEDOUT"]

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

    if (TIMEOUT_CODES.includes(error?.code)) {
        return "The server took too long to answer"
    }

    if (error?.isAxiosError) {
        return "The server could not be reached"
    }

    return "Something went wrong on this page"
}
