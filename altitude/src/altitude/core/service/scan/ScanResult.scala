package altitude.core.service.scan

/** How a scan of a directory ended */
enum ScanResult:
  /** This many files were handed to the import pipeline */
  case Scanned(offered: Int)

  /**
   * A scan was already running, the server is stopping, or the configuration changed since the scan read it, and the next scan
   * reads it again
   */
  case NotStarted

  /** Not scanned, for the reason: paused, destination lost, directory unavailable, removed, or its path changed */
  case Blocked(reason: String)
