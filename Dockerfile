# ── Stage 1: Build ──────────────────────────────────────────────────────────
FROM eclipse-temurin:21-jdk-jammy AS build

WORKDIR /workspace

# Copy pom.xml first for layer caching
COPY pom.xml .
RUN mvn -B dependency:go-offline -q 2>/dev/null || true

# Copy source and build
COPY src ./src
RUN mvn -B package -DskipTests -q

# ── Stage 2: Runtime ─────────────────────────────────────────────────────────
FROM eclipse-temurin:21-jre-jammy AS runtime

# Non-root user for security
RUN groupadd --system ajfhir && useradd --system --gid ajfhir ajfhir

WORKDIR /app

# Copy the fat JAR from build stage
COPY --from=build /workspace/target/ajfhir-consent-manager-*.jar app.jar

# Health check — Spring Boot Actuator
# wget is available in eclipse-temurin:21-jre-jammy; curl is not
HEALTHCHECK --interval=30s --timeout=10s --start-period=60s --retries=3 \
  CMD wget -qO- http://localhost:8082/actuator/health | grep -q '"status":"UP"' || exit 1

USER ajfhir
EXPOSE 8082

# JVM flags optimised for containers
ENV JAVA_OPTS="\
  -XX:+UseContainerSupport \
  -XX:MaxRAMPercentage=75.0 \
  -XX:+UseG1GC \
  -Djava.security.egd=file:/dev/./urandom \
  -Dspring.profiles.active=prod"

ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar app.jar"]
