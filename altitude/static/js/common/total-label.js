export function totalLabel(count, isCapped) {
    return isCapped ? `${count}+` : `${count}`
}
