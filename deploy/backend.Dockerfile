# Multi-stage backend image: Maven builds the jar, JRE only runs it.
ARG MAVEN_IMAGE=maven:3.9-eclipse-temurin-17
ARG BASE_IMAGE=eclipse-temurin:17-jre-alpine

FROM ${MAVEN_IMAGE} AS build

WORKDIR /src

# Maven mirror (Aliyun) to avoid slow downloads from Maven Central.
COPY deploy/maven-settings.xml /root/.m2/settings.xml

# Cache dependencies separately from source changes.
COPY backend/pom.xml ./
RUN mvn -B -q -DskipTests dependency:go-offline

COPY backend/src ./src
RUN mvn -B -DskipTests clean package

FROM ${BASE_IMAGE}

WORKDIR /app
ENV TZ=Asia/Shanghai \
    JAVA_OPTS="-Xms256m -Xmx512m"

COPY --from=build /src/target/travel-server-1.0.0.jar /app/app.jar

EXPOSE 8080
ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar /app/app.jar"]
