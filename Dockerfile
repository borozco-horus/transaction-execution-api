# syntax=docker/dockerfile:1
# Base images are pinned by multi-platform index digest; the tag is kept for readability (ADR 0003).

FROM eclipse-temurin:25-jdk-noble@sha256:4ddc1a8bdaf283421df5487411aff10b797ccf1e06a339041005114c8f489b5c AS build
# Without unzip, mvnw downloads the .tar.gz distribution, which fails the zip's distributionSha256Sum.
RUN apt-get update && apt-get install -y --no-install-recommends unzip && rm -rf /var/lib/apt/lists/*
WORKDIR /workspace
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q dependency:go-offline
COPY src/ src/
# Tests need Docker (Testcontainers) and run in scripts/verify.sh and CI, not in the image build.
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q -Dmaven.test.skip=true package \
    && cp target/transaction-execution-api-*.jar /workspace/app.jar

FROM eclipse-temurin:25-jre-noble@sha256:f3dd0838e69b881cc382237d5901e74ae3705b1056ad964b2e0e523b174fef99
RUN groupadd --system app && useradd --system --gid app --no-create-home --shell /usr/sbin/nologin app
WORKDIR /app
COPY --from=build --chown=root:root --chmod=0444 /workspace/app.jar app.jar
USER app
EXPOSE 8080
# Configuration comes only from the environment at run time: DB_URL, DB_USERNAME, DB_PASSWORD, PROVIDER_BASE_URL.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
