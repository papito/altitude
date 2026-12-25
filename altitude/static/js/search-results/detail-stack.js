/**
 * The Stack of the asset that Asset detail shows: the toggle of its members at the foot of the Detail panel, and the actions
 * and the primary's thumbnail of the panel's Stack row (`htmx/detail_panel`). Whether a step goes through the members is
 * remembered for the browser.
 *
 * A change of the Stack leaves the grid as it is, since stepping starts from its cells. The search runs again once Asset
 * detail closes, or at once for an answer that comes later than that.
 */
import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { focusBack, isLastPressByPointer } from "../common/focus.js"
import { getActiveModalHost, ModalHost } from "../common/modal.js"
import { showErrorSnackBar, showSuccessSnackBar } from "../common/snackbar.js"
import { readStoredObject, writeStoredFields } from "../common/stored-state.js"
import { getHttpErrorMessage, http } from "../http/client.js"

const ACTIONS = {
    primary: {
        send: (url, assetId) => http.put(`${url}/primary`, { assetId }),
        done: "Made the primary of the stack",
    },
    remove: {
        send: (url, assetId) =>
            http.delete(`${url}/member`, { data: { assetId } }),
        done: "Removed from the stack",
    },
    unstack: {
        send: (url, assetId) =>
            http.delete(url, { data: { assetIds: [assetId] } }),
        done: "Unstacked",
    },
}

export function createDetailStack({ context, detailPanel, afterChange }) {
    let showsMembers =
        readStoredObject(Const.localStore.assetDetailView).showStackMembers ===
        true
    // The asset shown or loading, with its Stack, null for one in none and while it is not known yet
    let shown = { assetId: null, stack: null }
    let isChanging = false
    let hasChanged = false

    /** Binds the page-wide controls once */
    function start() {
        // As the Detail panel flushes its corrections: outside the effect's tracking
        Alpine.effect(() => {
            if (!isOpen()) {
                queueMicrotask(flush)
            }
        })

        document.addEventListener("click", (event) => {
            const target = event.target
            if (!(target instanceof Element)) {
                return
            }

            if (target.closest(`[${Const.attributes.stackMembersToggle}]`)) {
                toggleMembers()
            }
            if (target.closest(`[${Const.attributes.stackPrimary}]`)) {
                document.body.dispatchEvent(
                    new CustomEvent(Const.events.showStackPrimary),
                )
            }
            const actionEl = target.closest(`[${Const.attributes.stackAction}]`)
            if (actionEl) {
                change(actionEl.getAttribute(Const.attributes.stackAction))
            }
        })
    }

    function isOpen() {
        return getActiveModalHost() === ModalHost.assetDetail
    }

    function show({ assetId, stack }) {
        shown = { assetId, stack }
        syncToggle()
    }

    /** With a member on show and the members turned off it stays: the next step leaves the Stack */
    function toggleMembers() {
        showsMembers = !showsMembers
        writeStoredFields(Const.localStore.assetDetailView, {
            showStackMembers: showsMembers,
        })
        syncToggle()
    }

    function syncToggle() {
        const membersEl = document.querySelector(
            `[${Const.attributes.stackMembers}]`,
        )
        membersEl.hidden = !shown.stack
        membersEl.querySelector(".label").textContent = showsMembers
            ? "Collapse stacks"
            : "Expand stacks"
        membersEl.querySelector(".help").textContent = showsMembers
            ? "Previous/Next steps through every asset in a stack"
            : "Previous/Next shows only the primary of each stack"
    }

    async function change(action) {
        if (isChanging) {
            return
        }
        const { assetId } = shown
        const byPointer = isLastPressByPointer()
        isChanging = true

        try {
            const response = await ACTIONS[action].send(
                `/api/stack/r/${context.getRepoId()}`,
                assetId,
            )
            showSuccessSnackBar(ACTIONS[action].done)
            hasChanged = true
            await showChanged({
                assetId,
                stack: response.data.stack ?? null,
                byPointer,
            })
        } catch (error) {
            showErrorSnackBar(
                `Error changing the stack: ${getHttpErrorMessage(error)}`,
            )
        } finally {
            isChanging = false
        }
    }

    /** `stack` is what the answer left of the Stack that `assetId` was in. By now another asset can be on show, of that Stack or not */
    async function showChanged({ assetId, stack, byPointer }) {
        if (!isOpen()) {
            flush()
            return
        }
        if (!shown.stack?.ids.includes(assetId)) {
            return
        }

        show({
            assetId: shown.assetId,
            stack: stack?.ids.includes(shown.assetId) ? stack : null,
        })
        const wasFocused = document.activeElement?.hasAttribute(
            Const.attributes.stackAction,
        )
        await detailPanel.reload()
        if (wasFocused) {
            focusBack(
                document.querySelector(`[${Const.attributes.stackAction}]`) ??
                    document.querySelector(
                        `[${Const.attributes.detailPanelToggle}]`,
                    ),
                byPointer,
                { preventScroll: true },
            )
        }
    }

    function flush() {
        if (hasChanged) {
            hasChanged = false
            afterChange({ left: true })
        }
    }

    return {
        start,
        show,
        shown: () => shown,
        showsMembers: () => showsMembers,
    }
}
