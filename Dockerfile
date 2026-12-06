FROM maven:3.9.6-eclipse-temurin-17 AS build
WORKDIR /work
COPY docker/settings.xml /root/.m2/settings.xml
COPY pom.xml .
COPY src src
RUN --mount=type=cache,target=/root/.m2/repository mvn -B -DskipTests package
FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /work/target/text2sql-java-validation-1.0.0.jar app.jar
# 业务数据来自 MySQL（RIDE_DB_*），不再打包 SQLite 文件
EXPOSE 8080
ENTRYPOINT ["java","-Xmx640m","-jar","app.jar"]
