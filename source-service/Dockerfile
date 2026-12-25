# Multi-stage Dockerfile for Source Service using Java 21

FROM maven:3.9.9-eclipse-temurin-21-alpine AS builder
WORKDIR /build

COPY . .
RUN --mount=type=cache,target=/root/.m2 mvn -B -pl source-service -am package -DskipTests

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

RUN apk add --no-cache git \
    && addgroup -S appgroup && adduser -S appuser -G appgroup
USER appuser

COPY --from=builder /build/source-service/target/source-service-*.jar app.jar

ENV SERVER_PORT=8090
ENV JAVA_OPTS="-XX:+UseZGC -XX:+ZGenerational -XX:MaxRAMPercentage=75.0"

EXPOSE 8090

HEALTHCHECK --interval=30s --timeout=5s --start-period=30s --retries=3 \
  CMD wget --quiet --tries=1 --spider http://localhost:8090/actuator/health || exit 1

ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar app.jar"]
