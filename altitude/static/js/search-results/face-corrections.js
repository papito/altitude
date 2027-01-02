import { getModalOpenId, isModalOpenActive } from "../common/modal.js"
import { askInDialog } from "../common/choice-dialog.js"
import { Const } from "../constants.js"
import { isLastPressByPointer } from "../common/focus.js"
import { showErrorSnackBar } from "../common/snackbar.js"
import { allowHttpStatuses, http } from "../http/client.js"

const REFUSED = [400, 403]
const STALE = [404, 409]
const FAILED = "Could not change the face"

export function createFaceCorrections({
    context,
    sectionEl,
    afterEdit,
    reloadSection,
    cancelChange,
}) {
    const inFlight = new Set()

    function bind() {
        document.addEventListener("click", (event) => {
            const buttonEl = event.target.closest?.(
                `[${Const.attributes.faceUnmatch}]`,
            )
            if (buttonEl) {
                confirmRemoval(buttonEl)
            }
        })

        document.body.addEventListener(
            Const.events.facePersonPicked,
            (event) => {
                const {
                    faceId,
                    action,
                    personId,
                    sourcePersonId,
                    destPersonId,
                    name,
                    byPointer,
                } = event.detail

                if (action === "name") {
                    namePerson(faceId, sourcePersonId, name, byPointer)
                } else if (action === "merge") {
                    mergePerson(faceId, sourcePersonId, destPersonId, byPointer)
                } else {
                    move(faceId, personId ? { personId } : { name }, byPointer)
                }
            },
        )

        document.body.addEventListener(
            Const.events.faceChangeCancelled,
            (event) => cancelChange(event.detail),
        )
    }

    function selectionChanged() {
        sectionEl()
            ?.querySelectorAll(".face-actions")
            .forEach((actionsEl) =>
                actionsEl.dispatchEvent(new CustomEvent("face-combobox-close")),
            )
    }

    async function confirmRemoval(buttonEl) {
        const rowEl = buttonEl.closest(`[${Const.attributes.faceId}]`)
        const faceId = rowEl.getAttribute(Const.attributes.faceId)
        const dialogEl = document.getElementById("faceUnmatchDialog")
        if (dialogEl.open || inFlight.has(faceId)) {
            return
        }

        const openId = getModalOpenId()
        const byPointer = isLastPressByPointer()
        dialogEl.querySelector(
            `[${Const.attributes.faceUnmatchName}]`,
        ).textContent = rowEl.dataset.personName

        const choice = await askInDialog(dialogEl, { destructive: "remove" })
        if (
            choice === "remove" &&
            isModalOpenActive(openId) &&
            sectionEl()?.contains(rowEl)
        ) {
            return removeMatch(faceId, byPointer)
        }
    }

    function removeMatch(faceId, byPointer) {
        return send(
            faceId,
            () =>
                http.delete(
                    `/htmx/asset/r/${context.getRepoId()}/face/${faceId}/person`,
                    {
                        validateStatus: allowHttpStatuses(...REFUSED, ...STALE),
                    },
                ),
            { byPointer },
        )
    }

    function move(faceId, target, byPointer) {
        return send(faceId, () => putPerson(faceId, "", target), { byPointer })
    }

    function namePerson(faceId, personId, name, byPointer) {
        return send(
            faceId,
            () => putPerson(faceId, "/name", { personId, name }),
            { namedPersonId: personId, byPointer },
        )
    }

    function mergePerson(faceId, personId, destPersonId, byPointer) {
        return send(
            faceId,
            () => putPerson(faceId, "/merge", { personId, destPersonId }),
            { byPointer },
        )
    }

    function putPerson(faceId, subPath, body) {
        return http.put(
            `/htmx/asset/r/${context.getRepoId()}/face/${faceId}/person${subPath}`,
            body,
            { validateStatus: allowHttpStatuses(...REFUSED, ...STALE) },
        )
    }

    async function send(faceId, request, outcome = {}) {
        if (inFlight.has(faceId)) {
            return
        }
        inFlight.add(faceId)
        setBusy(faceId, true)

        try {
            const response = await request()

            if (REFUSED.includes(response.status)) {
                showErrorSnackBar(response.data?.error ?? response.data)
                return
            }

            if (STALE.includes(response.status)) {
                reloadSection(
                    typeof response.data === "string" ? response.data : FAILED,
                )
                return
            }

            afterEdit({ ...parsePeopleSection(response.data), ...outcome })
        } catch (error) {
            console.error("Error correcting a Face", error)
            showErrorSnackBar(FAILED)
        } finally {
            inFlight.delete(faceId)
            setBusy(faceId, false)
        }
    }

    function setBusy(faceId, busy) {
        sectionEl()
            ?.querySelector(
                `[${Const.attributes.faceId}="${CSS.escape(faceId)}"]`,
            )
            ?.querySelectorAll(
                `[${Const.attributes.faceChange}], [${Const.attributes.faceUnmatch}]`,
            )
            .forEach((buttonEl) => {
                buttonEl.disabled = busy
            })
    }

    return { bind, selectionChanged }
}

export function parsePeopleSection(html) {
    const doc = new DOMParser().parseFromString(html, "text/html")
    const sectionEl = document.adoptNode(
        doc.getElementById("detailPanelPeople"),
    )

    return {
        sectionEl,
        message: sectionEl.getAttribute(Const.attributes.resultMessage) ?? "",
        deletedPersonId:
            sectionEl.getAttribute(Const.attributes.deletedPersonId) ?? null,
        deletedPersonMessage:
            sectionEl.getAttribute(Const.attributes.deletedPersonMessage) ??
            null,
        mergedPersonId:
            sectionEl.getAttribute(Const.attributes.mergedPersonId) ?? null,
        mergedIntoId:
            sectionEl.getAttribute(Const.attributes.mergedIntoId) ?? null,
    }
}
