# syntax=docker/dockerfile:1
# Multi-stage build: node builds the dashboard, the JDK builds the jar (with the dashboard inside), and the
# runtime is JRE-only, running as a non-root user.

FROM node:22-bookworm-slim AS web
WORKDIR /web
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY frontend/ .
RUN npm run build

FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
# Copy build scripts first so dependency resolution is cached separately from sources.
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle/ gradle/
COPY backend/build.gradle.kts backend/
RUN chmod +x gradlew && ./gradlew :backend:dependencies --no-daemon -q > /dev/null
COPY backend/src backend/src
COPY --from=web /web/dist frontend/dist
RUN ./gradlew :backend:bootJar -x test --no-daemon

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 tracker
COPY --from=build /src/backend/build/libs/llm-cost-tracker.jar /app/app.jar
USER tracker
EXPOSE 8080
HEALTHCHECK --interval=10s --timeout=5s --start-period=30s --retries=5 \
  CMD wget -qO- http://localhost:8080/actuator/health || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
