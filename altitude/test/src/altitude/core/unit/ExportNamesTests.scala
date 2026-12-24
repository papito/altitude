package altitude.core.unit

import altitude.test.TestFocus
import java.time.LocalDate
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite
import org.scalatest.matchers.should.Matchers.shouldBe

import altitude.core.models.AssetType
import altitude.core.models.ExportedAsset
import altitude.core.util.ExportLayout
import altitude.core.util.ExportNames

@DoNotDiscover class ExportNamesTests extends funsuite.AnyFunSuite with TestFocus {

  test("A tree mirrors the folders from the top of the Library") {

    /**
     * Setup:
     *
     * An asset of the root folder, one in a top-level folder and one two folders below it, whose parent holds no asset itself.
     * Two of them have the same file name.
     *
     * Assertions:
     *
     * Each path has every folder from the top-level one down, and the root folder's asset is in "root". Exported as files, they
     * have no folder.
     *
     * Edge cases:
     *
     * One file name in two folders gets no number.
     */
    val assets = List(asset("a.jpg"), asset("a.jpg", "Travel"), asset("b.jpg", "Travel", "France", "Paris"))

    pathsOf(ExportLayout.Tree, assets) shouldBe List("root/a.jpg", "Travel/a.jpg", "Travel/France/Paris/b.jpg")
    pathsOf(ExportLayout.Files, assets) shouldBe List("a.jpg", "a (2).jpg", "b.jpg")
  }

  test("The root folder's directory is numbered beside a top-level folder named root") {

    /**
     * Setup:
     *
     * An asset of the root folder and one in a top-level folder "Root". Then the same with a top-level folder "root (2)" too.
     *
     * Assertions:
     *
     * The folders keep their names, and the root folder's asset goes in a "root" with the next free number.
     */
    val assets = List(asset("a.jpg"), asset("a.jpg", "Root"))

    pathsOf(ExportLayout.Tree, assets) shouldBe List("root (2)/a.jpg", "Root/a.jpg")
    pathsOf(ExportLayout.Tree, assets :+ asset("a.jpg", "root (2)")) shouldBe
      List("root (3)/a.jpg", "Root/a.jpg", "root (2)/a.jpg")
  }

  test("Names that clash in one directory are numbered") {

    /**
     * Setup:
     *
     * File names in one directory that are the same, or differ only in case or encoding. One has a number already, and some have
     * no extension or several dots.
     *
     * Assertions:
     *
     * Both as files and in a tree, the first keeps its name, and each later one gets the next free number before its extension.
     *
     * Edge cases:
     *
     * An asset whose format changed clashes by its new extension, not its old one. The name of the list of what was not exported
     * is reserved at the top level only. A file does not take the name of a directory beside it.
     */
    val clashes = List(
      List("a.jpg", "a.jpg", "a.jpg") -> List("a.jpg", "a (2).jpg", "a (3).jpg"),
      List("IMG_1.jpg", "img_1.JPG") -> List("IMG_1.jpg", "img_1 (2).JPG"),
      List("\u00e9.jpg", "e\u0301.jpg") -> List("\u00e9.jpg", "e\u0301 (2).jpg"),
      List("a (2).jpg", "a.jpg", "a.jpg") -> List("a (2).jpg", "a.jpg", "a (3).jpg"),
      List("scan", "scan", ".jpg", ".jpg") -> List("scan", "scan (2)", ".jpg", ".jpg (2)"),
      List("a.b.jpg", "a.b.jpg") -> List("a.b.jpg", "a.b (2).jpg")
    )

    for ((names, expected) <- clashes) {
      withClue(s"$names: ") {
        pathsOf(ExportLayout.Files, names.map(asset(_))) shouldBe expected
        pathsOf(ExportLayout.Tree, names.map(asset(_, "Paris"))) shouldBe expected.map("Paris/" + _)
      }
    }

    val scans = List(asset("scan.png"), asset("scan.tif"), asset("scan.tif"))
    val names = ExportNames(scans, ExportLayout.Files)
    names.pathOf(scans(0)) shouldBe "scan.png"
    names.pathOf(scans(1), newExtension = Some("png")) shouldBe "scan (2).png"
    names.pathOf(scans(2)) shouldBe "scan.tif"

    val listed = "not exported.txt"
    pathsOf(ExportLayout.Files, List(asset(listed))) shouldBe List("not exported (2).txt")
    pathsOf(ExportLayout.Tree, List(asset(listed, listed))) shouldBe List(s"$listed (2)/$listed")

    pathsOf(ExportLayout.Tree, List(asset("Paris.jpg", "Travel"), asset("b.jpg", "Travel", "paris.JPG"))) shouldBe
      List("Travel/Paris (2).jpg", "Travel/paris.JPG/b.jpg")
  }

