# Multi-stage build for reproducible startup.
#
# Wall time here is dominated by the Maven download, not by compilation: the
# dependency set is roughly 100 MB, and Maven Central measures ~140 kB/s from
# some networks, so a cold build spends ten minutes moving jars. Two things keep
# that off the rebuild path:
#   * /root/.m2/repository is a BuildKit cache mount, so it persists across
#     builds instead of dying with the intermediate stage;
#   * MAVEN_MIRROR lets a faster mirror be substituted without editing files.
# A rebuild after a source change therefore pays for compilation only.

FROM m.daocloud.io/docker.io/library/maven:3.9.9-eclipse-temurin-17 AS build
WORKDIR /workspace

ARG MAVEN_MIRROR=https://repo.maven.apache.org/maven2
RUN mkdir -p /root/.m2 && printf '%s\n' \
      '<settings>' \
      '  <mirrors>' \
      '    <mirror>' \
      '      <id>build-time-mirror</id>' \
      '      <mirrorOf>*</mirrorOf>' \
      "      <url>${MAVEN_MIRROR}</url>" \
      '    </mirror>' \
      '  </mirrors>' \
      '</settings>' > /root/.m2/settings.xml

COPY . .
# -Dmaven.test.skip (not -DskipTests) also skips test compilation, so the
# Testcontainers / JUnit part of the tree is never downloaded for an image that
# only ships the jar. Tests are run by `mvn verify`, not by the image build.
RUN --mount=type=cache,target=/root/.m2/repository,sharing=locked \
    mvn -B -Dmaven.test.skip=true -Dmaven.artifact.threads=8 package

FROM m.daocloud.io/docker.io/library/eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /workspace/app/target/app-1.0.0-SNAPSHOT.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
