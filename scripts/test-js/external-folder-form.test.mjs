/**
 * The name the External folder form proposes (`js/alpine/components/external-folder-form.js`): the last part of the path, until
 * the person types one. Run by `make test-js`.
 */
import { test } from "node:test"
import assert from "node:assert/strict"

const { externalFolderForm, proposedName } =
    await import("../../altitude/static/js/alpine/components/external-folder-form.js")

/** The form as the page has it, with the values it was rendered with */
function formOf({ path = "", name = "", proposes = true } = {}) {
    const el = { dataset: { appProposesName: String(proposes) } }
    const form = Object.assign(externalFolderForm(), {
        $el: el,
        $root: el,
        $refs: { path: { value: path }, name: { value: name } },
    })
    form.init()
    return form
}

function typePath(form, path) {
    form.$refs.path.value = path
    form.proposeName()
    return form.$refs.name.value
}

function typeName(form, name) {
    form.$refs.name.value = name
    form.onNameInput()
}

test("The suggested name uses the final path component without separators or surrounding spaces", () => {
    for (const [path, name] of [
        ["/mnt/nas/Family photos", "Family photos"],
        ["/mnt/nas/Scans/ ", "Scans"],
        ["D:\\Photos\\2019", "2019"],
        ["\\\\nas\\share\\", "share"],
        ["/", ""],
        ["", ""],
    ]) {
        assert.equal(proposedName(path), name)
    }
})

test("The suggested name follows the path until a user enters a name, and resumes when they clear it", () => {
    const form = formOf()
    assert.equal(typePath(form, "/mnt/na"), "na")
    assert.equal(typePath(form, "/mnt/nas"), "nas")

    typeName(form, "Family")
    assert.equal(typePath(form, "/mnt/nas/2019"), "Family")

    typeName(form, "")
    assert.equal(typePath(form, "/mnt/nas/2020"), "2020")
})

test("After a validation error, the form resumes suggesting names only if it supplied the previous name", () => {
    assert.equal(
        typePath(formOf({ path: "/mnt/nas", name: "nas" }), "/mnt/b"),
        "b",
    )
    assert.equal(
        typePath(formOf({ path: "/mnt/nas", name: "Family" }), "/mnt/b"),
        "Family",
    )
})

test("Editing the path leaves the existing name unchanged", () => {
    const form = formOf({ path: "/mnt/nas", name: "nas", proposes: false })
    assert.equal(typePath(form, "/mnt/b"), "nas")
    typeName(form, "")
    assert.equal(typePath(form, "/mnt/c"), "")
})
