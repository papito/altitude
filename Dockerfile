FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk-noble AS lib
WORKDIR /src
COPY mill build.mill ./
COPY altitude altitude
# A Mill daemon would outlive the task, and the files it leaves in the cache mount break the next build.
# Mill keeps the generated source of a deleted template, which may no longer compile, hence the rm.
RUN --mount=type=cache,id=altitude-coursier,target=/root/.cache/coursier \
    --mount=type=cache,id=altitude-mill-launcher,target=/root/.cache/mill \
    --mount=type=cache,id=altitude-mill-out,target=/src/out,sharing=locked \
    rm -rf out/altitude/compileTwirl.* \
    && ./mill --no-daemon altitude.distLib \
    && mkdir /dist \
    && cp -a out/altitude/distLib.dest/. /dist/

FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk-noble AS native
WORKDIR /src
COPY mill build.mill ./
COPY altitude/resources/sqlite-vector altitude/resources/sqlite-vector
ARG TARGETARCH
RUN --mount=type=cache,id=altitude-coursier,target=/root/.cache/coursier \
    --mount=type=cache,id=altitude-mill-launcher,target=/root/.cache/mill \
    --mount=type=cache,id=altitude-mill-out,target=/src/out,sharing=locked \
    case "$TARGETARCH" in \
        amd64) platform=linux-x86_64 ;; \
        arm64) platform=linux-arm64 ;; \
        *) echo "Altitude has no image for $TARGETARCH: linux/amd64 and linux/arm64 alone" >&2; exit 1 ;; \
    esac \
    && ALTITUDE_PLATFORM="$platform" ./mill --no-daemon altitude.distNative \
    && mkdir /dist \
    && cp -a out/altitude/distNative.dest/. /dist/

FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk-noble AS volumes
RUN mkdir -p /volumes/data/db /volumes/models

FROM eclipse-temurin:21-jre-noble

# bytedeco's OpenCV links GTK 2, and its FFmpeg ALSA and XCB: they do not load without them
RUN apt-get update \
    && apt-get install -y --no-install-recommends libgtk2.0-0t64 libasound2t64 libxcb1 libxcb-shm0 \
    && rm -rf /var/lib/apt/lists/*

# A new named volume takes the owner of the image's folder: without these, UID 1000 could not write to it
COPY --from=volumes --chown=1000:1000 /volumes/ /

COPY --from=lib /dist/lib /app/lib
COPY --from=native /dist/native /app/native
COPY --from=native /dist/jvm-options /app/jvm-options
COPY --from=lib /dist/altitude.jar /app/altitude.jar

USER 1000:1000

# LD_LIBRARY_PATH: bytedeco's libraries link each other by bare name, which java.library.path does not resolve
ENV ALTITUDE_HOST=0.0.0.0 \
    ALTITUDE_DATA_DIR=/data \
    ALTITUDE_MODELS_DIR=/models \
    LD_LIBRARY_PATH=/app/native \
    ORT_DISABLE_TELEMETRY=1

VOLUME /data /models

EXPOSE 8080

HEALTHCHECK --start-period=15m --start-interval=5s \
    CMD curl -fsS -o /dev/null "http://localhost:${ALTITUDE_PORT:-8080}/api/health" || exit 1

ENTRYPOINT ["java", "@/app/jvm-options", "-Daltitude.env=prod", \
    "-XX:+ExitOnOutOfMemoryError", "-XX:+ErrorFileToStderr", \
    "-Djava.io.tmpdir=/tmp/altitude", "-Daltitude.tmpdir.own=true", \
    "-cp", "/app/altitude.jar:/app/lib/*", "altitude.core.App"]
