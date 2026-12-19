/**
 * The History dialog's filters (`js/alpine/components/external-history.js`), with its Dates field
 * (`js/alpine/components/date-range.js`): a change reads the first page anew, and a read that fails is reported, leaves the list as
 * it was and puts the top back as the list has it, the Dates with no read of their own. The modules are the page's own, on
 * stand-ins for the dialog's elements, which wire the components' events as the templates do; the server's answers are held until
 * the test gives them. Run by `make test-js`.
 */
import { beforeEach, test } from "node:test"
import assert from "node:assert/strict"
import { StandInElement, standInForBrowser, turn } from "./stand-ins.mjs"

/** The reads the dialog asked for, each held until the test answers it, in the order they were asked */
const reads = []

/**
 * An element of the dialog, found by the few selectors that the components use: a tag, `#id`, `[attribute]` and `:checked`, a
 * list of them split by commas. An event that bubbles goes on to the element that holds it
 */
class El extends StandInElement {
    parent = null
    checked = false
    scrollTop = 0

    constructor(tag, attributes = {}, children = []) {
        super()
        this.tag = tag
        for (const [name, value] of Object.entries(attributes)) {
            this.setAttribute(name, value)
        }
        this.name = attributes.name ?? ""
        this.value = attributes.value ?? ""
        this.append(...children)
    }

    append(...children) {
        children.forEach((child) => (child.parent = this))
        super.append(...children)
    }

