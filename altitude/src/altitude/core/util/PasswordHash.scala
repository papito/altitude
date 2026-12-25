package altitude.core.util

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.Semaphore
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.generators.OpenBSDBCrypt
import org.bouncycastle.crypto.params.Argon2Parameters

/**
 * The hash an account's password is stored as: Argon2id, written as `$argon2id$v=19$m=…,t=…,p=…$salt$hash`. It carries its cost,
 * so a hash of another cost still matches. So does a bcrypt hash, which older accounts have.
 */
object PasswordHash:
  // The minimum that OWASP's Password Storage Cheat Sheet asks of Argon2id: 19 MiB of memory, 2 passes, 1 lane
  private val MEMORY_KIB = 19456
  private val ITERATIONS = 2
  private val PARALLELISM = 1
  private val SALT_BYTES = 16
  private val HASH_BYTES = 32

  private val CURRENT_PREFIX = s"$$argon2id$$v=19$$m=$MEMORY_KIB,t=$ITERATIONS,p=$PARALLELISM$$"
  private val Argon2id = """\$argon2id\$v=19\$m=(\d+),t=(\d+),p=(\d+)\$([^$]+)\$([^$]+)""".r

  private val random = SecureRandom()

  // Anyone can have a password hashed by trying to log in. Without a limit, a flood of logins would take 19 MiB for each request
  // thread
  private val slots = Semaphore(math.min(4, Runtime.getRuntime.availableProcessors), true)

  /** The hash of a password nobody has, for a check that takes as long as an account's */
  val OF_NOBODY: String = of(UUID.randomUUID.toString)

  def of(password: String): String =
    val salt = new Array[Byte](SALT_BYTES)
    random.nextBytes(salt)
    val hash = argon2id(password, salt, MEMORY_KIB, ITERATIONS, PARALLELISM, HASH_BYTES)
    val base64 = Base64.getEncoder.withoutPadding
    s"$CURRENT_PREFIX${base64.encodeToString(salt)}$$${base64.encodeToString(hash)}"

  def matches(password: String, stored: String): Boolean = stored match
    case Argon2id(memory, iterations, parallelism, salt, hash) =>
      val expected = Base64.getDecoder.decode(hash)
      val actual =
        argon2id(password, Base64.getDecoder.decode(salt), memory.toInt, iterations.toInt, parallelism.toInt, expected.length)
      MessageDigest.isEqual(expected, actual)
    case bcrypt => OpenBSDBCrypt.checkPassword(bcrypt, password.getBytes(StandardCharsets.UTF_8))

  /** Whether the algorithm or the cost of `stored` is not the one that [[of]] uses */
  def isOutdated(stored: String): Boolean = !stored.startsWith(CURRENT_PREFIX)

  private def argon2id(
      password: String,
      salt: Array[Byte],
      memoryKib: Int,
      iterations: Int,
      parallelism: Int,
      length: Int): Array[Byte] =
    val generator = Argon2BytesGenerator()
    generator.init(
      Argon2Parameters
        .Builder(Argon2Parameters.ARGON2_id)
        .withVersion(Argon2Parameters.ARGON2_VERSION_13)
        .withMemoryAsKB(memoryKib)
        .withIterations(iterations)
        .withParallelism(parallelism)
        .withSalt(salt)
        .build())
    val hash = new Array[Byte](length)
    slots.acquireUninterruptibly()
    try generator.generateBytes(password.getBytes(StandardCharsets.UTF_8), hash): Unit
    finally slots.release()
    hash
