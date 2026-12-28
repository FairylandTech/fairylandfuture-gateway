# manager 的镜像。构建时需要父 pom 和全部模块,所以放在项目根目录
# 测试不在这里运行:内嵌 Postgres 不能以 root 启动。提交前在本地执行 mvn test
# jar 与 CPU 架构无关,只在构建机器的架构上编译一次,多架构镜像共用
FROM --platform=$BUILDPLATFORM maven:3.10-eclipse-temurin-25 AS build
WORKDIR /src
# 复制哪些文件由 .dockerignore 决定:父 pom、lombok.config 和各个模块
COPY . .
# 表结构版本,在 schema.sql 的第一行。生产服务器上没有源码,备份和恢复的脚本从镜像里读取
RUN sed -n '1s/^-- 表结构版本:\([0-9][0-9]*\)$/\1/p' gateway-infrastructure/src/main/resources/schema.sql > schema-version \
    && test -s schema-version
RUN --mount=type=cache,target=/root/.m2 mvn -B -q -DskipTests package

FROM eclipse-temurin:25-jre
WORKDIR /app
COPY --from=build /src/gateway-bootstrap/target/manager.jar manager.jar
COPY --from=build /src/schema-version schema-version
# 运行用户由 deploy/dev 和 deploy/prod 的 docker-compose.yml 指定,与 Kong 容器相同
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-jar", "manager.jar"]
