/**
 * Stand-ins for the browser, for the suites that run the page's own modules with Alpine's own stores: the
 * few globals Alpine's bundle and the modules touch as they load. No suite itself: `make test-js` takes
 * `*.test.mjs` alone.
 */
import assert from "node:assert/strict"
// The one module of the page imported here: neither it nor what it imports touches the browser as it loads
import { http as httpClient } from "../../altitude/static/js/http/client.js"

/** The `dataset` of the body of a page whose Library has every Feature on */
export const everyFeatureOn = () => ({
    appFeatures: "triage folders albums locations people",
})

/**
 * Puts them in place. Called before the first `import()` of a module of the page, whose static imports would
 * otherwise load first. `page` is what the suite's modules find in the document, over a document and a body
 * that hold nothing and take and dispatch events, of a Library with every Feature on; `http` is what the server answers the HTTP client, by
 * method
 */
export function standInForBrowser({ page = {}, http = {} } = {}) {
    globalThis.window = globalThis
    globalThis.Element = class {}
    globalThis.Document = class {}
    globalThis.MutationObserver = class {
        observe() {}
        disconnect() {}
        takeRecords() {
            return []
        }
    }
    globalThis.CSS = { escape: (text) => text, supports: () => true }
    // Both of the browser's storages, holding nothing and dropping what is written. `make test-js` turns Node's own
    // off, so a module finds only what a suite puts in place
    for (const storage of ["localStorage", "sessionStorage"]) {
        globalThis[storage] = { getItem: () => null, setItem() {} }
    }
    Object.assign(httpClient, http)
    globalThis.document = Object.assign(new EventTarget(), {
        body: Object.assign(new EventTarget(), {
            dataset: everyFeatureOn(),
        }),
        createElement: () => ({}),
        getElementById: () => null,
        querySelector: () => null,
        querySelectorAll: () => [],
        ...page,
    })
}

/**
 * Stand-ins for `localStorage` and `sessionStorage`, for a suite of a module that needs no more of the browser than
 * the two (`standInForBrowser` puts its own in place). Called before the module's `import()`. Answers what each
 * keeps, by key, as a `Map` the suite sets, reads and clears: with both cleared, a new tab of a browser that
 * remembers nothing.
 */
export function standInForStorage() {
    const kept = { localStorage: new Map(), sessionStorage: new Map() }

    for (const [name, map] of Object.entries(kept)) {
        globalThis[name] = keepingStorage(map)
    }

    return kept
}

/**
 * A `localStorage` or a `sessionStorage` that keeps what is set, in `kept`, empty unless the suite gives its own,
 * where a suite is of what the page remembers
 */
export function keepingStorage(kept = new Map()) {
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

/**
 * A stand-in for an element, for a suite whose modules build theirs: its place in the page, its attributes, and the few
 * properties the builders write
 */
export class StandInElement extends EventTarget {
    attributes = new Map()
    children = []
    style = { setProperty() {} }
    className = ""
    disabled = false

    // Over `className`, as the page's is
    classList = {
        contains: (name) => this.className.split(" ").includes(name),
        add: (...names) => {
            for (const name of names) {
                if (!this.classList.contains(name)) {
                    this.className = `${this.className} ${name}`.trim()
                }
            }
        },
        remove: (...names) => {
            this.className = this.className
                .split(" ")
                .filter((name) => !names.includes(name))
                .join(" ")
        },
        toggle: (name, isOn = !this.classList.contains(name)) => {
            this.classList[isOn ? "add" : "remove"](name)
        },
    }

    // The page's attributes are written by name, or as `dataset` has them
    dataset = new Proxy(this.attributes, {
        get: (attributes, key) => attributes.get(dataName(key)),
        set: (attributes, key, value) => attributes.set(dataName(key), value),
    })

    setAttribute(name, value) {
        this.attributes.set(name, String(value))
    }

    getAttribute(name) {
        return this.attributes.get(name) ?? null
    }

    toggleAttribute(name, isOn) {
        if (isOn) this.attributes.set(name, "")
        else this.attributes.delete(name)
    }

    appendChild(child) {
        this.children.push(child)
        return child
    }

    append(...children) {
        this.children.push(...children)
    }

    replaceChildren(...children) {
        this.children = children
    }

    set innerHTML(html) {
        assert.equal(html, "")
        this.children = []
    }

    contains() {
        return false
    }

    /** By one class alone, such as `.values` */
    querySelector(selector) {
        return (
            [...this.all()].find((el) =>
                el.classList.contains(selector.slice(1)),
            ) ?? null
        )
    }

    querySelectorAll() {
        return []
    }

    /** The element itself and all those below it, as the page has them */
    *all() {
        yield this
        for (const child of this.children) {
            if (child instanceof StandInElement) yield* child.all()
        }
    }
}

const dataName = (key) =>
    `data-${key.replace(/[A-Z]/g, (letter) => `-${letter.toLowerCase()}`)}`

/**
 * A stand-in for `XMLHttpRequest`, for a suite that runs the HTTP client itself. The suite's subclass provides `send`,
 * and calls `answer` with what the server answers
 */
export class StandInRequest {
    headers = {}
    upload = {}

    open(method, url) {
        Object.assign(this, { method, url })
    }

    setRequestHeader(name, value) {
        this.headers[name] = value
    }

    getAllResponseHeaders() {
        return this.answerHeaders
    }

    abort() {
        this.onabort()
        this.onloadend()
    }

    answer(status, responseText = "", headers = {}) {
        this.answerHeaders = Object.entries(headers)
            .map(([name, value]) => `${name}: ${value}\r\n`)
            .join("")
        Object.assign(this, { status, responseText })
        this.onload()
        this.onloadend()
    }
}

/** The counts that the after-change module asks for where it asks for every count, in its order */
export const EVERY_COUNT = [
    "nav",
    "folders",
    "albums",
    "locations",
    "fields",
    "triage",
    "duplicates",
    "sequences",
    "people",
]

/**
 * The eleven reloads that the after-change module takes (`js/assets/after-change.js`). Each tells `note` its name and
 * what it was asked for: nothing for a count, the assets for a kind of row
 */
export function notingReloads(note) {
    return Object.fromEntries(
        [...EVERY_COUNT, "todoRows", "locationRows", "dateRows"].map((name) => [
            name,
            (...asked) => note(name, ...asked),
        ]),
    )
}

/** Lets what waits for an answer, and the effects of a change, go on */
export const turn = () => new Promise((resolve) => setTimeout(resolve))
