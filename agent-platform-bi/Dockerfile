# =====================================================================
# BI 示范应用镜像
#
# 【为什么是多阶段构建】
# Maven 构建需要完整的 JDK 与依赖，而运行期只需要 JRE 与一个 jar。
# 单阶段镜像会把数百 MB 的构建工具带进运行镜像 —— 攻击面更大、启动更慢。
#
# 【为什么用非 root 用户】
# 容器逃逸的第一道防线是「容器内不该有 root」。
# 应用进程用 root 跑，等于把这道防线主动拆掉。
#
# 【构建】
#   docker build -f agent-platform/agent-platform-bi/Dockerfile -t agent-platform-bi:0.1.0 .
#   （上下文为仓库根目录，因为需要访问同仓库的 spi/adapter 模块）
# =====================================================================

# ---------------------------------------------------------------------
# 构建阶段
# ---------------------------------------------------------------------
FROM maven:3.9-eclipse-temurin-21 AS builder

WORKDIR /build

# 先只拷贝 pom，利用 Docker 层缓存 —— 依赖未变时不重复下载
COPY agent-platform/pom.xml ./agent-platform/pom.xml
COPY agent-platform/agent-platform-bom/pom.xml ./agent-platform/agent-platform-bom/pom.xml
COPY agent-platform/agent-platform-spi/pom.xml ./agent-platform/agent-platform-spi/pom.xml
COPY agent-platform/agent-platform-spec/pom.xml ./agent-platform/agent-platform-spec/pom.xml
COPY agent-platform/agent-platform-adapter/pom.xml ./agent-platform/agent-platform-adapter/pom.xml
COPY agent-platform/agent-platform-core/pom.xml ./agent-platform/agent-platform-core/pom.xml
COPY agent-platform/agent-platform-runtime/pom.xml ./agent-platform/agent-platform-runtime/pom.xml
COPY agent-platform/agent-platform-bi/pom.xml ./agent-platform/agent-platform-bi/pom.xml

# 用一个不依赖模块源码的空项目预热依赖 —— 让依赖层独立于源码层
RUN mvn -f agent-platform/pom.xml -q dependency:go-offline -B || true

# 拷贝全部源码并打包
COPY agent-platform ./agent-platform
RUN mvn -f agent-platform/pom.xml -pl agent-platform-bi -am \
        package -DskipTests -B

# ---------------------------------------------------------------------
# 运行阶段
# ---------------------------------------------------------------------
FROM eclipse-temurin:21-jre-jammy

# 创建非 root 用户
RUN groupadd --system appgroup \
    && useradd --system --gid appgroup --home /app appuser

WORKDIR /app

# 从构建阶段取成品
# 注意是 -exec 胖包 —— 可执行包挂 exec classifier，主构件保持为普通 jar
COPY --from=builder /build/agent-platform/agent-platform-bi/build/agent-platform-bi-*-exec.jar /app/app.jar

# 本体资源随镜像分发 —— BI 应用启动时从 classpath 加载本体定义
# （同时保留 /app/ontology 目录，供生产环境挂载外部本体覆盖）
COPY --from=builder /build/agent-platform/agent-platform-bi/src/main/resources/ontology /app/ontology

RUN chown -R appuser:appgroup /app

USER appuser

EXPOSE 8081

ENV JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:+UseG1GC" \
    SPRING_PROFILES_ACTIVE=demo

# 用 exec 形式启动 —— 让 JVM 成为 PID 1，能正确接收停止信号
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
