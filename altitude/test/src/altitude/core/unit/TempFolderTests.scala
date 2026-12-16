package altitude.core.unit

import altitude.test.TestFocus
import java.nio.file.Files
import java.nio.file.FileSystems
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import org.apache.commons.io.FileUtils
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import scala.jdk.CollectionConverters.*
import scala.util.Using

import altitude.core.TempFolder

/** The temp folder a start empties when it is the server's own (`TempFolder`), over scratch folders */
@DoNotDiscover class TempFolderTests extends AnyFunSuite with TestFocus {

  private def withScratch[T](f: Path => T): T = {
    val scratch = Files.createTempDirectory("temp-folder-test")
    try f(scratch)
    finally FileUtils.deleteDirectory(scratch.toFile)
  }

  private def entriesOf(dir: Path): List[String] =
    Using.resource(Files.list(dir))(_.iterator().asScala.map(_.getFileName.toString).toList.sorted)

  test("A temp folder that is the server's own is made and emptied at the start") {

    /**
     * Setup:
     *
     * A scratch folder standing for a container's `/tmp`, and in it a temp folder holding what a killed run leaves: a spooled
     * file, a folder with a file in it, and a symbolic link to a folder outside, which holds a file. Then a temp folder that does
     * not exist yet.
     *
     * Assertions:
     *
     * Prepared as the server's own, the first folder is still there and empty, and three entries are counted as removed; what
     * lies beside it in `/tmp`, as the JVM's own files do, is untouched. The second folder is made. Both can be written by any
     * user, so a container run later as another user can use the folder and clear what this one left.
     *
     * Edge cases:
     *
     * The link is removed, not followed: the folder it led to keeps its file.
     */
    withScratch {
      scratch =>
        val tmp = Files.createDirectories(scratch.resolve("tmp"))
        val beside = Files.writeString(tmp.resolve("hsperfdata"), "the JVM's own")
        val outside = Files.createDirectories(scratch.resolve("outside"))
        val kept = Files.writeString(outside.resolve("kept"), "not the server's")

        val own = Files.createDirectories(tmp.resolve("altitude"))
        Files.writeString(own.resolve("undertow123upload"), "a spooled upload")
        Files.writeString(Files.createDirectories(own.resolve("apache-tika-1")).resolve("page"), "a parser's file")
        Files.createSymbolicLink(own.resolve("link"), outside)

        TempFolder.prepare(own) shouldBe 3
        entriesOf(own) shouldBe Nil
        Files.readString(beside) shouldBe "the JVM's own"
        Files.readString(kept) shouldBe "not the server's"

        val missing = tmp.resolve("not-yet")
        TempFolder.prepare(missing) shouldBe 0
        Files.isDirectory(missing) shouldBe true

        // A file system with no POSIX permissions (Windows') has nothing to open up: the start leaves the folder as it is there
        if (FileSystems.getDefault.supportedFileAttributeViews.contains("posix"))
          for (dir <- Seq(own, missing))
            PosixFilePermissions.toString(Files.getPosixFilePermissions(dir)) shouldBe "rwxrwxrwx"
    }
  }

  test("A temp folder that is not the server's own is left as it is, and a file system's root is never emptied") {

    /**
     * Setup:
     *
     * A scratch folder holding another program's file, standing for the system's shared temp folder, as the JVM's temp folder
     * with nothing saying that it is the server's own. Then a file system's root. The JVM's properties are put back afterwards.
     *
     * Assertions:
     *
     * A start leaves the folder its file. A file system's root is refused even with the say-so: nothing is ever emptied there.
     */
    withScratch {
      scratch =>
        val theirs = Files.writeString(scratch.resolve("another-programs"), "in use")
        val before = List("java.io.tmpdir", TempFolder.OWN).map(name => name -> sys.props.get(name))
        try {
          sys.props("java.io.tmpdir") = scratch.toString
          sys.props -= TempFolder.OWN
          TempFolder.prepare()
          Files.readString(theirs) shouldBe "in use"
        } finally
          before.foreach {
            case (name, Some(value)) => sys.props(name) = value
            case (name, None) => sys.props -= name
          }

        val refusal = the[IllegalStateException] thrownBy TempFolder.prepare(scratch.getRoot)
        refusal.getMessage should include(TempFolder.OWN)
    }
  }
}
