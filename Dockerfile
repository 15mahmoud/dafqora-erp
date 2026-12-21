# SnapDeploy Small permits a two-stage build. Keep tooling out of the runtime image.
FROM maven:3.9.12-eclipse-temurin-21 AS build
ARG TARGETARCH
RUN set -eux; \
    case "${TARGETARCH:-amd64}" in \
      amd64) node_arch=x64; node_sha=e798599612f4bb71333a3397ab0d095fd62214e115aea45aa858a145fc72d67e ;; \
      arm64) node_arch=arm64; node_sha=aa881151bd0f9f154a0424dd60a72e9ce10672619121658c278a24327ef46831 ;; \
      *) echo "Unsupported architecture: ${TARGETARCH}" >&2; exit 1 ;; \
    esac; \
    apt-get update; \
    apt-get install -y --no-install-recommends ca-certificates curl xz-utils; \
    rm -rf /var/lib/apt/lists/*; \
    curl -fsSLo /tmp/node.tar.xz "https://nodejs.org/dist/v24.13.0/node-v24.13.0-linux-${node_arch}.tar.xz"; \
    echo "${node_sha}  /tmp/node.tar.xz" | sha256sum -c -; \
    tar -xJf /tmp/node.tar.xz -C /usr/local --strip-components=1; \
    rm /tmp/node.tar.xz
WORKDIR /frontend
COPY frontend/package*.json ./
RUN npm ci
COPY frontend/ ./
RUN npm run build
WORKDIR /src
COPY backend/pom.xml .
COPY backend/src src
RUN mkdir -p src/main/resources/static && cp -a /frontend/dist/dafqora/browser/. src/main/resources/static/ && mvn -B -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build --chown=10001:10001 /src/target/*-SNAPSHOT.jar /app/service.jar
USER 10001:10001
ENV SPRING_PROFILES_ACTIVE=production DB_POOL_MAX=4 DB_POOL_MIN=0 JAVA_TOOL_OPTIONS="-Xms64m -Xmx230m -XX:MaxMetaspaceSize=150m -XX:ReservedCodeCacheSize=30m -Xss384k -XX:+ExitOnOutOfMemoryError"
EXPOSE 10000
ENTRYPOINT ["java", "-jar", "/app/service.jar"]
