# One Free Render service: Angular served by the same JVM as the API.
FROM node:24-bookworm-slim AS web
WORKDIR /frontend
COPY frontend/package*.json ./
RUN npm ci
COPY frontend/ ./
RUN npm run build

FROM maven:3.9.12-eclipse-temurin-21 AS build
WORKDIR /src
COPY backend/pom.xml .
COPY backend/src src
COPY --from=web /frontend/dist/dafqora/browser/ ./src/main/resources/static/
RUN mvn -B -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build --chown=10001:10001 /src/target/*-SNAPSHOT.jar /app/service.jar
USER 10001:10001
ENV SPRING_PROFILES_ACTIVE=production DB_POOL_MAX=4 DB_POOL_MIN=0 JAVA_TOOL_OPTIONS="-Xms64m -Xmx230m -XX:MaxMetaspaceSize=150m -XX:ReservedCodeCacheSize=30m -Xss384k -XX:+ExitOnOutOfMemoryError"
EXPOSE 10000
ENTRYPOINT ["java", "-jar", "/app/service.jar"]
