# One Dockerfile for every service. Build the jars first: ./mvnw -DskipTests package
FROM eclipse-temurin:21-jre-alpine
ARG SERVICE
RUN adduser -D -H app
USER app
WORKDIR /app
COPY ${SERVICE}/target/${SERVICE}-*.jar app.jar
# Besides the heap, these services need about 300 MB for classes, compiled code, threads and buffers. A container
# that goes over its limit is killed, which the load test showed.
# Java would remember an address for 30 seconds, also that of a copy that is gone.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=33", "-Dsun.net.inetaddr.ttl=1", "-jar", "app.jar"]
