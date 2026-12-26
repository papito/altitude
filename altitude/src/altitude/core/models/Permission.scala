package altitude.core.models

enum Permission(val bit: Int, val label: String):
  case Import extends Permission(0, "Import")
  case CurateOwn extends Permission(1, "Curate own")
  case CurateAll extends Permission(2, "Curate all")
  case Organize extends Permission(3, "Organize")
  case EditMetadata extends Permission(4, "Edit metadata")
  case ManageMetadata extends Permission(10, "Manage metadata")
  case CreateUsers extends Permission(5, "Create Users")
  case CreateGuests extends Permission(6, "Create Guests")
  case Recycle extends Permission(7, "Trash")
  case Purge extends Permission(8, "Purge")
  case EditImages extends Permission(9, "Edit images")

  def mask: Int = 1 << bit
