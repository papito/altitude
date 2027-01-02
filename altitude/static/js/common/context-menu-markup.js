import { ModalHost } from "./modal.js"

export function buildNoMenuCell() {
    const cellEl = document.createElement("span")
    cellEl.className = "no-menu"
    return cellEl
}

export function buildContextMenuCtrl({
    triggerId,
    panelId,
    ariaLabel,
    entityAttr,
    entityId,
    actions,
}) {
    const menuCtrlEl = _buildComponentRoot("menu-ctrl")

    const btnEl = _buildTrigger({ id: triggerId, panelId })
    btnEl.className = "menu-trigger"
    btnEl.setAttribute(entityAttr, entityId)
    btnEl.setAttribute("aria-label", ariaLabel)
    btnEl.textContent = "⋯"

    const panelEl = _buildPanel({ panelId })
    panelEl.setAttribute(entityAttr, entityId)

    const actionsEl = document.createElement("div")
    actionsEl.className = "actions"
    actions.forEach((action) => {
        const {
            label,
            url,
            vals,
            liveVals,
            host = ModalHost.popover,
            run,
            isDisabled,
            separator,
        } = action
        if (separator) {
            actionsEl.appendChild(document.createElement("hr"))
            return
        }

        const actionEl = document.createElement("button")
        actionEl.type = "button"
        if (run) {
            actionEl.addEventListener("click", run)
        } else {
            _requestDialogIntoHostOnClick(actionEl, {
                url,
                vals,
                liveVals,
                host,
                triggerId,
            })
        }
        if (isDisabled) {
            panelEl.addEventListener("beforetoggle", (event) => {
                if (event.newState === "open") {
                    actionEl.disabled = isDisabled()
                }
            })
        }
        actionEl.textContent = label
        actionsEl.appendChild(actionEl)
    })
    panelEl.appendChild(actionsEl)

    menuCtrlEl.appendChild(btnEl)
    menuCtrlEl.appendChild(panelEl)
    return menuCtrlEl
}

export function buildModalTriggerCtrl({
    triggerId,
    label,
    iconClass,
    url,
    vals = {},
    liveVals,
    buttonClass,
    host = ModalHost.popover,
}) {
    const btnEl = _buildLabeledButton({
        triggerId,
        label,
        iconClass,
        buttonClass,
    })
    _requestDialogIntoHostOnClick(btnEl, {
        url,
        vals,
        liveVals,
        host,
        triggerId,
    })
    return btnEl
}

export function buildDialogTriggerCtrl({
    triggerId,
    panelId,
    dialogId,
    label,
    iconClass,
    url,
    vals = {},
    buttonClass,
}) {
    const rootEl = _buildComponentRoot("dialog-trigger-ctrl")
    rootEl.dataset.menuAlign = "center"

    const btnEl = _buildLabeledButton({
        triggerId,
        label,
        iconClass,
        buttonClass,
    })
    btnEl.title = label
    btnEl.setAttribute("popovertarget", panelId)
    btnEl.setAttribute("x-ref", "trigger")
    _requestDialogOnClick(btnEl, { url, target: `#${dialogId}`, vals })

    rootEl.setAttribute("x-on:htmx:before:request", "handleBeforeRequest")
    rootEl.setAttribute("x-on:htmx:after:request", "handleAfterRequest")
    rootEl.setAttribute("x-on:htmx:after:settle", "handleAfterSettle")

    const panelEl = _buildPanel({ panelId })
    panelEl.classList.add("dialog-only")

    const dialogEl = document.createElement("div")
    dialogEl.className = "dialog"
    dialogEl.id = dialogId
    dialogEl.setAttribute("x-ref", "dialog")
    dialogEl.hidden = true
    panelEl.appendChild(dialogEl)

    rootEl.appendChild(btnEl)
    rootEl.appendChild(panelEl)
    return rootEl
}

