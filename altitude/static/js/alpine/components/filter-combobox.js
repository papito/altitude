import { Const } from "../../constants.js"
import { showErrorSnackBar } from "../../common/snackbar.js"
import { http } from "../../http/client.js"

const LOAD_DELAY_MS = 150

const MORE_PLACEHOLDER = "add…"

const NO_MATCH = "No matches"
const NOTHING_TO_CHOOSE = "No options available."

const OPTION = '[role="option"]'
const CHIP = `[${Const.attributes.optionId}]`

const WORD = /\p{L}[\p{L}\p{M}]*|\p{Nd}+/gu

const HUMP = /(?<=\p{Ll}\p{M}*)(?=\p{Lu})/gu

function fold(text) {
    return text
        .normalize("NFD")
        .replace(/\p{M}+/gu, "")
        .toLowerCase()
}

function typedWords(text) {
    return fold(text).match(WORD) ?? []
}

function matchedLength(word, typed) {
    for (let length = 1; length <= word.length; length++) {
        const start = fold(word.slice(0, length))

        if (start.length >= typed.length) {
            if (start !== typed) {
                return 0
            }

            const marks = word.slice(length).match(/^\p{M}+/u)
            return length + (marks ? marks[0].length : 0)
        }
    }

    return 0
}

function matchedRanges(text, words) {
    if (words.length === 0) {
        return []
    }

    const ranges = []

    for (const word of text.matchAll(WORD)) {
        const starts = [0, ...[...word[0].matchAll(HUMP)].map((m) => m.index)]

        for (const start of starts) {
            const rest = word[0].slice(start)
            const length = Math.max(
                ...words.map((typed) => matchedLength(rest, typed)),
            )

            if (length > 0) {
                const offset = word.index + start
                ranges.push([offset, offset + length])
                break
            }
        }
    }

    return ranges
}

function markMatches(el, words) {
    const walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT)
    const textNodes = []
    while (walker.nextNode()) {
        textNodes.push(walker.currentNode)
    }

    textNodes.forEach((node) => {
        const text = node.data
        const ranges = matchedRanges(text, words)
        if (ranges.length === 0) {
            return
        }

        const parts = []
        let position = 0
        ranges.forEach(([start, end]) => {
            const mark = document.createElement("mark")
            mark.textContent = text.slice(start, end)
            parts.push(text.slice(position, start), mark)
            position = end
        })
        node.replaceWith(...parts, text.slice(position))
    })
}

export function carriedBy(el) {
    return {
        id: el.getAttribute(Const.attributes.optionId),
        label: el.getAttribute(Const.attributes.optionLabel),
    }
}

function countOf(options) {
    return options.length === 1 ? "1 option" : `${options.length} options`
}

