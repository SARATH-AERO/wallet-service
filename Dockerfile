# ============================================================================
# Stage 1: Build & Package JAR with Maven
# ============================================================================
FROM maven:3.9.9-eclipse-temurin-17-alpine AS builder
WORKDIR /build

# Copy pom.xml first to leverage Docker layer caching for dependencies
COPY pom.xml .
RUN mvn dependency:go-offline -B

# Copy source and build the executable Spring Boot fat JAR
COPY src ./src
RUN mvn clean package -DskipTests -B

# ============================================================================
# Stage 2: Slim Non-Root JRE 17 Runtime
# ============================================================================
FROM eclipse-temurin:17-jre-alpine
WORKDIR /app

# Create a dedicated non-root system user & group
RUN addgroup -S appgroup && adduser -S appuser -G appgroup

# Copy built JAR from builder stage
COPY --from=builder /build/target/*.jar app.jar
RUN chown appuser:appgroup app.jar

USER appuser

EXPOSE 8080

# Container-aware JVM flags + graceful shutdown
ENTRYPOINT ["java", \
  "-XX:+UseContainerSupport", \
  "-XX:MaxRAMPercentage=75.0", \
  "-Djava.security.egd=file:/dev/./urandom", \
  "-jar", "app.jar"]