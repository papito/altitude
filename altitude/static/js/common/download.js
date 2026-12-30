export function downloadFile(url) {
    const linkEl = document.createElement("a")
    linkEl.href = url
    linkEl.download = ""
    linkEl.click()
}
