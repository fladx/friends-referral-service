FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY pom.xml .
COPY src src
RUN mvn -B -ntp clean package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /workspace/target/friends-referral-service-2.0.0.jar /app/service.jar
COPY --from=build /workspace/target/dependency/ /app/lib/
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-cp", "/app/service.jar:/app/lib/*", "io.github.fladx.friends.Main"]
