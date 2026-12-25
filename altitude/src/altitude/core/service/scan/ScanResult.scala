package altitude.core.service.scan

enum ScanResult:
  /** This many files were handed to the import pipeline */
  case Scanned(offered: Int)

  /**
   * A scan was already running, the server is stopping or has Import off, or the configuration changed since the scan read it,
   * and the next scan reads it again
   */
  case NotStarted

  /** Not scanned, for the reason: paused, destination lost, directory unavailable, removed, or its path changed */
  case Blocked(reason: String)
