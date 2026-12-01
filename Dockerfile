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

# spring.application.name=artifa, artifactId artifa -> artifa-0.0.1-SNAPSHOT.jar
COPY --from=build /app/target/artifa-0.0.1-SNAPSHOT.jar app.jar

# Spring Boot default HTTP port
EXPOSE 8080

ENTRYPOINT ["java", "-jar", "app.jar"]
