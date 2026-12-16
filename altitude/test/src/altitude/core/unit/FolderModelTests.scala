package altitude.core.unit

import org.scalatest.DoNotDiscover
import org.scalatest.funsuite
import org.scalatest.matchers.should.Matchers.shouldEqual

import altitude.core.dao.jdbc.BaseDao
import altitude.core.models.Folder
import altitude.core.util.Util

@DoNotDiscover class FolderModelTests extends funsuite.AnyFunSuite {

  test("Equal Folders hash alike, so a hashed set of any size keeps one of them") {

    /**
     * Setup:
     *
     * A saved Folder, a copy of it that differs only in name case and counts, two unsaved Folders with no ID that share a parent
     * and a name, and ten unrelated Folders.
     *
     * Assertions:
     *
     * The copy equals the Folder and has its hash code, and so do the two unsaved Folders, so a set of all fourteen keeps twelve.
     *
     * Edge cases:
     *
     * Two Folders with no ID are equal by their parent and name. Past four elements a Scala set looks an element up by its hash
     * code before comparing, so the set is larger than that.
     */
    val folder = new Folder(id = Option(BaseDao.genId), parentId = BaseDao.genId, name = "Holidays")
    val copy = folder.copy(name = "HOLIDAYS", numOfChildren = 1, numOfAssets = 3)
    val unsaved = new Folder(parentId = BaseDao.genId, name = Util.randomStr(30))
    val unsavedAlike = new Folder(parentId = unsaved.parentId, name = unsaved.name)
    val others = (1 to 10).map(_ => new Folder(parentId = BaseDao.genId, name = Util.randomStr(30)))

    copy shouldEqual folder
    copy.hashCode shouldEqual folder.hashCode
    unsavedAlike shouldEqual unsaved
    unsavedAlike.hashCode shouldEqual unsaved.hashCode
    (others :+ folder :+ copy :+ unsaved :+ unsavedAlike).toSet.size shouldEqual 12
  }
}
