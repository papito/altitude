package altitude.core.service.scan

enum ScanResult:
  case Scanned(offered: Int)

  case NotStarted

  case Blocked(reason: String)
