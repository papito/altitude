package altitude.core.service

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDateTime
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

import scala.util.Try

import altitude.core.models.Memberships
import altitude.core.models.Restoration

object UndoSigner:
  private val ALGORITHM = "HmacSHA256"

  // Derives this signer's key from the instance's, so a token's signature is never a content URL's, nor the reverse
  private val PURPOSE = "curation-undo"

  // The payload's keys
  private val REPOSITORY_ID = "repositoryId"
  private val ACCOUNT_ID = "accountId"
  private val EXPIRES_AT = "expiresAt"
  private val ASSET_IDS = "assetIds"
  private val SEQUENCE_OF = "sequenceOf"
  private val ALBUMS = "albums"
  private val LOCATIONS = "locations"
  private val RECYCLED_AT = "recycledAt"

/**
 * Seals a [[Restoration]] into a token the client holds as its Undo and posts back to the reopen, so the reopen puts back what
 * the resolve or the recycling did and nothing a client adds: no frame that was in the trash before it, no Sequence it did not
 * clear, no membership it did not remove. The token is `<payload>.<signature>`, both Base64url: the payload is JSON naming the
 * Library, the account and the moment it expires beside the Restoration, and the signature is HMAC-SHA256 of the payload's text
 * under a key derived from the instance's signing key, persisted, so a token survives a restart.
 */
class UndoSigner(signingKey: Array[Byte]):
  import UndoSigner.*

  private val keySpec =
    val mac = Mac.getInstance(ALGORITHM)
    mac.init(SecretKeySpec(signingKey, ALGORITHM))
    SecretKeySpec(mac.doFinal(PURPOSE.getBytes(StandardCharsets.UTF_8)), ALGORITHM)

  def seal(restoration: Restoration, repositoryId: String, accountId: String, expiresAt: Instant): String =
    val payload = ujson.Obj(
      REPOSITORY_ID -> repositoryId,
      ACCOUNT_ID -> accountId,
      EXPIRES_AT -> expiresAt.getEpochSecond.toDouble,
      ASSET_IDS -> ids(restoration.assetIds),
      SEQUENCE_OF -> ujson.Obj.from(
        restoration.sequenceOf.toList.sorted.map((pick, sequenceId) => pick -> ujson.Str(sequenceId))),
      ALBUMS -> groups(restoration.memberships.albums),
      LOCATIONS -> groups(restoration.memberships.locations),
      RECYCLED_AT -> restoration.recycledAt.fold[ujson.Value](ujson.Null)(at => ujson.Str(at.toString))
    )
    val encoded = Base64.getUrlEncoder.withoutPadding.encodeToString(ujson.write(payload).getBytes(StandardCharsets.UTF_8))
    s"$encoded.${signature(encoded)}"

  /**
   * The Restoration the token seals, when this signer sealed it for this Library and account and it has not expired. The
   * signature is checked before the payload is read, and compared in constant time, as a content URL's is.
   */
  def open(token: String, repositoryId: String, accountId: String, now: Instant): Option[Restoration] =
    token.split('.') match
      case Array(encoded, sig)
          if MessageDigest.isEqual(signature(encoded).getBytes(StandardCharsets.UTF_8), sig.getBytes(StandardCharsets.UTF_8)) =>
        Try {
          val payload = ujson.read(new String(Base64.getUrlDecoder.decode(encoded), StandardCharsets.UTF_8)).obj
          Option.when(
            payload(REPOSITORY_ID).str == repositoryId && payload(ACCOUNT_ID).str == accountId &&
              now.getEpochSecond < payload(EXPIRES_AT).num.toLong) {
            Restoration(
              assetIds = payload(ASSET_IDS).arr.map(_.str).toSet,
              sequenceOf = payload(SEQUENCE_OF).obj.toMap.map((pick, sequenceId) => pick -> sequenceId.str),
              memberships = Memberships(groupsOf(payload(ALBUMS)), groupsOf(payload(LOCATIONS))),
              recycledAt = payload(RECYCLED_AT).strOpt.map(LocalDateTime.parse)
            )
          }
        }.toOption.flatten
      case _ => None

  private def ids(assetIds: Set[String]): ujson.Arr = ujson.Arr.from(assetIds.toList.sorted.map(ujson.Str(_)))

  private def groups(members: Map[String, Set[String]]): ujson.Obj =
    ujson.Obj.from(members.toList.sortBy(_._1).map((groupId, assetIds) => groupId -> ids(assetIds)))

  private def groupsOf(json: ujson.Value): Map[String, Set[String]] =
    json.obj.toMap.map((groupId, assetIds) => groupId -> assetIds.arr.map(_.str).toSet)

  // A Mac is not thread-safe, so every call gets its own
  private def signature(encoded: String): String =
    val mac = Mac.getInstance(ALGORITHM)
    mac.init(keySpec)
    Base64.getUrlEncoder.withoutPadding.encodeToString(mac.doFinal(encoded.getBytes(StandardCharsets.UTF_8)))
