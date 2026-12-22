package altitude.core.models

import altitude.core.util.JsonCodec

/** The kind of an account, stored and carried in the login token by its name. `description` is its one-line summary in the UI. */
enum AccountType(val description: String):
  case Admin extends AccountType("Full access to all Libraries, accounts and Settings")
  case User extends AccountType("Access based on the Permissions assigned in each Library")
  case Guest extends AccountType("Read-only access to shared Libraries")

object AccountType:
  given JsonCodec.ReadWriter[AccountType] = JsonCodec
    .readwriter[String]
    .bimap(
      _.toString,
      AccountType.valueOf(_)
    )
