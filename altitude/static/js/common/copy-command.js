export async function copyCommand(element) {
    getSelection().selectAllChildren(element)
    try {
        // Browsers have no `navigator.clipboard` over plain HTTP, but for
        // localhost
        if (navigator.clipboard) {
            await navigator.clipboard.writeText(element.textContent)
        } else if (!document.execCommand("copy")) {
            throw new Error("The browser refused the copy command")
        }
        return true
    } catch (error) {
        console.error("The command could not be copied", error)
        return false
    }
}
