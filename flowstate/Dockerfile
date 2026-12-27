# The build needs both folders, so it starts from the one that holds them (compose.prod.yaml does that).

FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY flowstate-frontend flowstate-frontend
COPY flowstate/.mvn flowstate/.mvn
COPY flowstate/mvnw flowstate/pom.xml flowstate/
COPY flowstate/src flowstate/src
WORKDIR /src/flowstate
# tests need Docker, so they are run before deploying, not here
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -ntp -q -DskipTests package

FROM eclipse-temurin:21-jre-alpine
RUN adduser -D -H flowstate
WORKDIR /app
COPY --from=build /src/flowstate/target/*.jar app.jar
USER flowstate
# inside a container only the proxy can reach it: no port is published
ENV FLOWSTATE_BIND_ADDRESS=0.0.0.0
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --start-interval=2s \
    CMD wget -qO /dev/null http://127.0.0.1:8080/actuator/health || exit 1
# exec form, so that a stop reaches Java and it can finish what it is doing
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
