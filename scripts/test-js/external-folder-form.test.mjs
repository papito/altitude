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

test("The name proposed is the last part of the path, with no separator and no space around it", () => {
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

test("The name follows the path until the person types one, and again once they have emptied it", () => {
    const form = formOf()
    assert.equal(typePath(form, "/mnt/na"), "na")
    assert.equal(typePath(form, "/mnt/nas"), "nas")

    typeName(form, "Family")
    assert.equal(typePath(form, "/mnt/nas/2019"), "Family")

    typeName(form, "")
    assert.equal(typePath(form, "/mnt/nas/2020"), "2020")
})

test("A form that comes back with errors goes on proposing only where the name was its own proposal", () => {
    assert.equal(
        typePath(formOf({ path: "/mnt/nas", name: "nas" }), "/mnt/b"),
        "b",
    )
    assert.equal(
        typePath(formOf({ path: "/mnt/nas", name: "Family" }), "/mnt/b"),
        "Family",
    )
})

test("An edit never changes the name, whatever it is", () => {
    const form = formOf({ path: "/mnt/nas", name: "nas", proposes: false })
    assert.equal(typePath(form, "/mnt/b"), "nas")
    typeName(form, "")
    assert.equal(typePath(form, "/mnt/c"), "")
})
