# =====================================================================
# 平台服务镜像
#
# 【构建】
#   docker build -f agent-platform-server/Dockerfile -t agent-platform-server:0.1.0 .
#   （上下文为仓库根目录，因为需要访问同仓库的 spi/adapter/core 模块）
#
# 【与 BI 应用镜像的差异】
# 平台服务聚合全部 18 层能力，因此打包的是 server 模块（依赖链更长）。
# 二者共用同一套构建模式与运行期基线（非 root、JRE、exec 形式启动）。
# =====================================================================

# ---------------------------------------------------------------------
# 构建阶段
# ---------------------------------------------------------------------
FROM maven:3.9-eclipse-temurin-21 AS builder

WORKDIR /build

# <b>为什么必须拷贝<b>全部</b>模块的 pom</b>：
# 根 pom 声明了 16 个 module，Maven 在解析 reactor 时会检查每个 module 目录是否存在 ——
# 少一个就报「Child module ... does not exist」，
# 且这个错误发生在<b>读 pom 阶段</b>，早于依赖解析，
# 于是构建会直接失败、连编译都到不了。
COPY pom.xml ./pom.xml
COPY agent-platform-bom/pom.xml ./agent-platform-bom/pom.xml
COPY agent-platform-spi/pom.xml ./agent-platform-spi/pom.xml
COPY agent-platform-spec/pom.xml ./agent-platform-spec/pom.xml
COPY agent-platform-adapter/pom.xml ./agent-platform-adapter/pom.xml
COPY agent-platform-core/pom.xml ./agent-platform-core/pom.xml
COPY agent-platform-runtime/pom.xml ./agent-platform-runtime/pom.xml
COPY agent-platform-server/pom.xml ./agent-platform-server/pom.xml
COPY agent-platform-starter/pom.xml ./agent-platform-starter/pom.xml
COPY agent-platform-archetype/pom.xml ./agent-platform-archetype/pom.xml
COPY agent-platform-maven-plugin/pom.xml ./agent-platform-maven-plugin/pom.xml
COPY agent-platform-config/pom.xml ./agent-platform-config/pom.xml
COPY agent-platform-bi/pom.xml ./agent-platform-bi/pom.xml
COPY agent-platform-e2e/pom.xml ./agent-platform-e2e/pom.xml
COPY agent-platform-distribution/pom.xml ./agent-platform-distribution/pom.xml
COPY agent-platform-loop/pom.xml ./agent-platform-loop/pom.xml
COPY agent-platform-loop-demo/pom.xml ./agent-platform-loop-demo/pom.xml

# 先只拷贝 pom，利用 Docker 层缓存
RUN mvn -f pom.xml -q dependency:go-offline -B || true

COPY . ./
RUN mvn -f pom.xml -pl agent-platform-server -am \
        package -DskipTests -B

# ---------------------------------------------------------------------
# 运行阶段
# ---------------------------------------------------------------------
FROM eclipse-temurin:21-jre-jammy

RUN groupadd --system appgroup \
    && useradd --system --gid appgroup --home /app appuser

WORKDIR /app

# <b>为什么路径是 target 而不是 build</b>：
# 本模块没有覆盖构建目录（其余模块如 bi / loop-demo 覆盖为 build），
# 因此 Maven 的默认输出目录是 target。
# 写成 build 会让 COPY 在构建的最后一步失败 —— 报错是「no such file or directory」，
# 而不是「找不到模块」，指向的方向完全不对。
COPY --from=builder /build/agent-platform-server/target/agent-platform-server-*-exec.jar /app/app.jar

RUN chown -R appuser:appgroup /app

USER appuser

EXPOSE 8080

ENV JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:+UseG1GC" \
    SPRING_PROFILES_ACTIVE=demo

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
