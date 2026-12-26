import { closeOpenContextMenu } from "../alpine/components/context-menu.js"
import { Const } from "../constants.js"

export class Folder {
    static find(id) {
        const element = id ? document.getElementById(`folder-${id}`) : null

        return element ? new Folder(element) : null
    }

    constructor(element) {
        this.element = element
        this.id = element.dataset.folderId
        this.iconEl = htmx.find("#folder-icon-" + this.id)
        this.childrenEl = htmx.find("#children-" + this.id)
        this.expandCtrlEl = htmx.find("#expand-folder-children-" + this.id)
        this.isRoot = element.dataset.isRoot === "true"
    }

    folderNameEl() {
        return htmx.find("#folderName-" + this.id)
    }

    isExpanded() {
        return this.element.getAttribute(Const.attributes.expanded) === "true"
    }

    name() {
        return this.folderNameEl().innerText
    }

    numOfChildren() {
        return parseInt(
            this.element.getAttribute(Const.attributes.numOfChildren),
        )
    }

    isEmpty() {
        return this.element.getAttribute(Const.attributes.numOfAssets) === "0"
    }

    isBranch() {
        return !this.isRoot && this.numOfChildren() > 0
    }

    parent() {
        return Folder.find(this.element.dataset.parentFolderId)
    }

    expand() {
        if (!this.isBranch()) {
            return
        }

        this._setExpanded(true)
        console.debug(`Expanded folder ${this.name()}`)
    }

    expandAll() {
        if (!this.isBranch()) {
            return
        }

        const descendants = this._descendantBranches()
        this._setExpanded(true)
        descendants.forEach((branch) => branch._setExpanded(true))
        console.debug(
            `Expanded folder ${this.name()} with ${descendants.length} descendant branch(es)`,
        )
    }

    collapse() {
        if (!this.isBranch()) {
            return
        }

        closeOpenContextMenu({
            reason: `ancestor ${this.name()} collapsed`,
            within: this.childrenEl,
        })

        const focusWasInside = this.childrenEl.contains(document.activeElement)

        const descendants = this._descendantBranches()
        descendants.forEach((branch) => branch._setExpanded(false))
        this._setExpanded(false)

        if (focusWasInside) {
            this.expandCtrlEl?.focus()
        }

        console.debug(
            `Collapsed folder ${this.name()}, resetting ${descendants.length} descendant branch(es)`,
        )
    }

    path() {
        return [...(this.parent()?.path() ?? []), this.id]
    }

    _descendantBranches() {
        return Array.from(
            this.childrenEl.querySelectorAll(
                `.folder[${Const.attributes.folderId}]`,
            ),
        )
            .map((el) => new Folder(el))
            .filter((folder) => folder.isBranch())
    }

    _setExpanded(expanded) {
        if (expanded) {
            this.element.setAttribute(Const.attributes.expanded, "true")
        } else {
            this.element.removeAttribute(Const.attributes.expanded)
        }

        this.childrenEl.style.display = expanded ? "" : "none"
        this.iconEl.classList.toggle("fa-folder-minus", expanded)
        this.iconEl.classList.toggle("fa-folder-plus", !expanded)
        this.expandCtrlEl?.setAttribute("aria-expanded", String(expanded))
    }
}
