package altitude.core.integration

import java.time.OffsetDateTime

import altitude.core.RequestContext
import altitude.core.models.Asset
import altitude.core.models.CustomFieldForm
import altitude.core.models.FieldValues
import altitude.core.service.CustomFieldService
import altitude.core.service.CustomFieldValueService

/** What the suites about Custom fields share: how a test reads the values of an asset and the Presets of a field */
trait CustomFields extends IntegrationTestCore {

  protected def fields: CustomFieldService = testApp.service.customField
  protected def values: CustomFieldValueService = testApp.service.customFieldValue

  /** A new asset of the context account */
  protected def insert(isTriaged: Boolean = false): Asset =
    testContext.insertAsset(testContext.makeAsset(user = RequestContext.account.value, isTriaged = isTriaged))

  /** Sets the assets' Date Updated back, so that any later write of their rows shows */
  protected def age(assets: Asset*): Unit =
    assets.foreach(asset => testContext.setAssetUpdatedAt(asset.persistedId, OffsetDateTime.parse("2020-01-01T00:00:00Z")))

  protected def readOf(asset: Asset): List[FieldValues] =
    values.getValues(Set(asset.persistedId)).getOrElse(asset.persistedId, Nil)

  /** The asset's values as text, each field's by its name, all in the order they are read */
  protected def valuesOf(asset: Asset): List[(String, List[String])] =
    readOf(asset).map(read => read.field.name -> read.values.map(_.value.plain))

  /** The field's Presets as text, in their order */
  protected def presetsOf(fieldId: String): List[String] = testContext.getPresets(fieldId).map(_.value.plain)

  /** The form with the Preset deleted, and so many assets confirmed to lose it */
  protected def deleting(preset: String, confirmed: Int = 0)(form: CustomFieldForm): CustomFieldForm =
    form.copy(presets = form.presets.map {
      row => if (row.text == preset) row.copy(isDeleted = true, confirmed = confirmed) else row
    })

  /** The form with another text for the Preset */
  protected def renaming(preset: String, text: String)(form: CustomFieldForm): CustomFieldForm =
    form.copy(presets = form.presets.map(row => if (row.text == preset) row.copy(text = text) else row))
}
