/**
 * The values of the explorer's Fields tab (`js/common/field-list.js`): what a click on one searches for, which are
 * pressed and which dimmed, and which search their counts are read for. The modules are the page's own, with Alpine's own
 * stores, on stand-ins for the document and its elements; htmx notes the searches, which land when the test says so. Run
 * by `make test-js`.
 */
import { beforeEach, test } from "node:test"
import assert from "node:assert/strict"
import { StandInElement, standInForBrowser, turn } from "./stand-ins.mjs"

const listEl = new StandInElement()
listEl.id = "fieldList"
/** The results' pane, which htmx marks while a search is out */
const contentEl = new StandInElement()
contentEl.id = "content"
/** Whether the explorer shows the Fields tab */
let isTabOpen

/** The fields that the server answers */
let fields

/** The searches that counts were read for, and the reads held back until the test answers them, if it holds any */
const counted = []
let heldReads

standInForBrowser({
    page: {
        createElement: () => new StandInElement(),
        getElementById: (id) =>
            [contentEl, ...(isTabOpen ? listEl.all() : [])].find(
                (el) => el.id === id,
            ) ?? null,
    },
    http: {
        get(url) {
            counted.push(url.split("?")[1])
            return heldReads
                ? new Promise((resolve, reject) =>
                      heldReads.push({
                          answer: (data) => resolve({ data }),
                          fail: () => reject(new Error("Failed")),
                      }),
                  )
                : Promise.resolve({ data: fields })
        },
    },
})

/** The queries htmx was asked for */
const searches = []
globalThis.htmx = {
    ajax(_method, url) {
        searches.push(url.split("?")[1])
        contentEl.classList.add("htmx-request")
        return Promise.resolve()
    },
}

const js = "../../altitude/static/js/"
const { Alpine } = await import(`${js}lib/alpine.esm.min.js`)
const { Const } = await import(`${js}constants.js`)
const { context } = await import(`${js}context.js`)
const { createSearchParamsStore } = await import(`${js}stores/search-params.js`)
const { openFieldList, refreshFieldCounts, showFieldsOfResults } = await import(
    `${js}common/field-list.js`
)
const { registerFieldListeners } = await import(`${js}listeners/fields.js`)

globalThis.ctx = context
Alpine.store(Const.context.repoId, "library")
Alpine.store(Const.state.currentView, { isTriageView: () => false })
/** The kinds of the messages shown */
const messages = []
Alpine.store(Const.state.snackbar, { add: (type) => messages.push(type) })
registerFieldListeners()

const fieldOf = (id, counts) => ({
    id,
    name: id,
    color: null,
    isMultiple: true,
    takesAnyValue: false,
    values: Object.entries(counts).map(([value, numOfAssets]) => ({
        id: value,
        value,
        label: value,
        numOfAssets,
    })),
})

/** The results of the search `query` land */
function land(query) {
    contentEl.classList.remove("htmx-request")
    Alpine.store(Const.state.searchParams).resultsLanded(query)
    showFieldsOfResults()
}

/** Opens the page on the search `query`, whose results are not there yet */
function openPage(query) {
    const searchParams = createSearchParamsStore()
    searchParams.seedFromLocation(`?${query}`)
    Alpine.store(Const.state.searchParams, searchParams)
}

/** Opens the tab over the results of `query` */
async function openTab(query) {
    openPage(query)
    land(Alpine.store(Const.state.searchParams).toQueryString())
    isTabOpen = true
    openFieldList()
    await turn()
}

const valueEl = (pick) =>
    document.getElementById(`fieldValue-${pick.replace(":", "-")}`)

const click = (pick) => valueEl(pick).dispatchEvent(new Event("click"))

/** The values in the list that have the attribute set to true */
const valuesThatAre = (attribute) =>
    fields.flatMap(({ id, values }) =>
        values
            .map((value) => `${id}:${value.id}`)
            .filter((pick) => valueEl(pick).getAttribute(attribute) === "true"),
    )

/** What stands beside each value of the first field */
const countsShown = () =>
    fields[0].values.map(
        ({ id }) =>
            document.getElementById(`fieldValueCount-colour-${id}`).textContent,
    )

const pickedIn = (query) => new URLSearchParams(query).get("fieldValues")

beforeEach(() => {
    searches.length = 0
    messages.length = 0
    counted.length = 0
    heldReads = null
    isTabOpen = false
    contentEl.classList.remove("htmx-request")
    refreshFieldCounts()
    fields = [
        fieldOf("colour", { red: 3, blue: 2, gold: 0 }),
        fieldOf("printed", { true: 4, false: 0 }),
    ]
})

