# Multi-stage Dockerfile for the High-Precision Bond Pricing Engine (Java 21)
FROM eclipse-temurin:21.0.13_9-jdk-noble AS builder
WORKDIR /build

# Pre-cache Maven wrapper and dependencies so subsequent offline builds are fast.
COPY mvnw ./
COPY .mvn ./.mvn
COPY pom.xml ./
RUN chmod +x mvnw && ./mvnw -B dependency:go-offline

COPY src ./src
COPY tests ./tests
COPY data ./data
COPY web ./web
RUN ./mvnw -B package -DskipTests

FROM eclipse-temurin:21.0.13_9-jre-noble AS runtime
WORKDIR /app
COPY --from=builder /build/target/bond-engine.jar /app/bond-engine.jar
COPY --from=builder /build/data /app/data
COPY --from=builder /build/web /app/web
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/bond-engine.jar"]
