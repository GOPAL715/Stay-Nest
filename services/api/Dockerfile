# ===== Build Stage =====
FROM maven:3.9-eclipse-temurin-25-alpine AS builder
WORKDIR /app

# Cache dependencies separately from source code
COPY pom.xml .
RUN mvn dependency:resolve -q

COPY src ./src
RUN mvn clean package -Dmaven.test.skip=true -q

# ===== Run Stage =====
# glibc (Ubuntu) runtime instead of Alpine/musl: musl's resolver stalls for
# minutes on "@LocalHost()" lookups inside Render's network namespace, which
# hung Tomcat startup after the datasource connected (deploys timed out with
# the app stuck right after Spring MVC initialization).
FROM eclipse-temurin:25-jre
WORKDIR /app

RUN apt-get update \
 && apt-get install -y --no-install-recommends wget \
 && rm -rf /var/lib/apt/lists/* \
 && groupadd -r staynest \
 && useradd -r -g staynest staynest

COPY --from=builder /app/target/api-1.0.0.jar app.jar

RUN chown staynest:staynest app.jar
USER staynest

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=10s --start-period=60s --retries=3 \
  CMD wget -qO- http://localhost:${PORT:-8080}/actuator/health || exit 1

ENTRYPOINT ["java", \
  "-XX:+UseContainerSupport", \
  "-XX:MaxRAMPercentage=75.0", \
  "-Djava.security.egd=file:/dev/./urandom", \
  "-Djava.net.preferIPv4Stack=true", \
  "-jar", "app.jar"]
