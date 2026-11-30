# 闭环验证用被测应用的镜像。
#
# 构建（在工程根目录执行）：
#   docker build -f agent-platform-loop-demo/Dockerfile -t agent-platform-loop-demo:0.1.0 .
#
# 运行：
#   docker run --rm -p 8081:8081 agent-platform-loop-demo:0.1.0
#
# 验证：
#   curl http://localhost:8081/api/products/P-001
#
# <b>为什么构建上下文是工程根目录而不是 demo 模块目录</b>：
# Dockerfile 里的 COPY 路径是相对构建上下文的，
# 而 demo 模块的 pom 继承父 pom ——
# 构建上下文必须是包含父 pom 的工程根目录才能解析依赖。

FROM maven:3.9-eclipse-temurin-21 AS builder

WORKDIR /workspace

# <b>为什么必须拷贝<b>全部</b>模块的 pom，而不只是 demo 的</b>：
# 根 pom 声明了 16 个 module，Maven 在解析 reactor 时会检查每个 module 目录是否存在 ——
# 少一个就报「Child module ... does not exist」，
# 而且这个错误发生在<b>读 pom 阶段</b>，早于任何依赖解析，
# 于是 {@code -f agent-platform-loop-demo/pom.xml package} 这种「只构建单模块」的写法
# 在这里<b>根本走不到编译</b>。
# 拷贝全部 pom 让 reactor 能被解析，再用 {@code -pl ... -am} 只构建真正需要的模块。
COPY pom.xml ./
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

# 依赖预热 —— 失败不阻断（网络受限时降级为「构建阶段再拉」）。
RUN mvn -B -q dependency:go-offline -DskipTests || true

# 拷贝全部源码并打包。
# 用 {@code -pl ... -am} 只构建 demo 与它真正依赖的模块（spec 为 test scope），
# 而不是全量构建 —— 全量构建会把 16 个模块都编一遍，与本镜像的目的无关。
COPY . ./
RUN mvn -B -q -pl agent-platform-loop-demo -am package -DskipTests

# ---- 运行阶段 ----
FROM eclipse-temurin:21-jre

WORKDIR /app

# 被测应用只监听一个端口；用非 root 用户运行。
RUN useradd --system --create-home --uid 10001 loopdemo
COPY --from=builder /workspace/agent-platform-loop-demo/build/agent-platform-loop-demo-0.1.0-SNAPSHOT-exec.jar /app/loop-demo.jar
USER loopdemo

EXPOSE 8081

ENV DEMO_SERVER_PORT=8081

ENTRYPOINT ["java", "-jar", "/app/loop-demo.jar"]
