# syntax=docker/dockerfile:1

# ---- Build: Eclipse Temurin JDK 25 (matches pom.xml java.version=25) ----
FROM eclipse-temurin:25-jdk AS build
WORKDIR /app

# Cache dependencies: only re-downloaded when the pom changes.
# Versions are frozen in pom.xml, so this layer is stable.
COPY .mvn/ .mvn/
COPY mvnw mvnw.cmd ./
COPY pom.xml ./
RUN ./mvnw -q -B dependency:go-offline

# Build (tests skipped: run them in CI, not inside the image build)
COPY src/ src/
RUN ./mvnw -q -B package -DskipTests

# ---- Runtime: Eclipse Temurin JRE 25, slim final image ----
FROM eclipse-temurin:25-jre AS runtime
WORKDIR /app

# spring.application.name=artifacts-client, artifactId+version -> artifacts-client-2.0.0.jar
COPY --from=build /app/target/artifacts-client-2.0.0.jar app.jar

# Spring Boot default HTTP port
EXPOSE 8080

# sh -c so the container honours the JAVA_OPTS env var (docker-compose sets
# -Xmx2g -Xms1g); exec makes java PID 1 so signals reach it directly.
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar"]