    matches(selector) {
        return selector.split(",").some((one) => {
            const [, tag, id, rest] = one
                .trim()
                .match(/^([a-z]*)(?:#([\w-]+))?(.*)$/)
            const names = [...rest.matchAll(/\[([\w-]+)\]/g)].map((m) => m[1])
            return (
                (!tag || tag === this.tag) &&
                (!id || id === this.getAttribute("id")) &&
                names.every((name) => this.attributes.has(name)) &&
                (!rest.includes(":checked") || this.checked)
            )
        })
    }

    querySelectorAll(selector) {
        return [...this.all()].slice(1).filter((el) => el.matches(selector))
    }

    querySelector(selector) {
        return this.querySelectorAll(selector)[0] ?? null
    }

    closest(selector) {
        return this.matches(selector) ? this : this.parent?.closest(selector)
    }

    replaceWith(other) {
        const siblings = this.parent.children
        siblings[siblings.indexOf(this)] = other
        other.parent = this.parent
    }

    dispatchEvent(event) {
        super.dispatchEvent(event)
        if (event.bubbles && this.parent) {
            this.parent.dispatchEvent(event)
        }
        return true
    }
}

standInForBrowser({
    page: {
        // The template that a partial's answer is parsed in: the answer is the list as the test gives it
        createElement: () => ({
            set innerHTML(list) {
                this.content = { firstElementChild: list }
            },
        }),
    },
    http: {
        get: (url, { signal }) =>
            new Promise((resolve, reject) => {
                reads.push({ url, answer: resolve, fail: reject })
                signal.addEventListener("abort", () =>
                    reject(new Error("canceled")),
                )
            }),
    },
})

const js = "../../altitude/static/js/"
const { Alpine } = await import(`${js}lib/alpine.esm.min.js`)
const { Const } = await import(`${js}constants.js`)
const { externalHistory } = await import(
    `${js}alpine/components/external-history.js`
)
const { dateRange } = await import(`${js}alpine/components/date-range.js`)

/** What the snackbar was told, as [type, message] */
let told

beforeEach(() => {
    reads.length = 0
    told = []
    Alpine.store(Const.state.snackbar, {
        add: (type, message) => told.push([type, message]),
    })
})

// The chips, by the kinds of their groups
const GROUPS = { Removals: "removed removed_gone", Pauses: "paused resumed" }
const ALL_KINDS = Object.values(GROUPS).join(" ").split(" ")

/** The list as the server renders it, of `state`, the parameters it was read by */
function listOf(state) {
    return new El("section", {
        id: "externalHistory",
        "data-app-history-state": new URLSearchParams(state).toString(),
    })
}

/**
 * The History dialog as an External folder opens it, with the toggle and on its side, every kind and any day; or as the root
 * folder's ⋯ menu does, in "All" with no toggle. Its components run as their `x-data` and `x-on` have them
 */
function dialogOf({ fromRoot = false } = {}) {
    const all = new El("input", { name: "all", value: fromRoot ? "true" : "" })
    const sides = [
        new El("button", {
            "data-app-history-all": "true",
            "aria-pressed": "false",
        }),
        new El("button", {
            "data-app-history-all": "",
            "aria-pressed": "true",
        }),
    ]
    const toggle = new El("div", { "data-app-history-scope": "" }, [
        all,
        ...sides,
    ])
    const chips = Object.entries(GROUPS).map(([group, kinds]) =>
        Object.assign(new El("input", { "data-app-history-kinds": kinds }), {
            group,
            checked: true,
        }),
    )
    const changes = new El(
        "fieldset",
        { "data-app-history-kinds-param": "kind" },
        chips,
    )
    const refs = {
        input: new El("input"),
        from: new El("input", { name: "from" }),
        to: new El("input", { name: "to" }),
    }
    const datesEl = new El(
        "div",
        { "x-data": "dateRange" },
        Object.values(refs),
    )
    const dates = Object.assign(dateRange(), { $root: datesEl, $refs: refs })
    datesEl.addEventListener("date-range-put", (event) =>
        dates.put(event.detail),
    )
    const scope = fromRoot
        ? [all]
        : [new El("input", { name: "historyFolderId", value: "ef1" }), toggle]
    const filters = new El(
        "div",
        { "data-app-history-filters": "", "data-app-history-url": "/history" },
        [...scope, changes, datesEl],
    )
    const shown = [
        ...(fromRoot ? [["all", "true"]] : [["historyFolderId", "ef1"]]),
        ...ALL_KINDS.map((kind) => ["kind", kind]),
    ]
    const scroller = new El("div", { "data-app-history-scroller": "" }, [
        listOf(shown),
    ])
    const root = new El("div", { id: "externalHistoryDialog" }, [
        filters,
        scroller,
    ])
    const history = Object.assign(externalHistory(), { $root: root })
    filters.addEventListener("date-range-set", () => history.applyFilters())

    return {
        /** "All" pressed */
        pressAll: () =>
            history.pickScope({ target: sides[0], currentTarget: toggle }),
        /** A chip turned off */
        turnOff(group) {
            chips.find((chip) => chip.group === group).checked = false
            history.pickChanges({ currentTarget: changes })
        },
        /** A range picked, as the calendar closes on it */
        pickDays(from, to) {
            dates.setRange(from, to)
            dates.settle()
        },
        /** What the top shows: the toggle's pressed side, the chips on and those disabled, the Dates */
        top: () => ({
            pressed: fromRoot
                ? null
                : sides.find(
                      (side) => side.getAttribute("aria-pressed") === "true",
                  ).dataset.appHistoryAll,
            all: all.value,
            on: chips.filter((chip) => chip.checked).map((chip) => chip.group),
            disabled: chips
                .filter((chip) => chip.disabled)
                .map((chip) => chip.group),
            dates: [dates.from, dates.to, refs.from.value, refs.to.value],
            label: refs.input.value,
        }),
        list: () => scroller.children[0],
        scroller,
    }
}

const failures = {
    answered: {
        fail: Object.assign(new Error("Request failed"), {
            response: {
                status: 500,
                headers: { "content-type": "text/html" },
                data: "",
            },
        }),
        said: "HTTP 500",
    },
    unanswered: {
        fail: new Error("Network Error"),
        said: "No answer from the server",
    },
}

test("A change whose read fails is reported, the list stays, and the top is put back as the list has it", async (t) => {
    // A read that got no answer is logged too
    t.mock.method(console, "error", () => {})
    const changes = {
        "the toggle's other side": (dialog) => dialog.pressAll(),
        "a chip turned off, which disables the last one on": (dialog) =>
            dialog.turnOff("Removals"),
        "a range of Dates": (dialog) =>
            dialog.pickDays("2024-06-01", "2024-06-30"),
    }
    for (const fromRoot of [false, true]) {
        for (const [change, make] of Object.entries(changes)) {
            if (fromRoot && change.includes("toggle")) continue
            for (const [failure, { fail, said }] of Object.entries(failures)) {
                const why = `${change}, ${failure}${fromRoot ? ", from the root" : ""}`
                told = []
                reads.length = 0
                const dialog = dialogOf({ fromRoot })
                const before = dialog.top()
                const list = dialog.list()

                make(dialog)
                assert.notDeepEqual(dialog.top(), before, why)
                assert.equal(reads.length, 1, why)
                reads[0].fail(fail)
                await turn()

                assert.deepEqual(
                    told,
                    [
                        [
                            "error",
                            `Error for request to ${reads[0].url}. ${said}`,
                        ],
                    ],
                    why,
                )
                assert.equal(dialog.list(), list, why)
                assert.deepEqual(dialog.top(), before, why)
                // Putting the Dates back asked for no read of its own
                assert.equal(reads.length, 1, why)
            }
        }
    }
})

test("A read that a newer change superseded says nothing; the newer one's failure puts back both changes", async (t) => {
    t.mock.method(console, "error", () => {})
    const dialog = dialogOf()
    const before = dialog.top()

    dialog.turnOff("Removals")
    dialog.pickDays("2024-06-01", "2024-06-30")
    assert.equal(reads.length, 2)
    await turn()
    assert.deepEqual(told, [])
    assert.deepEqual(dialog.top().on, ["Pauses"])

    reads[1].fail(failures.unanswered.fail)
    await turn()

    assert.equal(told.length, 1)
    assert.deepEqual(dialog.top(), before)
})

test("A read that comes back takes the list's place, and the top stays as it was changed", async () => {
    const dialog = dialogOf()
    dialog.scroller.scrollTop = 300

    dialog.turnOff("Removals")
    const changed = dialog.top()
    assert.match(
        reads[0].url,
        /^\/history\?historyFolderId=ef1&kind=paused&kind=resumed$/,
    )
    const list = listOf([
        ["historyFolderId", "ef1"],
        ["kind", "paused"],
        ["kind", "resumed"],
    ])
    reads[0].answer({ data: list })
    await turn()

    assert.equal(dialog.list(), list)
    assert.equal(dialog.scroller.scrollTop, 0)
    assert.deepEqual(told, [])
    assert.deepEqual(dialog.top(), changed)
    assert.deepEqual(changed.disabled, ["Pauses"])
})
