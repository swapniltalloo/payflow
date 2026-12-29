# Stage 1: build the jar. Dependencies are downloaded in their own layer so code changes rebuild quickly.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src src
# Tests need Docker (Testcontainers), so CI runs them before this image is built.
RUN mvn -B -q package -DskipTests \
    && java -Djarmode=tools -jar target/payflow.jar extract --layers --destination extracted

# Stage 2: only a Java runtime and the application, running as a non-root user.
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN addgroup -S payflow && adduser -S payflow -G payflow
COPY --from=build /build/extracted/dependencies/ ./
COPY --from=build /build/extracted/spring-boot-loader/ ./
COPY --from=build /build/extracted/snapshot-dependencies/ ./
COPY --from=build /build/extracted/application/ ./
USER payflow
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70 -XX:+ExitOnOutOfMemoryError"
EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=5s --start-period=90s --retries=5 \
    CMD wget -qO- "http://127.0.0.1:${MANAGEMENT_SERVER_PORT:-${PORT:-8080}}/actuator/health/liveness" || exit 1
ENTRYPOINT ["java", "-jar", "payflow.jar"]
