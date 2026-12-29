import { Alpine } from "../lib/alpine.esm.min.js"
import { Const } from "../constants.js"
import { askInDialog, closeChoiceDialog } from "../common/choice-dialog.js"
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

export function createDetailStack({
    context,
    detailPanel,
    afterChange,
    undoAction,
}) {
    let showsMembers =
        readStoredObject(Const.localStore.assetDetailView).showStackMembers ===
        true
    let shown = { assetId: null, stack: null }
    let isChanging = false
    let hasChanged = false

    function start() {
        detailPanel.onLoaded(syncToggle)

        Alpine.effect(() => {
            if (!isOpen()) {
                closeChoiceDialog()
                // Called directly, Alpine would track all that `flush` reads
                // and run this effect again whenever any of it changes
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
    }

    function toggleMembers() {
        showsMembers = !showsMembers
        writeStoredFields(Const.localStore.assetDetailView, {
            showStackMembers: showsMembers,
        })
        syncToggle()
    }

    function syncToggle() {
        document
            .querySelector(`[${Const.attributes.stackMembersToggle}]`)
            ?.setAttribute("aria-checked", String(showsMembers))
    }

    async function change(action) {
        if (isChanging) {
            return
        }
        const { assetId } = shown
        if (action === "unstack" && !(await confirmsUnstack())) {
            return
        }
        const byPointer = isLastPressByPointer()
        isChanging = true

        try {
            const response = await ACTIONS[action].send(
                `/api/stack/r/${context.getRepoId()}`,
                assetId,
            )
            showSuccessSnackBar(
                ACTIONS[action].done,
                undoAction(response.data.undo, afterUndo),
            )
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

    async function confirmsUnstack() {
        const choice = await askInDialog(
            document.getElementById("unstackDialog"),
            { destructive: "unstack" },
        )
        return choice === "unstack"
    }

    async function showChanged({ assetId, stack, byPointer }) {
        if (!isOpen()) {
            flush()
            return
        }
        if (!shown.stack?.ids.includes(assetId)) {
            return
        }

        await reloadWith(
            stack?.ids.includes(shown.assetId) ? stack : null,
            byPointer,
        )
    }

    async function afterUndo() {
        if (!isOpen()) {
            afterChange({ came: true })
            return
        }

        hasChanged = true
        const { assetId } = shown
        try {
            const { data } = await http.get(
                `/htmx/asset/r/${context.getRepoId()}/modals/asset-detail/${assetId}`,
            )
            if (isOpen() && shown.assetId === assetId) {
                await reloadWith(data.stack ?? null, isLastPressByPointer())
            }
        } catch (error) {
            console.error("Error reading the stack again", error)
            showErrorSnackBar("Could not load the asset's details")
        }
    }

    async function reloadWith(stack, byPointer) {
        show({ assetId: shown.assetId, stack })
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
