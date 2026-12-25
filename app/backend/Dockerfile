# Maven 3.9.16 on Temurin 25 (the current Java LTS as of 2026-09-25 — check before assuming it
# still is) on Ubuntu noble. Pinned to concrete versions so builds stay reproducible;
# .github/workflows/scan.yml checks it for critical vulnerabilities.

# Empty, unless CI puts its cached downloads here (.github/compose.maven-cache.yml).
FROM scratch AS maven-repository

FROM maven:3.9.16-eclipse-temurin-25-noble

# Run as a non-root user whose UID matches the host's first user, so files written to
# bind mounts belong to you rather than to root.
#
# Two things are noble-specific. This is Ubuntu, not Alpine, so it is useradd/groupadd
# rather than BusyBox adduser/addgroup. And Ubuntu 24.04 ships a default `ubuntu` user
# already holding UID 1000, which has to go before cka can take it.
RUN userdel -r ubuntu \
 && groupadd -g 1000 cka \
 && useradd -u 1000 -g cka -m -s /bin/bash cka \
 && mkdir -p /app /data/vault /data/db \
 && chown -R cka:cka /app /data

USER cka
WORKDIR /app

# The base image points MAVEN_CONFIG at /root/.m2, which a non-root user cannot write;
# left alone it warns on every container start.
ENV MAVEN_CONFIG=/home/cka/.m2

# pom.xml first: dependency resolution is the expensive layer, and it should only be
# invalidated by a dependency change, not by every edit to a source file.
COPY --chown=cka:cka pom.xml .
COPY --chown=cka:cka .mvn .mvn
COPY --chown=cka:cka --from=maven-repository / /home/cka/.m2/repository/
RUN mvn -B dependency:go-offline

COPY --chown=cka:cka src ./src

# 8080 application, 5005 JVM debugger. EXPOSE documents; compose publishes.
EXPOSE 8080 5005

ENV SERVER_PORT=8080

# suspend=n so the app boots without waiting for a debugger; address=*:5005 because
# the JDK binds the agent to localhost otherwise, unreachable from outside.
# --enable-native-access=ALL-UNNAMED: the SQLite driver loads a native library, which JDK 24+
# warns about on every start and will block outright in a later release. It belongs on this line
# rather than in the pom's spring-boot plugin configuration, because -Dspring-boot.run.jvmArguments
# on the command line replaces that configuration rather than adding to it.
CMD ["mvn", "spring-boot:run", "-Dspring-boot.run.jvmArguments=-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=*:5005 --enable-native-access=ALL-UNNAMED"]
