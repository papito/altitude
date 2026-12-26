package altitude.core

object SystemLibraries:

  private val LINKED =
    Seq("libgtk", "libgdk", "libcairo", "libpango", "libatk", "libglib", "libgobject", "libasound", "libxcb", "libX11")

  val DEBIAN_PACKAGES = "libgtk2.0-0 libasound2 libxcb1 libxcb-shm0"

  val DEBIAN_T64_PACKAGES = "libgtk2.0-0t64 libasound2t64 libxcb1 libxcb-shm0"

  def missingFrom(failure: Throwable, osName: String): Option[String] =
    if !osName.toLowerCase.startsWith("linux") then None
    else
      Iterator
        .iterate(failure)(_.getCause)
        .takeWhile(_ != null)
        // A cause chain can loop back on itself.
        .take(20)
        .collectFirst {
          case error
              if Option(error.getMessage).exists(
                message =>
                  // After a class fails to initialize, later errors carry the original only as text in a message.
                  (error.isInstanceOf[UnsatisfiedLinkError] || message.contains(classOf[UnsatisfiedLinkError].getName)) &&
                    LINKED.exists(message.contains)) =>
            s"${error.getMessage.stripSuffix(".")}. OpenCV and FFmpeg need GTK 2, ALSA and XCB, which this system does not " +
              s"have: on Debian or Ubuntu, install $DEBIAN_PACKAGES (on Ubuntu 24.04, Debian 13 and later: $DEBIAN_T64_PACKAGES)"
        }
