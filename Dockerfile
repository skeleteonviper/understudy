# syntax=docker/dockerfile:1

# Container image of the Understudy service.
#   docker build -t understudy:local .
# or, together with a local Camunda 8.10:  docker compose -f docker/docker-compose.yaml --profile app up -d

# ---- Build: compile and package understudy-app (tests run in CI, not in the image build) ----
# The jar is the same on every CPU architecture, so a multi-arch build compiles it once, natively.
FROM --platform=$BUILDPLATFORM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
# The reactor reads every module's pom, so the demo pom is needed even though only the app is built.
COPY pom.xml .
COPY understudy-app/pom.xml understudy-app/
COPY understudy-demo/pom.xml understudy-demo/
COPY understudy-bank/pom.xml understudy-bank/
COPY understudy-app/src/main understudy-app/src/main
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -q -pl understudy-app -am package -DskipTests \
 && cp understudy-app/target/understudy-app-*.jar app.jar \
 && java -Djarmode=tools -jar app.jar extract --destination extracted

# ---- Runtime: JRE only, non-root, dependencies and application code in separate layers ----
FROM eclipse-temurin:21-jre
RUN groupadd --system --gid 10001 understudy \
 && useradd --system --uid 10001 --gid understudy --no-create-home understudy \
 && mkdir -p /app/data \
 && chown understudy:understudy /app/data
WORKDIR /app
# Libraries (rarely change) in their own layer before the application jar, so rebuilds after a
# code change stay small. This is Spring Boot's recommended extracted layout.
COPY --from=build /build/extracted/lib/ lib/
COPY --from=build /build/extracted/app.jar app.jar
USER understudy
# Only used by the trial profile "h2"; the standard database is PostgreSQL.
VOLUME /app/data
EXPOSE 8090
# Size the heap from the container's memory limit instead of the host's.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
HEALTHCHECK --interval=10s --timeout=3s --start-period=60s --retries=5 \
  CMD bash -c 'exec 3<>/dev/tcp/127.0.0.1/8090 && printf "GET /actuator/health HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n" >&3 && head -n 1 <&3 | grep -q " 200 "'
ENTRYPOINT ["java", "-jar", "app.jar"]