export function filterCombobox() {
    let loadToken = 0
    let loadTimer = null
    let isLoading = false

    return {
        expanded: false,
        chosen: [],
        activeOptionId: null,
        status: "",
        emptyPlaceholder: "",

        init() {
            this.emptyPlaceholder = this.$refs.input.placeholder
            this.chosen = this.chipEls().map((chipEl) => carriedBy(chipEl).id)
        },

        destroy() {
            this.dropLoad()
        },

        get optionsUrl() {
            return this.$root.getAttribute(Const.attributes.optionsUrl)
        },

        optionsParams() {
            const names =
                this.$root.getAttribute(Const.attributes.optionsParams) ?? ""
            const formEl = this.$root.closest("form")

            return Object.fromEntries(
                names
                    .split(" ")
                    .map((name) => [name, formEl?.elements[name]?.value])
                    .filter(([, value]) => value),
            )
        },

        get multiple() {
            return this.$root.hasAttribute(Const.attributes.multiple)
        },

        get submitsPicks() {
            return this.$root.hasAttribute(Const.attributes.submitsPicks)
        },

        get takesText() {
            return this.$root.hasAttribute(Const.attributes.takesText)
        },

        get isFull() {
            const max = Number(
                this.$root.getAttribute(Const.attributes.maxChosen),
            )
            return this.multiple && max > 0 && this.chosen.length >= max
        },

        get placeholder() {
            if (this.chosen.length === 0) {
                return this.emptyPlaceholder
            }

            return this.multiple && !this.isFull ? MORE_PLACEHOLDER : ""
        },

        get hasSeveral() {
            return this.chosen.length > 1
        },

        query() {
            return this.$refs.input.value.trim()
        },

        chipEls() {
            return [...(this.$refs.chips?.querySelectorAll(CHIP) ?? [])]
        },

        optionEls() {
            return [...this.$refs.listbox.querySelectorAll(OPTION)]
        },

        activeOptionEl() {
            return this.$refs.listbox.querySelector('[aria-selected="true"]')
        },

        loadOptions({
            whenTypingPauses = false,
            activate = null,
            pick = false,
            announce = true,
        } = {}) {
            this.dropLoad()
            const token = loadToken

            if (this.isFull) {
                this.showOptions("", { activate, announce })
                return
            }

            const load = async () => {
                try {
                    const response = await http.get(this.optionsUrl, {
                        params: { ...this.optionsParams(), q: this.query() },
                    })
                    if (token === loadToken) {
                        isLoading = false
                        this.showOptions(response.data, {
                            activate,
                            pick,
                            announce,
                        })
                    }
                } catch (error) {
                    if (token !== loadToken) {
                        return
                    }

                    isLoading = false
                    console.error(
                        `Error loading the options of ${this.optionsUrl}`,
                        error,
                    )
                    showErrorSnackBar("Could not load the options")
                }
            }

            isLoading = true
            if (whenTypingPauses) {
                loadTimer = setTimeout(load, LOAD_DELAY_MS)
            } else {
                load()
            }
        },

        dropLoad() {
            clearTimeout(loadTimer)
            loadToken++
            isLoading = false
        },

        showOptions(html, { activate = null, pick = false, announce = true }) {
            const listboxEl = this.$refs.listbox
            const query = this.query()
            if (this.submitsPicks) {
                this.chosen = this.chipEls().map(
                    (chipEl) => carriedBy(chipEl).id,
                )
            }
            const words = typedWords(query)

            listboxEl.innerHTML = html
            this.optionEls().forEach((optionEl, index) => {
                if (this.chosen.includes(carriedBy(optionEl).id)) {
                    optionEl.remove()
                    return
                }

                optionEl.id = `${listboxEl.id}-${index}`
                optionEl.setAttribute("aria-selected", "false")
                markMatches(
                    optionEl.querySelector(`[${Const.attributes.optionName}]`),
                    words,
                )
            })

            const options = this.optionEls()
            if (pick && query && options.length > 0) {
                this.pick(this.likeliest(options, query))
                return
            }
            if (this.takesText && options.length === 0) {
                this.status = ""
                this.hideListbox()
                return
            }

            const noticeEl =
                options.length === 0 ? this.buildNotice(query) : null
            if (noticeEl) {
                listboxEl.append(noticeEl)
            }
            if (announce) {
                this.status = noticeEl?.textContent ?? countOf(options)
            }

            if (activate === "last") {
                this.setActive(options.at(-1))
            } else {
                this.setActive(
                    activate === "first" || (query && !this.takesText)
                        ? this.likeliest(options, query)
                        : null,
                )
            }

            this.showListbox()
        },

        likeliest(options, query) {
            const typed = this.submitsPicks
                ? options.find((optionEl) => {
                      const { id, label } = carriedBy(optionEl)
                      const name =
                          optionEl.getAttribute(
                              Const.attributes.optionOwnName,
                          ) ?? label
                      return id && fold(name) === fold(query)
                  })
                : null
            return typed ?? options[0]
        },

        buildNotice(query) {
            const noticeEl = document.createElement("li")
            noticeEl.className = "empty"
            noticeEl.setAttribute("role", "presentation")

            if (this.isFull) {
                noticeEl.textContent = this.$root.getAttribute(
                    Const.attributes.maxChosenMessage,
                )
            } else {
                noticeEl.textContent = query ? NO_MATCH : NOTHING_TO_CHOOSE
            }

            return noticeEl
        },

        setActive(optionEl) {
            this.activeOptionEl()?.setAttribute("aria-selected", "false")
            optionEl?.setAttribute("aria-selected", "true")
            this.activeOptionId = optionEl?.id ?? null
        },

        moveActive(delta) {
            const options = this.optionEls()
            if (options.length === 0) {
                return
            }

            const current = options.indexOf(this.activeOptionEl())
            const next =
                current < 0
                    ? delta > 0
                        ? 0
                        : options.length - 1
                    : (current + delta + options.length) % options.length

            this.setActive(options[next])
            options[next].scrollIntoView({ block: "nearest" })
        },

        showListbox() {
            const listboxEl = this.$refs.listbox
            if (listboxEl.isConnected && !listboxEl.matches(":popover-open")) {
                listboxEl.showPopover()
            }
            this.expanded = listboxEl.matches(":popover-open")
        },

        hideListbox() {
            this.dropLoad()

            const listboxEl = this.$refs.listbox
            if (listboxEl.matches(":popover-open")) {
                listboxEl.hidePopover()
            }
            this.expanded = false
            this.setActive(null)
        },

        onInput() {
            this.setActive(null)
            this.loadOptions({ whenTypingPauses: true })
        },

        onKeydown(event) {
            if (event.key === "ArrowDown" || event.key === "ArrowUp") {
                event.preventDefault()
                const down = event.key === "ArrowDown"

                if (this.expanded) {
                    this.moveActive(down ? 1 : -1)
                } else {
                    this.loadOptions({ activate: down ? "first" : "last" })
                }
            } else if (event.key === "Enter") {
                if (this.takesText && !this.activeOptionEl()) {
                    this.hideListbox()
                    return
                }
                event.preventDefault()

                if (isLoading) {
                    this.loadOptions({ pick: true })
                } else if (!this.expanded) {
                    this.loadOptions()
                } else if (this.activeOptionEl()) {
                    this.pick(this.activeOptionEl())
                }
            } else if (event.key === "Escape" && (this.expanded || isLoading)) {
                event.preventDefault()
                event.stopPropagation()
                this.hideListbox()
            } else if (
                event.key === "Backspace" &&
                event.target.value === "" &&
                !this.submitsPicks
            ) {
                const lastChipEl = this.chipEls().at(-1)
                if (lastChipEl) {
                    this.removeChip(lastChipEl)
                }
            }
        },

        onBoxClick(event) {
            if (event.target.closest(`${CHIP}, button`)) {
                return
            }

            this.$refs.input.focus()
            if (!this.expanded) {
                this.loadOptions()
            }
        },

        onOptionClick(event) {
            const optionEl = event.target.closest(OPTION)
            if (optionEl) {
                this.pick(optionEl)
            }
        },

        onOptionHover(event) {
            if (this.takesText) {
                return
            }
            const optionEl = event.target.closest(OPTION)
            if (optionEl && optionEl.id !== this.activeOptionId) {
                this.setActive(optionEl)
            }
        },

        onChipClick(event) {
            if (event.target.closest(`[${Const.attributes.chipRemove}]`)) {
                this.removeChip(event.target.closest(CHIP))
            }
        },

        onFocusOut(event) {
            if (!this.$root.contains(event.relatedTarget)) {
                this.hideListbox()
            }
        },

        pick(optionEl) {
            const option = carriedBy(optionEl)

            if (this.submitsPicks) {
                this.$refs.input.value = option.id
                this.hideListbox()
                this.$root.requestSubmit()
                return
            }
            if (!this.multiple) {
                this.chipEls().forEach((chipEl) => chipEl.remove())
            } else if (this.isFull) {
                return
            }

            this.$refs.chips.append(
                this.buildChip(
                    option,
                    optionEl.querySelector(`[${Const.attributes.optionCover}]`),
                ),
            )
            this.syncChosen()
            this.status = `${option.label} added`
            this.$refs.input.value = ""
            this.hideListbox()
        },

        buildChip({ id, label }, coverEl) {
            const chipEl =
                this.$refs.chipTemplate.content.firstElementChild.cloneNode(
                    true,
                )
            const removeEl = chipEl.querySelector(
                `[${Const.attributes.chipRemove}]`,
            )

            chipEl.setAttribute(Const.attributes.optionId, id)
            chipEl.setAttribute(Const.attributes.optionLabel, label)
            chipEl.querySelector(
                `[${Const.attributes.optionName}]`,
            ).textContent = label
            removeEl.setAttribute(
                "aria-label",
                `${removeEl.getAttribute("aria-label")} ${label}`,
            )
            if (coverEl) {
                chipEl.prepend(coverEl.cloneNode(true))
            }

            return chipEl
        },

        removeChip(chipEl) {
            this.status = `${carriedBy(chipEl).label} removed`
            chipEl.remove()
            this.syncChosen()
            this.$refs.input.focus()

            if (this.expanded) {
                this.loadOptions({ announce: false })
            }
        },

        clear() {
            this.chipEls().forEach((chipEl) => chipEl.remove())
            this.syncChosen()
            this.$refs.input.value = ""
            this.hideListbox()
        },

        syncChosen() {
            this.chosen = this.chipEls().map((chipEl) => carriedBy(chipEl).id)
            this.$refs.ids.value = this.chosen.join(",")
            this.$refs.ids.dispatchEvent(new Event("change", { bubbles: true }))
        },
    }
}
