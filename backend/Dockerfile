FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace/backend
COPY backend/pom.xml .
COPY backend/src src
COPY frontend /workspace/frontend
RUN mvn -B -ntp clean package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /workspace/backend/target/friends-referral-service-2.0.0.jar /app/service.jar
COPY --from=build /workspace/backend/target/dependency/ /app/lib/
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-cp", "/app/service.jar:/app/lib/*", "io.github.fladx.friends.Main"]
