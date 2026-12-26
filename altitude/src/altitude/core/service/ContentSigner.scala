package altitude.core.service

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object ContentSigner:
  private val ALGORITHM = "HmacSHA256"

class ContentSigner(key: Array[Byte]):
  private val keySpec = SecretKeySpec(key, ContentSigner.ALGORITHM)

  def sign(path: String, expiresAt: Instant): String =
    val exp = expiresAt.getEpochSecond.toString
    s"$path?exp=$exp&sig=${signature(path, exp)}"

  def verify(path: String, exp: String, sig: String, now: Instant): Boolean =
    exp.toLongOption.exists(
      expSeconds =>
        now.getEpochSecond < expSeconds &&
          // Constant-time: `==` stops at the first difference, so its timing would help to guess a signature
          MessageDigest.isEqual(signature(path, exp).getBytes(StandardCharsets.UTF_8), sig.getBytes(StandardCharsets.UTF_8)))

  private def signature(path: String, exp: String): String =
    // A Mac is not thread-safe: requests that shared one would get wrong signatures
    val mac = Mac.getInstance(ContentSigner.ALGORITHM)
    mac.init(keySpec)
    Base64.getUrlEncoder.withoutPadding.encodeToString(mac.doFinal(s"$path\n$exp".getBytes(StandardCharsets.UTF_8)))
