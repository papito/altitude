const idsOf = ({ copies }) => copies.map(({ id }) => id)

const keyOf = (set) => idsOf(set).sort().join(" ")

const matchesOfKept = ({ copies, keepId }) =>
    copies.find(({ id }) => id === keepId).matches

export const suggested = (set) => ({ ...set, keepId: set.copies[0].id })

export function choiceOf(set) {
    const matches = matchesOfKept(set)
    return {
        keepId: set.keepId,
        trashIds: idsOf(set).filter((id) => matches.includes(id)),
    }
}

export function stayingIn(set) {
    const matches = matchesOfKept(set)
    return idsOf(set).filter((id) => id !== set.keepId && !matches.includes(id))
}

export function landed(shown, incoming, { isWhole }) {
    const incomingIds = new Set(incoming.flatMap(idsOf))
    const staying = isWhole
        ? []
        : shown.filter((set) => !idsOf(set).some((id) => incomingIds.has(id)))
    const formerOf = new Map(shown.map((set) => [keyOf(set), set]))

    return [
        ...staying,
        ...incoming.map((set) => {
            const former = formerOf.get(keyOf(set))
            if (!former) {
                return set
            }
            const { html, keepId, isSelected } = former
            return html === set.html ? former : { ...set, keepId, isSelected }
        }),
    ]
}

const counted = (number, one, several) =>
    `${number} ${number === 1 ? one : several}`

export function selectionLabel(number, maxSets) {
    if (number === 0) {
        return "Select sets by their checkbox, Shift+click or Shift+drag to act on several at once"
    }
    const selected = `${counted(number, "set", "sets")} selected`
    return number > maxSets
        ? `${selected}. Select ${maxSets} or fewer to act on them.`
        : selected
}

export const shownMoreMessage = (number) =>
    `${counted(number, "more set", "more sets")} shown`

export const keptMessage = ({ sets, recycled }) =>
    `Kept ${counted(sets, "photo", "photos")} and moved ${counted(recycled.length, "copy", "copies")} to Trash`

export const dismissedMessage = ({ sets }) =>
    `${counted(sets, "set", "sets")} marked as not duplicates`
