# One Dockerfile for every service. Build the jars first: ./mvnw -DskipTests package
FROM eclipse-temurin:21-jre-alpine
ARG SERVICE
RUN adduser -D -H app
USER app
WORKDIR /app
COPY ${SERVICE}/target/${SERVICE}-*.jar app.jar
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-jar", "app.jar"]
