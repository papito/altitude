package altitude.core.integration

import scala.concurrent.duration.DurationInt

import altitude.core.RequestContext
import altitude.core.models.Asset
import altitude.core.models.EditRecipe
import altitude.core.service.EditRenderService

/** What the suites of an Export share: assets with a saved Edit */
trait EditedAssets extends IntegrationTestCore {

  protected val brighter: EditRecipe = EditRecipe.Identity.copy(exposure = 0.4)

  /** Saves the Edit on top of `base` as the context account, with no render of it queued during the test */
  protected def edit(asset: Asset, recipe: EditRecipe, base: Int = 0): Unit =
    testApp.service.editRender.debounce = 1.hour
    try testApp.service.assetEdit.save(asset.persistedId, base, recipe, RequestContext.getAccount): Unit
    finally testApp.service.editRender.debounce = EditRenderService.DEBOUNCE
}