  test("Names that Windows refuses are made safe, and numbered where they then clash") {

    /**
     * Setup:
     *
     * Names with characters that Windows does not allow, names that end in a dot or a space, device names, names of dots alone
     * and an empty one. Each is used for a file and for a folder, and a few names for an archive.
     *
     * Assertions:
     *
     * Each is made safe with "_". An archive has its date and its extension after the name.
     *
     * Edge cases:
     *
     * A name that only starts like a device's is kept. Two files, and two folders, whose names are alike once safe are told
     * apart.
     */
    val safeNames = List(
      "a<b>c:d\"e/f\\g|h?i*j" -> "a_b_c_d_e_f_g_h_i_j",
      "a\u0000b\nc\u007fd" -> "a_b_c_d",
      "a." -> "a_",
      "a " -> "a_",
      "" -> "_",
      "." -> "_",
      ".." -> "._",
      "../../etc" -> ".._.._etc",
      "CON" -> "_CON",
      "nul.tar.gz" -> "_nul.tar.gz",
      "Com1 .txt" -> "_Com1 .txt",
      "LPT9" -> "_LPT9",
      "com\u00b9.jpg" -> "_com\u00b9.jpg",
      "LPT\u00b3" -> "_LPT\u00b3",
      "Console" -> "Console",
      "COM10" -> "COM10"
    )

    for ((name, safe) <- safeNames) {
      withClue(s"[$name]: ") {
        pathsOf(ExportLayout.Files, List(asset(name))) shouldBe List(safe)
        pathsOf(ExportLayout.Tree, List(asset(name, "Travel", name))) shouldBe List(s"Travel/$safe/$safe")
      }
    }

    pathsOf(ExportLayout.Files, List(asset("a:b.jpg"), asset("A_B.jpg"))) shouldBe List("a_b.jpg", "A_B (2).jpg")
    pathsOf(ExportLayout.Tree, List(asset("1.jpg", "a:b"), asset("1.jpg", "a_b"), asset("2.jpg", "a:b", "c"))) shouldBe
      List("a_b/1.jpg", "a_b (2)/1.jpg", "a_b/c/2.jpg")

    val date = LocalDate.of(2026, 12, 23)
    ExportNames.archiveName("Paris", None, "zip") shouldBe "Paris.zip"
    ExportNames.archiveName("Family", Some(date), "tar") shouldBe "Family 2026-12-23.tar"
    ExportNames.archiveName("AUX", None, "zip") shouldBe "_AUX.zip"
    ExportNames.archiveName("Me/You", Some(date), "zip") shouldBe "Me_You 2026-12-23.zip"
  }

  private def asset(fileName: String, folderPath: String*): ExportedAsset = ExportedAsset(
    assetId = "",
    fileName = fileName,
    folderPath = folderPath.toList,
    assetType = AssetType("image", "jpeg", "image/jpeg"),
    sizeBytes = 1,
    isEdited = false,
    isExternal = false,
    isUnreadable = false
  )

  private def pathsOf(layout: ExportLayout, assets: List[ExportedAsset]): List[String] =
    val names = ExportNames(assets, layout)
    assets.map(names.pathOf(_))
}