test("Fields whose values are typed are listed after the others, and a group with no field is left out", async () => {
    const groups = () =>
        listEl.children.map((groupEl) => [
            groupEl.id,
            [...groupEl.all()]
                .map((el) => el.getAttribute(Const.attributes.customFieldId))
                .filter(Boolean),
        ])
    const typed = { ...fieldOf("caption", {}), takesAnyValue: true }
    const lacksPresets = fieldOf("season", {})
    const [colour] = fields

    fields = [typed, colour, lacksPresets]
    await openTab("folderId=trips")
    assert.deepEqual(groups(), [
        ["discoverFields", ["colour", "season"]],
        ["tagFields", ["caption"]],
    ])

    fields = [typed]
    openFieldList()
    await turn()
    assert.deepEqual(groups(), [["tagFields", ["caption"]]])

    fields = [colour]
    openFieldList()
    await turn()
    assert.deepEqual(groups(), [["discoverFields", ["colour"]]])
})

test("Clicks on values add up while a search is out, and only a value whose results landed is pressed and kept", async () => {
    await openTab("folderId=trips")

    click("colour:red")
    click("printed:true")
    assert.deepEqual(searches.map(pickedIn), [
        "colour:red",
        "colour:red,printed:true",
    ])
    assert.equal(new URLSearchParams(searches[1]).get("folderId"), "trips")
    assert.deepEqual(valuesThatAre("aria-pressed"), [])

    land(searches[1])
    assert.deepEqual(valuesThatAre("aria-pressed"), [
        "colour:red",
        "printed:true",
    ])

    click("colour:red")
    land(searches[2])
    assert.equal(pickedIn(searches[2]), "printed:true")
    assert.deepEqual(valuesThatAre("aria-pressed"), ["printed:true"])

    click("colour:blue")
    contentEl.classList.remove("htmx-request")
    click("colour:red")
    assert.equal(pickedIn(searches[4]), "printed:true,colour:red")
})

test("A value counted at 0 is dimmed and searches nothing, unless it is picked", async () => {
    await openTab("fieldValues=colour:gold")
    assert.deepEqual(valuesThatAre("aria-disabled"), ["printed:false"])

    click("printed:false")
    assert.deepEqual(searches, [])

    click("colour:gold")
    assert.equal(pickedIn(searches[0]), null)
    land(searches[0])
    assert.deepEqual(valuesThatAre("aria-disabled"), [
        "colour:gold",
        "printed:false",
    ])

    // A count refresh patches the rows that are there
    const goldEl = valueEl("colour:gold")
    fields = [
        fieldOf("colour", { red: 0, blue: 2, gold: 1 }),
        fieldOf("printed", { true: null, false: null }),
    ]
    refreshFieldCounts()
    await turn()
    assert.equal(valueEl("colour:gold"), goldEl)
    assert.deepEqual(valuesThatAre("aria-disabled"), ["colour:red"])
})

test("A click past the limit on picked values warns and searches nothing", async () => {
    const most = Const.search.maxFieldValues
    const picks = Array.from({ length: most }, (_, i) => `field${i}:value`)
    await openTab(`fieldValues=${picks}`)

    click("colour:red")
    assert.deepEqual(searches, [])
    assert.deepEqual(messages, ["warning"])
})

test("A click on a value asks before it clears the selection, and searches only once the user agrees", async () => {
    const asked = []
    const note = ({ detail }) => asked.push(detail)
    document.body.addEventListener(Const.events.leaveSelectionRequested, note)
    Alpine.store(Const.state.selectedAssets, { isEmpty: false })
    try {
        await openTab("folderId=trips")

        click("colour:red")
        asked[0].stay()
        assert.deepEqual(searches, [])

        click("colour:blue")
        asked[1].leave()
        assert.deepEqual(searches.map(pickedIn), ["colour:blue"])
    } finally {
        Alpine.store(Const.state.selectedAssets, { isEmpty: true })
        document.body.removeEventListener(
            Const.events.leaveSelectionRequested,
            note,
        )
    }
})

const FIRST = "view=repository&folderId=trips"

test("Counts are read for each search that lands, and not for a new order, grouping, layout or page size", async () => {
    await openTab("folderId=trips&sort=filename0")
    assert.deepEqual(counted, [FIRST])
    assert.deepEqual(countsShown(), ["(3)", "(2)", ""])

    land(`${FIRST}&sort=dateTaken1&groupBy=dateTaken&groupDirection=asc&rpp=50`)
    land(`${FIRST}&layout=map&bbox=1,2,3,4`)
    await turn()
    assert.deepEqual(counted, [FIRST])

    fields = [fieldOf("colour", { red: 3, blue: 2, gold: 1 }), fields[1]]
    land(`${FIRST}&fieldValues=colour%3Ared`)
    await turn()
    assert.deepEqual(counted, [FIRST, `${FIRST}&fieldValues=colour%3Ared`])
    assert.deepEqual(countsShown(), ["(3)", "(2)", "(1)"])

    // The same search counts anew once the values of its assets change
    refreshFieldCounts()
    await turn()
    assert.equal(counted.length, 3)
    assert.equal(counted[2], counted[1])
})

