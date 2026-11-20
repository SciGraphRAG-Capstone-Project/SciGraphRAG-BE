# syntax=docker/dockerfile:1
FROM maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY pom.xml .
COPY src ./src
RUN mvn -B -DskipTests package

FROM eclipse-temurin:21.0.8_9-jre
RUN groupadd --system scigraphrag && useradd --system --gid scigraphrag --create-home scigraphrag
WORKDIR /app
COPY --from=build /workspace/target/gateway-service-0.0.1-SNAPSHOT.jar /app/app.jar
USER scigraphrag
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
