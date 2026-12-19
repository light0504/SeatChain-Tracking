FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build
COPY pom.xml ./
COPY src ./src
RUN mvn -B -DskipTests package
FROM eclipse-temurin:17-jre-jammy
WORKDIR /app
RUN groupadd --system tracking && useradd --system --gid tracking tracking
COPY --from=build /build/target/seatchain-tracking-1.0.0.jar app.jar
USER tracking
EXPOSE 8090
ENTRYPOINT ["java","-jar","app.jar"]
