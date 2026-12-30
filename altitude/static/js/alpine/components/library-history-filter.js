export const NO_FILTER = { who: [], kind: [], from: "", to: "", name: "" }

const DAY = { dateStyle: "medium" }
const TIME = { dateStyle: "medium", timeStyle: "short" }

export function filterIn(search) {
    const params = new URLSearchParams(search)
    const all = (name) => [...new Set(params.getAll(name).filter(Boolean))]
    return {
        who: all("who"),
        kind: all("kind"),
        from: params.get("from") ?? "",
        to: params.get("to") ?? "",
        name: params.get("name") ?? "",
    }
}

export function queryOf({ who, kind, from, to, name }) {
    const params = [
        ...who.map((value) => ["who", value]),
        ...kind.map((value) => ["kind", value]),
        ["from", from],
        ["to", to],
        ["name", name.trim()],
    ]
    return new URLSearchParams(params.filter(([, value]) => value)).toString()
}

export const cleared = (filter, names) => ({
    ...filter,
    ...Object.fromEntries(names.map((name) => [name, NO_FILTER[name]])),
})

export function chipsOf(filter, { people, groups }) {
    return [
        ...people
            .filter(({ value }) => filter.who.includes(value))
            .map(({ value, label }) => ({
                key: `who ${value}`,
                label,
                without: { ...filter, who: without(filter.who, [value]) },
            })),
        ...groups.flatMap((group) => kindChipsOf(filter, group)),
        ...(filter.from || filter.to
            ? [
                  {
                      key: "when",
                      label: rangeLabel(filter),
                      without: { ...filter, from: "", to: "" },
                  },
              ]
            : []),
        ...(filter.name.trim()
            ? [
                  {
                      key: "name",
                      label: `“${filter.name.trim()}”`,
                      without: { ...filter, name: "" },
                  },
              ]
            : []),
    ]
}

function kindChipsOf(filter, { label, kinds }) {
    const picked = kinds.filter(({ value }) => filter.kind.includes(value))
    const chips =
        picked.length > 1 && picked.length === kinds.length
            ? [{ label, values: picked.map(({ value }) => value) }]
            : picked.map((kind) => ({
                  label: kind.label,
                  values: [kind.value],
              }))
    return chips.map((chip) => ({
        key: `kind ${chip.values.join(" ")}`,
        label: chip.label,
        without: { ...filter, kind: without(filter.kind, chip.values) },
    }))
}

export const without = (values, removed) =>
    values.filter((value) => !removed.includes(value))

const dayStart = (at, days = 0) =>
    new Date(at.getFullYear(), at.getMonth(), at.getDate() + days)

const minuteStart = (at, minutes) =>
    new Date(Math.floor(at.getTime() / 60_000 + minutes) * 60_000)

const RANGES = {
    hour: (now) => [minuteStart(now, -60), minuteStart(now, 1)],
    today: (now) => [dayStart(now), dayStart(now, 1)],
    yesterday: (now) => [dayStart(now, -1), dayStart(now)],
    week: (now) => [dayStart(now, -6), dayStart(now, 1)],
    month: (now) => [dayStart(now, -29), dayStart(now, 1)],
}

export function quickRange(name, now) {
    const [from, to] = RANGES[name]?.(now) ?? []
    return { from: from?.toISOString() ?? "", to: to?.toISOString() ?? "" }
}

export function spanAround(instant) {
    const at = new Date(instant)
    return {
        from: minuteStart(at, -30).toISOString(),
        to: minuteStart(at, 31).toISOString(),
    }
}

export function rangeLabel({ from, to }) {
    const [start, end] = [from, to].map((at) => at && new Date(at))
    if (!start && !end) {
        return "Any time"
    }
    if (!end) {
        return `From ${format(TIME).format(start)}`
    }
    if (!start) {
        return `Until ${format(TIME).format(end)}`
    }
    return isDayStart(start) && isDayStart(end)
        ? format(DAY).formatRange(start, new Date(end.getTime() - 1))
        : format(TIME).formatRange(start, end)
}

const format = (style) => new Intl.DateTimeFormat(undefined, style)

const isDayStart = (at) => dayStart(at).getTime() === at.getTime()

export function fieldText(instant) {
    if (!instant) {
        return ""
    }
    const at = new Date(instant)
    const two = (number) => String(number).padStart(2, "0")
    const day = [
        String(at.getFullYear()).padStart(4, "0"),
        two(at.getMonth() + 1),
        two(at.getDate()),
    ].join("-")
    return `${day}T${two(at.getHours())}:${two(at.getMinutes())}`
}

export function instantOf(text) {
    return text && new Date(text).toISOString()
}
