# syntax=docker/dockerfile:1
FROM maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY pom.xml .
COPY src ./src
RUN --mount=type=cache,id=core-maven-cache,target=/root/.m2 \
    sed -i 's/\r$//' pom.xml \
    && find src -type f -name '*.java' -exec sed -i 's/\r$//' {} + \
    && mvn -B -Dmaven.test.skip=true package

FROM eclipse-temurin:21.0.8_9-jre
RUN groupadd --system scigraphrag && useradd --system --gid scigraphrag --create-home scigraphrag
WORKDIR /app
COPY --from=build /workspace/target/core-service-0.0.1-SNAPSHOT.jar /app/app.jar
USER scigraphrag
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
