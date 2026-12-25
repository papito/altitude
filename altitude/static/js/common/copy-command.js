/** Copies the command that an element holds, and leaves it selected, so that it can still be copied by hand if this fails */
export async function copyCommand(element) {
    getSelection().selectAllChildren(element)
    try {
        // Over plain HTTP, but for localhost, a browser has no `navigator.clipboard`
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
