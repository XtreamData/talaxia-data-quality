# What this image is built from (VERSION, Git commit and tag, build time), from the whole repository ("repo",
# given by docker-compose.yml)
FROM alpine:3.20 AS version
COPY --from=repo VERSION .git/HEAD .git/packed-ref[s] /repo/
COPY --from=repo .git/refs /repo/refs
COPY --from=repo scripts/version-info.sh /version-info.sh
RUN sh /version-info.sh /repo /version.json

# Build stage: compile and package the server (tests run in CI, not in the image build).
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src ./src
RUN mvn -B -q -DskipTests package

# Runtime stage. The data folder (dq.db, secret.key, drivers/, backups/) is a volume, made here so it belongs to the
# server's user.
FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 --home-dir /var/lib/talaxia-dq talaxia \
 && mkdir -p /var/lib/talaxia-dq && chown talaxia /var/lib/talaxia-dq
WORKDIR /app
COPY --from=build /src/target/talaxia-dq-server-*.jar /app/talaxia-dq-server.jar
COPY --from=version /version.json /app/version.json
USER talaxia
ENV TALAXIA_VERSION_FILE=/app/version.json \
    TALAXIA_DQ_DATA=/var/lib/talaxia-dq
VOLUME /var/lib/talaxia-dq
EXPOSE 8082
ENTRYPOINT ["java", "-jar", "/app/talaxia-dq-server.jar"]
