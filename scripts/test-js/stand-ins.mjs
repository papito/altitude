/**
 * Stand-ins for the browser, for the suites that run the page's own modules with Alpine's own stores: the
 * few globals Alpine's bundle and the modules touch as they load. No suite itself: `make test-js` takes
 * `*.test.mjs` alone.
 */

/**
 * Puts them in place. Called before the first `import()` of a module of the page, whose static imports would
 * otherwise load first. `page` is what the suite's modules find in the document, over a document and a body
 * that hold nothing and take and dispatch events; `http` is what the server answers the axios client, by
 * method
 */
export function standInForBrowser({ page = {}, http = {} } = {}) {
    globalThis.window = globalThis
    globalThis.Element = class {}
    globalThis.MutationObserver = class {
        observe() {}
        disconnect() {}
        takeRecords() {
            return []
        }
    }
    globalThis.CSS = { escape: (text) => text, supports: () => true }
    globalThis.localStorage = { getItem: () => null, setItem() {} }
    globalThis.axios = {
        create: () => ({
            defaults: {},
            interceptors: { response: { use() {} } },
            ...http,
        }),
    }
    globalThis.document = Object.assign(new EventTarget(), {
        body: Object.assign(new EventTarget(), { dataset: {} }),
        createElement: () => ({}),
        getElementById: () => null,
        querySelector: () => null,
        querySelectorAll: () => [],
        ...page,
    })
}

/** A `localStorage` that keeps what is set, empty to begin with, where a suite is of what the page remembers */
export function keepingStorage() {
    const kept = new Map()
    return {
        getItem: (key) => kept.get(key) ?? null,
        setItem: (key, value) => kept.set(key, String(value)),
        get length() {
            return kept.size
        },
    }
}

/** A `localStorage` that fails every read and write, as a browser that keeps nothing for the page has it */
export function refusingStorage() {
    const refuse = () => {
        throw new Error("The browser refused")
    }
    return { getItem: refuse, setItem: refuse }
}

/** Lets what waits for an answer, and the effects of a change, go on */
export const turn = () => new Promise((resolve) => setTimeout(resolve))
