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

# 先只拷 pom，让依赖层能被缓存 —— 依赖解析远慢于编译，
# 而 pom 很少变，这一步能把绝大多数构建变成「只重编不重下」。
COPY pom.xml ./
RUN mvn -B -q dependency:go-offline -DskipTests || true

COPY agent-platform-loop-demo/pom.xml agent-platform-loop-demo/pom.xml
RUN mvn -B -q -f agent-platform-loop-demo/pom.xml dependency:go-offline -DskipTests || true

COPY agent-platform-loop-demo/src agent-platform-loop-demo/src
RUN mvn -B -q -f agent-platform-loop-demo/pom.xml package -DskipTests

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
