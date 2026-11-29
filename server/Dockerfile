FROM ghcr.io/cirruslabs/android-sdk:36 AS build

WORKDIR /workspace
COPY . .
RUN ./gradlew --no-daemon :server:installDist

# Package corpus text and exact opening keys. No model downloads or embedding passes are needed.
RUN COACH_CORPUS_DIR=/workspace/server/corpus \
    COACH_CORPUS_INDEX=/workspace/corpus-index.bin \
    java -cp "server/build/install/server/lib/*" com.example.coachserver.BuildCorpusIndexMain

FROM eclipse-temurin:21-jre-jammy

RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates curl \
    && rm -rf /var/lib/apt/lists/*

ENV PORT=8080

WORKDIR /opt/coach-server
COPY --from=build /workspace/server/build/install/server/ ./
# A missing, stale-format or truncated corpus refuses to boot instead of serving an empty index.
COPY --from=build /workspace/corpus-index.bin ./corpus-index.bin

EXPOSE 8080
ENTRYPOINT ["bin/server"]
