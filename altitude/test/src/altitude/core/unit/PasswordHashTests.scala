package altitude.core.unit

import altitude.test.TestContext
import org.scalatest.DoNotDiscover
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers.*

import altitude.core.util.PasswordHash

@DoNotDiscover class PasswordHashTests extends AnyFunSuite {

  test("A password is stored as a salted Argon2id hash that only that password matches") {

    /**
     * Setup:
     *
     * One password hashed twice.
     *
     * Assertions:
     *
     * Both hashes are Argon2id with 19 MiB of memory, 2 passes and 1 lane, and differ by their salt. Each matches the password,
     * is not outdated, and matches neither another case of the password nor an empty one.
     */
    val hashes = List.fill(2)(PasswordHash.of("Correct horse 1"))

    hashes.distinct.size shouldBe 2
    hashes.foreach {
      hash =>
        hash should startWith("$argon2id$v=19$m=19456,t=2,p=1$")
        PasswordHash.matches("Correct horse 1", hash) shouldBe true
        PasswordHash.isOutdated(hash) shouldBe false
        PasswordHash.matches("correct horse 1", hash) shouldBe false
        PasswordHash.matches("", hash) shouldBe false
    }
  }

  test("Every character of a long non-ASCII password counts") {

    /**
     * Setup:
     *
     * The hash of a password of 50 two-byte characters, the longest an account may have.
     *
     * Assertions:
     *
     * A password that differs in the last character alone does not match, although the first 72 bytes, all that bcrypt reads, are
     * the same.
     */
    val hash = PasswordHash.of("ж" * 50)

    PasswordHash.matches("ж" * 50, hash) shouldBe true
    PasswordHash.matches("ж" * 49 + "з", hash) shouldBe false
  }

  test("Hashes of the Argon2 reference implementation match at the cost they carry") {

    /**
     * Setup:
     *
     * Two test vectors of the reference implementation (`src/test.c` of phc-winner-argon2), with 1 and 2 lanes.
     *
     * Assertions:
     *
     * Each matches its password and no other, and is outdated, since its cost is not today's.
     */
    List(
      "$argon2id$v=19$m=256,t=2,p=1$c29tZXNhbHQ$nf65EOgLrQMR/uIPnA4rEsF5h7TKyQwu9U1bMCHGi/4",
      "$argon2id$v=19$m=256,t=2,p=2$c29tZXNhbHQ$bQk8UB/VmZZF4Oo79iDXuL5/0ttZwg2f/5U52iv1cDc"
    ).foreach {
      hash =>
        PasswordHash.matches("password", hash) shouldBe true
        PasswordHash.matches("passwore", hash) shouldBe false
        PasswordHash.isOutdated(hash) shouldBe true
    }
  }

  test("A bcrypt hash matches its password and is outdated") {

    /**
     * Setup:
     *
     * Hashes that jBCrypt 0.4 made of an ASCII and of a non-ASCII password.
     *
     * Assertions:
     *
     * Each matches its password, no other and no empty one, and is outdated.
     */
    List(
      TestContext.USER_PASSWORD -> TestContext.USER_PASSWORD_BCRYPT,
      "пароль-Пароль" -> "$2a$10$FmYrDdqD06IMvCYFYc62LuV6196aS2ijrCqQKhOM2WgscxPsoLQnC"
    ).foreach {
      (password, hash) =>
        PasswordHash.matches(password, hash) shouldBe true
        PasswordHash.matches(password + "x", hash) shouldBe false
        PasswordHash.matches("", hash) shouldBe false
        PasswordHash.isOutdated(hash) shouldBe true
    }
  }
}
