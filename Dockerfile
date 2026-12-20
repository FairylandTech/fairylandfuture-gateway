# manager 的镜像。构建时需要父 pom 和 gateway-common 模块,所以放在项目根目录
# 测试不在这里运行:内嵌 Postgres 不能以 root 启动。提交前在本地执行 mvn test
# jar 与 CPU 架构无关,只在构建机器的架构上编译一次,多架构镜像共用
FROM --platform=$BUILDPLATFORM maven:3.10-eclipse-temurin-25 AS build
WORKDIR /src
COPY pom.xml .
COPY gateway-common gateway-common
COPY gateway-manager gateway-manager
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -DskipTests package

FROM eclipse-temurin:25-jre
WORKDIR /app
COPY --from=build /src/gateway-manager/target/manager.jar manager.jar
# 运行用户由 deploy/dev 和 deploy/prod 的 docker-compose.yml 指定,与 Kong 容器相同
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-jar", "manager.jar"]
