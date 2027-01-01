import { createUndoAction } from "../../assets/undo.js"
import { focusBack, isLastPressByPointer } from "../../common/focus.js"
import { dropRepeat } from "../../common/held-key.js"
import { reloadNav } from "../../common/navigation.js"
import { reportHttpFailure } from "../../common/request-failure.js"
import { isUnauthorized } from "../../common/session.js"
import {
    announcePolitely,
    showErrorSnackBar,
    showSuccessSnackBar,
    showWarningSnackBar,
} from "../../common/snackbar.js"
import { Const } from "../../constants.js"
import { getHttpErrorMessage, http, isRefusal } from "../../http/client.js"
import {
    BoxMode,
    bindBoxSelection,
} from "../../search-results/box-selection.js"
import { createRepeatedClickGuard } from "./curation-input.js"
import {
    choiceOf,
    dismissedMessage,
    keptMessage,
    landed,
    selectionLabel,
    shownMoreMessage,
    stayingIn,
    suggested,
} from "./duplicate-sets.js"

const SET_SELECTOR = "[data-app-duplicate-set]"
const COPY_SELECTOR = "[data-app-copy]"
const CONFLICT_STATUS = 409

export function duplicatesPage() {
    const dropsRepeatedClick = createRepeatedClickGuard()
    const htmlOf = new WeakMap()
    let page = null
    let listEl = null
    let undoAction = null
    let reading = null
    let needsFocus = false

    const setEls = () => [...listEl.querySelectorAll(SET_SELECTOR)]

    const shownSet = (el) => ({
        el,
        html: htmlOf.get(el),
        copies: [...el.querySelectorAll(COPY_SELECTOR)].map(
            ({ dataset: { appCopy, appMatches } }) => ({
                id: appCopy,
                matches: appMatches.split(" "),
            }),
        ),
        keepId: el.querySelector(`${COPY_SELECTOR}:has(:checked)`).dataset
            .appCopy,
        isSelected: pickOf(el).checked,
    })

    function paint({ el, copies, keepId, isSelected }) {
        pickOf(el).checked = isSelected
        const staying = stayingIn({ copies, keepId })
        for (const copyEl of el.querySelectorAll(COPY_SELECTOR)) {
            const id = copyEl.dataset.appCopy
            copyEl.querySelector('[type="radio"]').checked = id === keepId
            copyEl.querySelector("[data-app-stays]").hidden =
                !staying.includes(id)
        }
    }

    function adopt(el) {
        htmlOf.set(el, el.outerHTML)
        return shownSet(el)
    }

    function focusSetAt(index) {
        const els = setEls()
        const nextEl = els[Math.min(index, els.length - 1)]
        const el = nextEl ? pickOf(nextEl) : listEl.querySelector(".empty")
        const byPointer = isLastPressByPointer()
        focusBack(el, byPointer, { preventScroll: byPointer })
        needsFocus = !el
    }

    function rearrange(change) {
        const focusedEl = document.activeElement
        const focusedIndex = setEls().findIndex((el) => el.contains(focusedEl))
        change()
        if (focusedIndex >= 0 && !focusedEl.isConnected) {
            focusSetAt(focusedIndex)
        } else if (focusedIndex >= 0) {
            focusBack(focusedEl, isLastPressByPointer(), {
                preventScroll: true,
            })
        } else if (needsFocus) {
            focusSetAt(0)
        }
    }

    return {
        selectedCount: 0,
        isActing: false,

        init() {
            page = this.$root.dataset
            listEl = document.getElementById("duplicateSets")
            undoAction = createUndoAction({
                context: { getRepoId: () => page.appRepoId },
            })
            setEls().map(adopt).forEach(paint)
            bindBoxSelection({
                areaElement: listEl,
                scrollElement: this.$root,
                itemSelector: SET_SELECTOR,
                onBox: (els, mode) => this.selectBox(els, mode),
            })
        },

        get maxSets() {
            return Number(page.appMaxSets)
        },

        get selectionLabel() {
            return selectionLabel(this.selectedCount, this.maxSets)
        },

        get cannotAct() {
            return this.selectedCount === 0 || this.selectedCount > this.maxSets
        },

        recount() {
            this.selectedCount = this.selectedEls().length
        },

        selectedEls: () => setEls().filter((el) => pickOf(el).checked),

        selectBox(els, mode) {
            for (const el of setEls()) {
                const pick = pickOf(el)
                pick.checked =
                    els.includes(el) ||
                    (mode !== BoxMode.REPLACE && pick.checked)
            }
            this.recount()
        },

        onClick(event) {
            const { target, detail, shiftKey } = event
            const drops = dropsRepeatedClick({
                detail,
                onWrite: isOnWrite(target),
                onButton: true,
            })
            const setEl = target.closest(SET_SELECTOR)
            const togglesSet = shiftKey && setEl && !target.closest(".pick")
            if (!drops && !togglesSet) {
                return
            }

            event.preventDefault()
            event.stopPropagation()
            if (!drops) {
                const pick = pickOf(setEl)
                pick.checked = !pick.checked
                this.recount()
            }
        },

        onKeydown(event) {
            if (isOnWrite(event.target)) {
                dropRepeat(event)
            }
        },

        onChange({ target }) {
            paint(shownSet(target.closest(SET_SELECTOR)))
            this.recount()
        },

        keepOne(button) {
            this.keep([button.closest(SET_SELECTOR)])
        },

        dismissOne(button) {
            this.dismiss([button.closest(SET_SELECTOR)])
        },

        keepMarked() {
            this.keep(this.selectedEls())
        },

        keepLargest() {
            this.keep(this.selectedEls(), suggested)
        },

        dismissSelected() {
            this.dismiss(this.selectedEls())
        },

        keep(els, marked = (set) => set) {
            return this.act("accept", els, {
                sets: els.map((el) => choiceOf(marked(shownSet(el)))),
                report: (data, undo) =>
                    showSuccessSnackBar(keptMessage(data), undo),
                failure: "Error keeping the copies",
            })
        },

        dismiss(els) {
            return this.act("dismiss", els, {
                sets: els.map((el) => ({
                    assetIds: shownSet(el).copies.map(({ id }) => id),
                })),
                report: (data, undo) =>
                    data.sets > 0
                        ? showSuccessSnackBar(dismissedMessage(data), undo)
                        : showWarningSnackBar(
                              "Already marked as not duplicates",
                          ),
                failure: "Error marking sets as not duplicates",
            })
        },

        async act(action, els, { sets, report, failure }) {
            if (this.isActing) {
                return
            }
            this.isActing = true
            reading?.abort()
            const shown = setEls().length
            let error = null
            try {
                const { data } = await http.post(
                    `/api/duplicate/r/${page.appRepoId}/${action}`,
                    { sets },
                    { timeout: Const.http.requestTimeoutMs },
                )
                this.takeOff(els)
                report(data, this.undoOf(data))
                this.reloadNav()
            } catch (refusal) {
                error = refusal
                reportFailure(failure, error)
            } finally {
                this.isActing = false
            }
            await this.readAgain(shown, { isStale: Boolean(error) })
        },

        undoOf({ undo, sets }) {
            return undoAction(
                undo,
                () => {
                    this.readAgain(setEls().length + sets)
                    this.reloadNav()
                },
                () => this.readAgain(setEls().length),
            )
        },

        reloadNav() {
            reloadNav(page.appRepoId, page.appNavEntry)
        },

        takeOff(els) {
            const index = setEls().indexOf(els[0])
            const focusedEl = document.activeElement
            const hadFocus =
                focusedEl.closest("#selectedSets") ||
                els.some((el) => el.contains(focusedEl))
            els.forEach((el) => el.remove())
            this.recount()
            if (hadFocus) {
                focusSetAt(index)
            }
        },

        async readAgain(shown, { isStale = false } = {}) {
            if (this.isActing) {
                return
            }
            const url = `${page.appSetsUrl}?shown=${Math.max(shown, 1)}`
            const { answer, error } = await this.read(url)
            if (answer) {
                this.land(answer, { isWhole: true })
            } else if (error && (isStale || setEls().length === 0)) {
                this.showUnread()
            }
        },

        async showMore(button) {
            if (this.isActing || reading) {
                return
            }
            const { answer, error } = await this.read(
                button.dataset.appMoreSets,
            )
            if (error) {
                reportHttpFailure(error)
            }
            if (!answer) {
                return
            }
            const shown = setEls()
            this.land(answer, { isWhole: false })
            const added = setEls().filter((el) => !shown.includes(el))
            focusSetAt(setEls().indexOf(added[0] ?? setEls().at(-1)))
            announcePolitely(shownMoreMessage(added.length))
        },

        async read(url) {
            reading?.abort()
            const asked = new AbortController()
            reading = asked
            try {
                const { data } = await http.get(url, {
                    responseType: "text",
                    signal: asked.signal,
                })
                const template = document.createElement("template")
                template.innerHTML = data
                return { answer: [...template.content.children] }
            } catch (error) {
                return asked.signal.aborted ? {} : { error }
            } finally {
                if (reading === asked) {
                    reading = null
                }
            }
        },

        land(answer, { isWhole }) {
            const isSet = (el) => el.matches(SET_SELECTOR)
            const shownEls = setEls()
            const sets = landed(
                shownEls.map(shownSet),
                answer.filter(isSet).map(adopt),
                { isWhole },
            )
            const els = sets.map(({ el }) => el)

            rearrange(() => {
                ;[...listEl.children]
                    .filter((el) => !els.includes(el))
                    .forEach((el) => el.remove())
                els.forEach((el, index) => {
                    if (listEl.children[index] !== el) {
                        listEl.insertBefore(el, listEl.children[index] ?? null)
                    }
                })
                listEl.append(
                    ...answer.filter(
                        (el) =>
                            !isSet(el) &&
                            !(els.length > 0 && el.matches(".empty")),
                    ),
                )
                sets.forEach(paint)
            })
            this.recount()
        },

        showUnread() {
            const unread = document.getElementById("duplicatesUnread")
            rearrange(() =>
                listEl.replaceChildren(unread.content.cloneNode(true)),
            )
            this.recount()
        },

        tryAgain() {
            needsFocus = true
            this.readAgain(1, { isStale: true })
        },
    }
}

const pickOf = (setEl) => setEl.querySelector("[data-app-pick-set]")

const isOnWrite = (target) =>
    Boolean(target.closest(`[${Const.attributes.clickOnce}]`))

function reportFailure(failure, error) {
    const status = error.response?.status
    if (isUnauthorized(status)) {
        return
    }
    const reason = getHttpErrorMessage(error)
    const show =
        status === CONFLICT_STATUS ? showWarningSnackBar : showErrorSnackBar
    show(isRefusal(error) ? reason : `${failure}: ${reason}`)
}
