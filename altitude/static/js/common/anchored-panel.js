export function placeAnchoredPanel(panel, anchor, { center = false } = {}) {
    const gap = parseFloat(
        getComputedStyle(panel).getPropertyValue("--viewport-gap"),
    )
    const trigger = anchor.getBoundingClientRect()
    const viewportWidth = document.documentElement.clientWidth
    const viewportHeight = document.documentElement.clientHeight

    // The browser does not display a popover before it opens, and an element
    // that is not displayed measures 0
    const display = panel.style.display
    panel.style.display = "grid"
    panel.style.maxHeight = ""
    panel.style.maxWidth = `${Math.max(0, viewportWidth - 2 * gap)}px`

    const below = Math.min(viewportHeight - gap, Math.max(gap, trigger.bottom))
    const above = Math.min(viewportHeight - gap, Math.max(gap, trigger.top))
    const spaceBelow = Math.max(0, viewportHeight - below - gap)
    const spaceAbove = Math.max(0, above - gap)
    const { height } = panel.getBoundingClientRect()

    let top
    if (height <= spaceBelow) {
        top = below
    } else if (height <= spaceAbove) {
        top = above - height
    } else if (spaceBelow >= spaceAbove) {
        panel.style.maxHeight = `${spaceBelow}px`
        top = below
    } else {
        panel.style.maxHeight = `${spaceAbove}px`
        top = gap
    }

    // Measured again: a scrollbar that the height cap adds can change the width
    const { width } = panel.getBoundingClientRect()
    const alignedLeft = center
        ? trigger.left + (trigger.width - width) / 2
        : trigger.left
    panel.style.top = `${top}px`
    panel.style.left = `${Math.max(gap, Math.min(alignedLeft, viewportWidth - gap - width))}px`
    panel.style.display = display
}
