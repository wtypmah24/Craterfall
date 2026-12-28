# Stage 1: Build
FROM debian:trixie-slim AS builder

WORKDIR /workspace

RUN apt-get update \
    && apt-get install -y --no-install-recommends \
       maven \
       openjdk-21-jdk \
       ca-certificates \
    && rm -rf /var/lib/apt/lists/*

COPY pom.xml ./
COPY craterfall-engine ./craterfall-engine
COPY frontend ./frontend
COPY backend ./backend

RUN mvn -B clean package -DskipTests

# Stage 2: Runtime
FROM debian:trixie-slim

WORKDIR /app

RUN apt-get update \
    && apt-get install -y --no-install-recommends \
       openjdk-21-jre-headless \
    && rm -rf /var/lib/apt/lists/*

COPY --from=builder /workspace/backend/target/craterfall.jar app.jar

ENV PORT=8084
ENV SERVER_PORT=8084
ENV CRATERFALL_ALLOWED_ORIGINS=*

EXPOSE 8084

ENTRYPOINT ["java", "-jar", "app.jar"]