export function buildChoiceMenuCtrl(hostEl) {
    const hostId = hostEl.id
    const baseId = hostId.endsWith("Host") ? hostId.slice(0, -4) : hostId
    const triggerId = `${baseId}Btn`
    const panelId = baseId
    const name = hostEl.dataset.choiceMenu
    const itemEls = Array.from(hostEl.children)
    const separatorEl = itemEls.find((itemEl) => itemEl.matches("hr"))
    const optionEls = separatorEl
        ? itemEls.slice(0, itemEls.indexOf(separatorEl))
        : itemEls
    const actionEls = separatorEl
        ? itemEls.slice(itemEls.indexOf(separatorEl) + 1)
        : []
    const checkedEl = optionEls.find(
        (optionEl) => optionEl.getAttribute("aria-checked") === "true",
    )

    const rootEl = _buildComponentRoot("choice-menu-ctrl")
    rootEl.dataset.menuAlign = "center"
    rootEl.dataset.menuKind = "choice"
    rootEl.toggleAttribute(
        "data-menu-stay-open",
        "choiceMenuStayOpen" in hostEl.dataset,
    )

    const btnEl = _buildTrigger({ id: triggerId, panelId })
    btnEl.className =
        hostEl.dataset.choiceMenuTriggerClass ?? "action-button small"
    btnEl.setAttribute("aria-haspopup", "menu")
    btnEl.disabled = "choiceMenuDisabled" in hostEl.dataset

    if ("choiceMenuCompact" in hostEl.dataset) {
        btnEl.classList.add("compact")
        const shownEl = checkedEl ?? optionEls[0]
        const label = `${name}: ${shownEl?.textContent.trim() ?? ""}`
        btnEl.setAttribute("aria-label", label)
        btnEl.title = label
        const glyphEl = shownEl?.querySelector(".glyph")
        if (hostEl.dataset.choiceMenuIcon) {
            btnEl.append(_buildIcon(hostEl))
        } else if (glyphEl) {
            btnEl.append(glyphEl.cloneNode(true))
        }
    } else if ("choiceMenuChoiceOnly" in hostEl.dataset) {
        const label = `${name}: ${checkedEl?.title || checkedEl?.textContent.trim() || ""}`
        btnEl.setAttribute("aria-label", label)
        btnEl.title = label
        if (hostEl.dataset.choiceMenuIcon) {
            btnEl.append(_buildIcon(hostEl))
        }
        btnEl.append(_buildChoice(checkedEl), _buildCaret())
    } else if ("choiceMenuNavEntry" in hostEl.dataset) {
        btnEl.title = name
        btnEl.append(_buildIcon(hostEl), _buildName(name, "label"))
        const markEl = hostEl.querySelector("[data-app-attention]")
        if (markEl) {
            btnEl.append(markEl.cloneNode())
        }
        if (checkedEl) {
            btnEl.append(_buildChoice(checkedEl))
        }
        btnEl.append(_buildCaret())
    } else {
        btnEl.title = `${name}: ${checkedEl?.textContent.trim() ?? ""}`
        btnEl.append(
            _buildIcon(hostEl),
            _buildName(name, "choice-name"),
            _buildChoice(checkedEl),
            _buildCaret(),
        )
    }

    const panelEl = _buildPanel({ panelId })
    panelEl.setAttribute("role", "menu")
    panelEl.setAttribute("aria-labelledby", triggerId)
    panelEl.setAttribute("x-on:click", "handleActionClick")

    const actionsEl = document.createElement("div")
    actionsEl.className = "actions"
    optionEls.forEach((optionEl) => {
        optionEl.setAttribute("role", "menuitemradio")
        if (optionEl !== checkedEl) {
            optionEl.setAttribute("aria-checked", "false")
        }
        actionsEl.appendChild(optionEl)
    })
    if (separatorEl) {
        actionsEl.appendChild(separatorEl)
    }
    actionEls.forEach((actionEl) => {
        actionEl.setAttribute("role", "menuitem")
        actionEl.dataset.appDialogAnchor = triggerId
        actionsEl.appendChild(actionEl)
    })
    panelEl.appendChild(actionsEl)

    rootEl.append(btnEl, panelEl)
    hostEl.replaceChildren(rootEl)
    return rootEl
}

function _buildIcon(hostEl) {
    const iconEl = document.createElement("i")
    iconEl.className = hostEl.dataset.choiceMenuIcon
    iconEl.setAttribute("aria-hidden", "true")
    return iconEl
}

