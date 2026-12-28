package altitude.core.unit

import altitude.test.TestFocus
import java.io.IOException
import java.sql.SQLException
import org.postgresql.util.PSQLException
import org.postgresql.util.PSQLState
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite
import org.scalatest.matchers.should.Matchers.shouldBe
import org.scalatest.matchers.should.Matchers.withClue
import org.sqlite.SQLiteErrorCode
import org.sqlite.SQLiteException

import altitude.core.Const
import altitude.core.DuplicateException
import altitude.core.ExternalFolderClosedException
import altitude.core.FileChangedException
import altitude.core.ImageException
import altitude.core.ImportDestinationException
import altitude.core.ImportDestinationException.Why
import altitude.core.ImporterUnavailableException
import altitude.core.NoCameraPictureException
import altitude.core.QueryTimeoutException
import altitude.core.QueueRefusedException
import altitude.core.SamePersonDetectedTwiceException
import altitude.core.SceneEmbedderClosedException
import altitude.core.StorageException
import altitude.core.UnreadableFileException
import altitude.core.UnsupportedMediaTypeException
import altitude.core.VideoException
import altitude.core.models.AccountSnapshot
import altitude.core.models.AccountType
import altitude.core.models.Asset
import altitude.core.models.AssetType
import altitude.core.models.User
import altitude.core.pipeline.DropCause
import altitude.core.pipeline.DropCause.Kind
import altitude.core.service.ImportService

@DoNotDiscover class DropCauseTests extends funsuite.AnyFunSuite with TestFocus {

  test("Each import failure is classified by kind, Import history reason and log level") {

    /**
     * Setup:
     *
     * One failure for every cause that the classification names, except an animated WebP: a duplicate, an unsupported type, an
     * undecodable image and Video, a raw file with no usable picture, the same person detected twice, a missing importer, each
     * reason for a refused destination, a closed External folder, a changed file, a closed Scene embedder, a refused queue, an
     * unreadable file, a storage error, a read past its time limit, and a statement that each database refuses or fails by
     * itself. One more is an exception that the classification does not name, whose message names a path.
     *
     * Assertions:
     *
     * Each has the kind that says what it means for the file, the reason that the Import history shows, and is expected or not,
     * which decides whether it is logged with its stack trace. A refused statement is the file's fault, also when it is the cause
     * of the failure that reports it. Any other database failure is not the file's fault.
     *
     * Edge cases:
     *
     * The unnamed exception is the file's fault and unexpected, and its reason is an unknown error, without its class or message.
     */
    val account =
      User(id = Some("account"), email = "jane@example.com", username = "jane", name = "Jane", accountType = AccountType.User)
    val text = Asset(
      ownerUserId = "account",
      originalOwner = AccountSnapshot.of(account),
      assetType = AssetType("text", "plain", "text/plain"),
      fileName = "notes.txt",
      checksum = "checksum",
      sizeBytes = 1,
      folderId = ""
    )
    val E = Const.Msg.Err
    val sqliteRefusal = new SQLiteException("A trigger refused the row", SQLiteErrorCode.SQLITE_CONSTRAINT_TRIGGER)

    val causes = List[(Throwable, Kind, String, Boolean)](
      (DuplicateException(), Kind.Duplicate, DropCause.DUPLICATE, true),
      (UnsupportedMediaTypeException(text), Kind.Unsupported, DropCause.UNSUPPORTED, true),
      (ImageException("no reader"), Kind.Undecodable, DropCause.UNDECODABLE_IMAGE, true),
      (NoCameraPictureException("no JPEG"), Kind.Undecodable, DropCause.NO_CAMERA_PICTURE, true),
      (VideoException("no frame"), Kind.Undecodable, DropCause.UNDECODABLE_VIDEO, true),
      (SamePersonDetectedTwiceException("twice"), Kind.FaultOfFile, E.SAME_PERSON_DETECTED_TWICE, true),
      (ImporterUnavailableException(E.IMPORTER_GONE), Kind.NoFaultOfFile, E.IMPORTER_GONE, true),
      (ImportDestinationException(Why.InTrash, E.DESTINATION_IN_TRASH), Kind.NoFaultOfFile, E.DESTINATION_IN_TRASH, true),
      (
        ImportDestinationException(Why.ExternalInTheWay, ImportService.EXTERNAL_IN_THE_WAY),
        Kind.ExternalInTheWay,
        ImportService.EXTERNAL_IN_THE_WAY,
        true),
      (
        ImportDestinationException(Why.Uncreatable, E.DESTINATION_FOLDER_NAME.format(E.FOLDER_NAME_TAKEN)),
        Kind.FaultOfFile,
        E.DESTINATION_FOLDER_NAME.format(E.FOLDER_NAME_TAKEN),
        true),
      (ExternalFolderClosedException(E.EXTERNAL_FOLDER_PAUSED), Kind.NoFaultOfFile, E.EXTERNAL_FOLDER_PAUSED, true),
      (FileChangedException(), Kind.NoFaultOfFile, E.FILE_CHANGED, true),
      (SceneEmbedderClosedException(), Kind.NoFaultOfFile, ImportService.INTERRUPTED, true),
      (QueueRefusedException("The import queue is closed"), Kind.NoFaultOfFile, DropCause.QUEUE_UNAVAILABLE, true),
      (UnreadableFileException(IOException("/mnt/a.png")), Kind.FaultOfFile, Const.ScannedDirectory.UNREADABLE_FILE, false),
      (StorageException("/data/files is full"), Kind.NoFaultOfFile, DropCause.STORAGE, false),
      (QueryTimeoutException("canceling statement due to statement timeout"), Kind.NoFaultOfFile, E.UNKNOWN_FAILURE, false),
      (sqliteRefusal, Kind.FaultOfFile, E.UNKNOWN_FAILURE, false),
      (new SQLException("INSERT INTO asset failed", sqliteRefusal), Kind.FaultOfFile, E.UNKNOWN_FAILURE, false),
      (new SQLiteException("The disk is full", SQLiteErrorCode.SQLITE_FULL), Kind.NoFaultOfFile, E.UNKNOWN_FAILURE, false),
      (new PSQLException("A check refused the row", PSQLState.CHECK_VIOLATION), Kind.FaultOfFile, E.UNKNOWN_FAILURE, false),
      (new PSQLException("The connection was lost", PSQLState.CONNECTION_FAILURE), Kind.NoFaultOfFile, E.UNKNOWN_FAILURE, false),
      (new IllegalStateException("/secret/path"), Kind.FaultOfFile, E.UNKNOWN_FAILURE, false)
    )

    for ((failure, kind, reason, isExpected) <- causes) withClue(s"${failure.getClass.getSimpleName}: ") {
      val cause = DropCause.of(failure)
      (cause.failure, cause.kind, cause.reason, cause.isExpected) shouldBe (failure, kind, reason, isExpected)
    }
  }
}
