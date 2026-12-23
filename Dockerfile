FROM eclipse-temurin:25-jdk-noble AS build
WORKDIR /src
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
RUN ./gradlew --no-daemon dependencies > /dev/null
COPY src src
# Tests run in CI's verify job (they need Docker for Testcontainers).
RUN ./gradlew --no-daemon bootJar

# Distroless: no shell, no package manager; runs as the nonroot user (65532).
FROM gcr.io/distroless/java25-debian13:nonroot
COPY --from=build /src/build/libs/app.jar /app/app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
