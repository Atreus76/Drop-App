# One Dockerfile for every service. Build the jars first: ./mvnw -DskipTests package
FROM eclipse-temurin:21-jre-alpine
ARG SERVICE
RUN adduser -D -H app
USER app
WORKDIR /app
COPY ${SERVICE}/target/${SERVICE}-*.jar app.jar
# The rest of the memory is for threads, classes and network buffers. With 60% for the heap, the load test got two
# services killed for using more than their container may.
# Java would remember an address for 30 seconds, also that of a copy that is gone.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=40", "-Dsun.net.inetaddr.ttl=1", "-jar", "app.jar"]
