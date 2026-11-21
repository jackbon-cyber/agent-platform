# =====================================================================
# 平台服务镜像
#
# 【构建】
#   docker build -f agent-platform/agent-platform-server/Dockerfile -t agent-platform-server:0.1.0 .
#   （上下文为仓库根目录，因为需要访问同仓库的 spi/adapter/core 模块）
#
# 【与 BI 应用镜像的差异】
# 平台服务聚合全部 17 层能力，因此打包的是 server 模块（依赖链更长）。
# 二者共用同一套构建模式与运行期基线（非 root、JRE、exec 形式启动）。
# =====================================================================

# ---------------------------------------------------------------------
# 构建阶段
# ---------------------------------------------------------------------
FROM maven:3.9-eclipse-temurin-21 AS builder

WORKDIR /build

# 先只拷贝 pom，利用 Docker 层缓存
COPY agent-platform/pom.xml ./agent-platform/pom.xml
COPY agent-platform/agent-platform-bom/pom.xml ./agent-platform/agent-platform-bom/pom.xml
COPY agent-platform/agent-platform-spi/pom.xml ./agent-platform/agent-platform-spi/pom.xml
COPY agent-platform/agent-platform-spec/pom.xml ./agent-platform/agent-platform-spec/pom.xml
COPY agent-platform/agent-platform-adapter/pom.xml ./agent-platform/agent-platform-adapter/pom.xml
COPY agent-platform/agent-platform-core/pom.xml ./agent-platform/agent-platform-core/pom.xml
COPY agent-platform/agent-platform-runtime/pom.xml ./agent-platform/agent-platform-runtime/pom.xml
COPY agent-platform/agent-platform-server/pom.xml ./agent-platform/agent-platform-server/pom.xml

RUN mvn -f agent-platform/pom.xml -q dependency:go-offline -B || true

COPY agent-platform ./agent-platform
RUN mvn -f agent-platform/pom.xml -pl agent-platform-server -am \
        package -DskipTests -B

# ---------------------------------------------------------------------
# 运行阶段
# ---------------------------------------------------------------------
FROM eclipse-temurin:21-jre-jammy

RUN groupadd --system appgroup \
    && useradd --system --gid appgroup --home /app appuser

WORKDIR /app

COPY --from=builder /build/agent-platform/agent-platform-server/build/agent-platform-server-*-exec.jar /app/app.jar

RUN chown -R appuser:appgroup /app

USER appuser

EXPOSE 8080

ENV JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:+UseG1GC" \
    SPRING_PROFILES_ACTIVE=demo

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
