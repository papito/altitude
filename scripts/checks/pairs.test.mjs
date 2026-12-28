import { test } from "node:test"
import assert from "node:assert/strict"

import { SLIDERS } from "../../altitude/static/js/edit/recipe.js"
import { read } from "./sources.mjs"

globalThis.window = {}
const { Const } = await import("../../altitude/static/js/constants.js")

const CORE = "altitude/src/altitude/core"

/** A `val` of a Scala source, as the string or the number it is written as */
function scalaValue(path, name) {
    const [, text] =
        read(`${CORE}/${path}`).match(
            new RegExp(`\\bval ${name}(?:: \\w+)? = ("[^"]*"|\\d+)`),
        ) ?? []
    assert.ok(text, `No literal ${name} in ${path}`)
    return JSON.parse(text)
}

/** The first argument of each case of a Scala enum */
function enumValues(path, name) {
    const values = [
        ...read(`${CORE}/${path}`).matchAll(
            new RegExp(`\\bcase \\w+\\s+extends ${name}\\(\\s*"([^"]*)"`, "g"),
        ),
    ].map((match) => match[1])
    assert.notEqual(values.length, 0, `No cases of ${name} in ${path}`)
    return values
}

test("The client's search limits and sorts are the server's", () => {
    const search = (name) => scalaValue("Const.scala", name)
    assert.deepEqual(
        {
            maxRpp: Const.search.maxRpp,
            maxDescriptionLength: Const.search.maxDescriptionLength,
            sortRelevance: Const.search.sortRelevance,
            sortSimilarity: Const.search.sortSimilarity,
            maxIds: Const.search.maxIds,
            maxFieldValues: Const.search.maxFieldValues,
        },
        {
            maxRpp: search("MAX_RPP"),
            maxDescriptionLength: search("MAX_DESCRIPTION_LENGTH"),
            sortRelevance: search("SORT_RELEVANCE"),
            sortSimilarity: search("SORT_SIMILARITY"),
            maxIds: scalaValue("routes/SearchRequestParser.scala", "MAX_IDS"),
            maxFieldValues: scalaValue(
                "routes/SearchRequestParser.scala",
                "MAX_FIELD_VALUES",
            ),
        },
    )
    assert.match(
        read(`${CORE}/Const.scala`),
        /val MAX_ROW_ASSETS: Int = MAX_RPP\b/,
    )
    assert.equal(Const.search.maxRowAssets, Const.search.maxRpp)
})

test("The client's views, Triage subsets, people matches, Features and Batch ops are the server's", () => {
    const views = read(`${CORE}/Const.scala`).match(
        /object View:([\s\S]*?)\n\n/,
    )[1]
    assert.deepEqual(
        Object.values(Const.views).toSorted(),
        [...views.matchAll(/val \w+(?:: \w+)? = "(\w+)"/g)]
            .map((match) => match[1])
            .toSorted(),
    )
    for (const [client, path, name] of [
        [Const.search.subsets, "util/TriageSubset.scala", "TriageSubset"],
        [Const.search.peopleMatch, "util/PeopleMatch.scala", "PeopleMatch"],
        [Const.features, "models/Feature.scala", "Feature"],
        [Const.batchOps, "util/BatchOp.scala", "BatchOp"],
    ])
        assert.deepEqual(
            Object.values(client).toSorted(),
            enumValues(path, name).toSorted(),
            name,
        )
})

test("The client joins a path as the server does", () => {
    assert.equal(
        Const.pathSeparator,
        scalaValue("models/SearchFilterNames.scala", "SEPARATOR"),
    )
})

test("The Edit panel's sliders have the server's ranges and steps", () => {
    const server = Object.fromEntries(
        [
            ...read(`${CORE}/models/EditRecipe.scala`).matchAll(
                /Slider\("(\w+)", (-?\d+), (-?\d+)(?:, stepsPerUnit = (\d+))?\)/g,
            ),
        ].map(([, key, min, max, stepsPerUnit = 1]) => [
            key,
            { min: +min, max: +max, stepsPerUnit: +stepsPerUnit },
        ]),
    )
    assert.notEqual(Object.keys(server).length, 0)
    const client = Object.fromEntries(
        Object.values(SLIDERS).map(({ key, min, max, stepsPerUnit }) => [
            key,
            { min, max, stepsPerUnit },
        ]),
    )
    assert.deepEqual(client, server)
})
