const DAY = { dateStyle: "full" }

export function daysOf(entries, now, shownDay) {
    const days = []
    for (const entry of entries) {
        const at = new Date(entry.at)
        const day = at.toDateString()
        if (days.at(-1)?.day !== day) {
            const title = day === shownDay ? null : titleOf(at, now)
            days.push({ day, title, ofDay: [] })
        }
        days.at(-1).ofDay.push(entry)
    }
    return days
}

function titleOf(at, now) {
    const title = new Intl.DateTimeFormat(undefined, DAY).format(at)
    const yesterday = new Date(now)
    yesterday.setDate(now.getDate() - 1)
    if (at.toDateString() === now.toDateString()) {
        return `Today · ${title}`
    }
    return at.toDateString() === yesterday.toDateString()
        ? `Yesterday · ${title}`
        : title
}