function _buildName(name, className) {
    const nameEl = document.createElement("span")
    nameEl.className = className
    nameEl.textContent = name
    return nameEl
}

function _buildChoice(checkedEl) {
    const choiceEl = document.createElement("span")
    choiceEl.className = "choice"
    const pillEl = checkedEl?.querySelector("[data-scope]")
    if (pillEl) {
        choiceEl.append(
            pillEl.cloneNode(true),
            ` ${pillEl.nextSibling.textContent.trim()}`,
        )
    } else {
        choiceEl.textContent = checkedEl?.textContent.trim() ?? ""
    }
    return choiceEl
}

function _buildCaret() {
    const caretEl = document.createElement("i")
    caretEl.className = "fas fa-caret-down menu-caret"
    caretEl.setAttribute("aria-hidden", "true")
    return caretEl
}

function _buildLabeledButton({ triggerId, label, iconClass, buttonClass }) {
    const btnEl = _buildButton(triggerId)
    btnEl.className = buttonClass

    const iconEl = document.createElement("i")
    iconEl.className = iconClass
    iconEl.setAttribute("aria-hidden", "true")
    const labelEl = document.createElement("span")
    labelEl.textContent = label
    btnEl.appendChild(iconEl)
    btnEl.appendChild(labelEl)
    return btnEl
}

function _buildComponentRoot(className) {
    const rootEl = document.createElement("div")
    rootEl.className = className
    rootEl.setAttribute("x-data", "contextMenu")
    rootEl.setAttribute("x-on:focusout", "handleFocusOut")
    return rootEl
}

function _buildTrigger({ id, panelId }) {
    const btnEl = _buildButton(id)
    btnEl.setAttribute("popovertarget", panelId)
    btnEl.setAttribute("x-ref", "trigger")
    return btnEl
}

function _buildButton(id) {
    const btnEl = document.createElement("button")
    btnEl.type = "button"
    btnEl.id = id
    btnEl.style.anchorName = `--${id}`
    return btnEl
}

function _buildPanel({ panelId }) {
    const panelEl = document.createElement("div")
    panelEl.className = "context-menu"
    panelEl.id = panelId
    panelEl.setAttribute("popover", "auto")
    // Without it, a click on plain text in the panel moves the focus to the
    // body, which closes the panel
    panelEl.setAttribute("tabindex", "-1")
    panelEl.setAttribute("x-ref", "panel")
    panelEl.setAttribute("x-on:beforetoggle", "handleBeforeToggle")
    panelEl.setAttribute("x-on:toggle", "handleToggle")
    panelEl.setAttribute("x-on:keydown", "handleKeydown")
    return panelEl
}

function _requestDialogOnClick(el, { url, target, vals = {}, liveVals }) {
    el.setAttribute("hx-get", url)
    el.setAttribute("hx-target", target)
    el.setAttribute("hx-swap", "innerHTML")
    el.setAttribute("hx-trigger", "click")
    el.setAttribute("hx-vals", JSON.stringify(vals))
    if (liveVals) {
        el.addEventListener("htmx:config:request", (event) => {
            if (event.target !== el) return
            // htmx builds a GET's query from the body after this event
            Object.entries(liveVals()).forEach(([name, value]) =>
                event.detail.ctx.request.body.set(name, value),
            )
        })
    }
}

function _requestDialogIntoHostOnClick(
    el,
    { url, vals, liveVals, host, triggerId },
) {
    if (host === ModalHost.popover) {
        _requestPopoverDialogOnClick(el, {
            url,
            vals,
            liveVals,
            anchorId: triggerId,
        })
    } else if (host === ModalHost.general) {
        _requestDialogOnClick(el, {
            url,
            target: "#modalContent",
            vals,
            liveVals,
        })
    } else {
        throw new Error(`Unsupported dialog host for ${triggerId}: ${host}`)
    }
}

function _requestPopoverDialogOnClick(el, { url, vals, liveVals, anchorId }) {
    _requestDialogOnClick(el, {
        url,
        target: "#popoverContent",
        vals,
        liveVals,
    })
    el.dataset.appDialogAnchor = anchorId
}
