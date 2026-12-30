/**
 * The history pages: the days that the entries are listed under (`js/alpine/components/library-history-days.js`), and the
 * filters (`library-history-filter.js`), with the times that a quick range stands for in the reader's zone, and what each chip
 * removes. Run by `make test-js`.
 */
import { afterEach, test } from "node:test"
import assert from "node:assert/strict"
import { daysOf } from "../../altitude/static/js/alpine/components/library-history-days.js"
import {
    chipsOf,
    fieldText,
    filterIn,
    instantOf,
    queryOf,
    quickRange,
    rangeLabel,
    spanAround,
} from "../../altitude/static/js/alpine/components/library-history-filter.js"

const readersZone = process.env.TZ

afterEach(() => {
    if (readersZone === undefined) delete process.env.TZ
    else process.env.TZ = readersZone
})

test("Entries are listed under the reader's days, and a later page goes on under the day that is on show", () => {
    const newestFirst = [
        "2026-12-30T04:59:00.123456Z",
        "2026-12-29T05:00:00Z",
        "2026-12-29T04:59:59.999999Z",
        "2026-12-28T04:00:00Z",
        "2026-12-28T03:00:00Z",
    ].map((at) => ({ at }))
    const pages = [newestFirst.slice(0, 4), newestFirst.slice(4)]
    const now = new Date("2026-12-30T04:59:30Z")
    const readIn = (zone) => {
        process.env.TZ = zone
        const first = daysOf(pages[0], now)
        return [first, daysOf(pages[1], now, first.at(-1).day)]
    }
    const sizes = (days) => days.map(({ ofDay }) => ofDay.length)

    // New York's midnight is 05:00 UTC, Tokyo's 15:00 of the day before
    const [first, second] = readIn("America/New_York")
    assert.deepEqual([sizes(first), sizes(second)], [[2, 1, 1], [1]])
    assert.deepEqual(
        first.map(({ day }) => new Date(day).getDate()),
        [29, 28, 27],
    )
    assert.equal(new Set(first.map(({ title }) => title)).size, 3)
    assert.ok(first.every(({ title }) => title))
    assert.equal(second[0].title, null)

    const [inTokyo] = readIn("Asia/Tokyo")
    assert.deepEqual(sizes(inTokyo), [1, 2, 1])

    process.env.TZ = "America/New_York"
    assert.ok(daysOf(pages[1], now)[0].title)
})

test("The time around an entry reaches half an hour each way, in whole minutes", () => {
    const { from, to } = spanAround("2026-12-30T02:30:40.123456Z")
    const [start, end] = [from, to].map((at) => new Date(at))

    assert.ok(start <= new Date("2026-12-30T02:00:40Z"))
    assert.ok(end > new Date("2026-12-30T03:00:40.124Z"))
    assert.ok(end - start <= 61 * 60 * 1000)
    for (const at of [from, to]) {
        assert.equal(instantOf(fieldText(at)), at)
    }
})

test("A quick range starts and ends with the reader's days, also where one has 23 or 25 hours or no midnight", () => {
    // New York is on -05:00, and on -04:00 from 2026-03-08 to 2026-11-01. Santiago skips the midnight of 2026-09-06
    const cases = [
        [
            "America/New_York",
            "2026-12-30T02:30:40Z",
            "today",
            "2026-12-29T05:00Z",
            "2026-12-30T05:00Z",
        ],
        [
            "America/New_York",
            "2026-12-30T02:30:40Z",
            "yesterday",
            "2026-12-28T05:00Z",
            "2026-12-29T05:00Z",
        ],
        [
            "America/New_York",
            "2026-12-30T02:30:40Z",
            "hour",
            "2026-12-30T01:30Z",
            "2026-12-30T02:31Z",
        ],
        [
            "America/New_York",
            "2026-12-30T02:30:40Z",
            "month",
            "2026-11-30T05:00Z",
            "2026-12-30T05:00Z",
        ],
        [
            "America/New_York",
            "2026-03-08T16:00:00Z",
            "today",
            "2026-03-08T05:00Z",
            "2026-03-09T04:00Z",
        ],
        [
            "America/New_York",
            "2026-03-10T16:00:00Z",
            "week",
            "2026-03-04T05:00Z",
            "2026-03-11T04:00Z",
        ],
        [
            "America/New_York",
            "2026-11-02T16:00:00Z",
            "yesterday",
            "2026-11-01T04:00Z",
            "2026-11-02T05:00Z",
        ],
        [
            "America/Santiago",
            "2026-09-06T16:00:00Z",
            "today",
            "2026-09-06T04:00Z",
            "2026-09-07T03:00Z",
        ],
    ]

    for (const [zone, now, name, from, to] of cases) {
        process.env.TZ = zone
        const range = quickRange(name, new Date(now))
        assert.deepEqual(
            [range.from, range.to],
            [from, to].map((at) => new Date(at).toISOString()),
            `${name} at ${now} in ${zone}`,
        )
    }
    assert.deepEqual(quickRange("any", new Date()), { from: "", to: "" })
})

test("A time in the address is shown in the reader's zone, whole days as days, and a field gives the time it shows", () => {
    process.env.TZ = "America/New_York"
    const day = {
        from: "2026-03-08T05:00:00.000Z",
        to: "2026-03-09T04:00:00.000Z",
    }

    assert.equal(
        rangeLabel(day),
        new Intl.DateTimeFormat(undefined, { dateStyle: "medium" }).format(
            new Date("2026-03-08T16:00Z"),
        ),
    )
    assert.notEqual(
        rangeLabel({ ...day, to: "2026-03-09T04:01:00.000Z" }),
        rangeLabel(day),
    )
    for (const instant of Object.values(day)) {
        assert.equal(instantOf(fieldText(instant)), instant)
    }
    assert.equal(fieldText(day.to), "2026-03-09T00:00")
})

test("Each active filter has one chip, which removes that filter alone", () => {
    const options = {
        people: ["ana", "ben", "scan"].map((value) => ({
            value,
            label: value,
        })),
        groups: [
            {
                label: "Assets",
                kinds: ["moved", "trashed"].map((value) => ({
                    value,
                    label: value,
                })),
            },
            {
                label: "Folders",
                kinds: ["folders", "folder_deletions"].map((value) => ({
                    value,
                    label: value,
                })),
            },
            { label: "Undo", kinds: [{ value: "undos", label: "Undo" }] },
        ],
    }
    const query =
        "who=scan&who=ana&kind=moved&kind=undos&kind=trashed&kind=folders" +
        "&from=2026-03-08T05%3A00%3A00.000Z&to=2026-03-09T04%3A00%3A00.000Z&name=Best+of+%2726"
    const removals = [
        ["who=ana"],
        ["who=scan"],
        ["kind=moved", "kind=trashed"],
        ["kind=folders"],
        ["kind=undos"],
        [
            "from=2026-03-08T05%3A00%3A00.000Z",
            "to=2026-03-09T04%3A00%3A00.000Z",
        ],
        ["name=Best+of+%2726"],
    ]

    const filter = filterIn(`?${query}`)
    assert.equal(queryOf(filter), query)
    assert.deepEqual(
        chipsOf(filter, options).map((chip) => queryOf(chip.without)),
        removals.map((removed) =>
            query
                .split("&")
                .filter((param) => !removed.includes(param))
                .join("&"),
        ),
    )
    assert.deepEqual(
        chipsOf(filterIn("?who=&kind=&from=&to=&name=+"), options),
        [],
    )
})
