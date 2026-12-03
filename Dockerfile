# RentEase as one service: the Spring Boot API serves the built React app and /api on one URL.
# On Render: create a Web Service with Runtime "Docker" from this repository (same environment variables).

# 1. Build the React app.
FROM node:24-slim AS web
WORKDIR /app/frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci --include=dev
COPY frontend/ ./
RUN npm run build

# 2. Build the API (tests run separately: cd backend-java && mvnw test).
FROM eclipse-temurin:21-jdk AS api
WORKDIR /app/backend-java
COPY backend-java/mvnw backend-java/pom.xml ./
COPY backend-java/.mvn .mvn
RUN chmod +x mvnw && ./mvnw -B -q dependency:go-offline
COPY backend-java/src src
RUN ./mvnw -B -q -DskipTests package

# 3. Run it.
FROM eclipse-temurin:21-jre
RUN useradd --create-home --shell /usr/sbin/nologin rentease
WORKDIR /app
COPY --from=api /app/backend-java/target/rentease-api.jar backend-java/rentease-api.jar
COPY --from=web /app/frontend/dist frontend/dist
RUN mkdir -p backend-java/media backend-java/data && chown -R rentease:rentease backend-java
USER rentease
ENV FRONTEND_DIST=/app/frontend/dist \
    MEDIA_DIR=/app/backend-java/media \
    EMBEDDED_DB_DIR=/app/backend-java/data/postgres \
    HOST=0.0.0.0 \
    PORT=8000
EXPOSE 8000
CMD ["java", "-XX:MaxRAMPercentage=75", "-jar", "backend-java/rentease-api.jar"]