test("One read is out at a time, and only the answer for the search on show gives counts", async () => {
    await openTab("folderId=trips")
    heldReads = []

    for (const folder of ["first", "second", "third"]) {
        land(`view=repository&folderId=${folder}`)
    }
    assert.deepEqual(counted.slice(1), ["view=repository&folderId=first"])

    heldReads[0].answer([fieldOf("colour", { red: 9, blue: 9, gold: 9 })])
    await turn()
    assert.deepEqual(countsShown(), ["(3)", "(2)", ""])
    assert.deepEqual(counted.slice(2), ["view=repository&folderId=third"])

    // Values change while their counts are read
    refreshFieldCounts()
    heldReads[1].answer([fieldOf("colour", { red: 8, blue: 8, gold: 8 })])
    await turn()
    assert.deepEqual(countsShown(), ["(3)", "(2)", ""])

    fields = [fieldOf("colour", { red: 1, blue: 0, gold: 0 })]
    heldReads[2].answer(fields)
    await turn()
    assert.deepEqual(countsShown(), ["(1)", "", ""])
    assert.equal(counted.length, 4)
})

test("The first results do not ask twice, while running the same search again or reopening the tab reads the counts again", async () => {
    heldReads = []
    openPage("folderId=trips")
    isTabOpen = true
    openFieldList()
    land(FIRST)
    heldReads[0].answer(fields)
    await turn()
    assert.deepEqual(counted, [FIRST])

    land(FIRST)
    assert.deepEqual(counted, [FIRST, FIRST])
    heldReads[1].answer([fieldOf("colour", { red: 3, blue: 2, gold: 1 })])
    await turn()
    assert.deepEqual(countsShown(), ["(3)", "(2)", "(1)"])

    isTabOpen = false
    land("view=repository&folderId=other")
    land(FIRST)
    land(FIRST)
    refreshFieldCounts()
    assert.equal(counted.length, 2)

    isTabOpen = true
    openFieldList()
    assert.deepEqual(countsShown(), ["(3)", "(2)", "(1)"])
    assert.deepEqual(counted, [FIRST, FIRST, FIRST])
    heldReads[2].answer(fields)
    await turn()
    assert.deepEqual(countsShown(), ["(3)", "(2)", ""])
})

test("A change of People or of a name reads the counts again only where the results on show can follow it", async () => {
    const { peopleChanged, folderRenamed } = Const.events
    const cases = [
        ["folderId=trips", peopleChanged, {}, 0],
        ["personId=ann", peopleChanged, {}, 1],
        ["personId=ann", peopleChanged, { countsOnly: true }, 0],
        ["folderId=trips", folderRenamed, {}, 0],
        ["q=beach", folderRenamed, {}, 1],
    ]

    for (const [query, event, detail, reads] of cases) {
        await openTab(query)
        counted.length = 0
        document.body.dispatchEvent(new CustomEvent(event, { detail }))
        await turn()
        assert.equal(counted.length, reads, `${event} over ${query}`)
    }
})

test("Old counts are cleared, and no value stays dimmed, once the new counts are slow or fail", async (t) => {
    t.mock.timers.enable({ apis: ["setTimeout"] })
    const next = () => new Promise((resolve) => setImmediate(resolve))
    openTab("folderId=trips")
    await next()
    assert.deepEqual(valuesThatAre("aria-disabled"), [
        "colour:gold",
        "printed:false",
    ])

    heldReads = []
    land("view=repository&folderId=slow")
    t.mock.timers.tick(299)
    assert.deepEqual(countsShown(), ["(3)", "(2)", ""])
    t.mock.timers.tick(1)
    assert.deepEqual(countsShown(), ["", "", ""])
    assert.deepEqual(valuesThatAre("aria-disabled"), [])

    heldReads[0].answer(fields)
    await next()
    assert.deepEqual(countsShown(), ["(3)", "(2)", ""])

    land("view=repository&folderId=broken")
    heldReads[1].fail()
    await next()
    assert.deepEqual(countsShown(), ["", "", ""])
    assert.deepEqual(valuesThatAre("aria-disabled"), [])
    assert.deepEqual(messages, ["error"])

    // Back to the search before it, whose counts are gone too
    land("view=repository&folderId=slow")
    assert.equal(heldReads.length, 3)
    heldReads[2].answer(fields)
    await next()
})

test("Counts left out by a busy server are asked for again when results next land, but those of a Describe search are not", async () => {
    fields = [fieldOf("colour", { red: null, blue: null })]

    await openTab("folderId=trips")
    land(`${FIRST}&sort=filename0`)
    await turn()
    assert.deepEqual(counted, [FIRST, FIRST])

    counted.length = 0
    await openTab("describe=a+cactus")
    land("view=repository&describe=a+cactus&sort=filename0")
    await turn()
    assert.equal(counted.length, 1)
})
