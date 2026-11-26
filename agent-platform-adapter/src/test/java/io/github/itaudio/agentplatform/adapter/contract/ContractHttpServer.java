package io.github.itaudio.agentplatform.adapter.contract;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 契约测试用的<b>真实</b> HTTP 服务端 —— 端口契约的生产实现靠它做协议往返验证。
 *
 * <p><b>为什么必须用真实服务端</b>：
 * mock 掉 HTTP 客户端等于把「协议是否说得通」这一段验证删掉了 ——
 * 而协议恰恰是这类实现最可能出错的地方：
 * 请求路径、请求方法、请求体格式、响应结构，
 * 任何一处与真实服务对不上，mock 都测不出来。
 * 用 JDK 内置 {@link HttpServer} 起真实服务端，不引入任何第三方依赖。
 *
 * <p><b>为什么按路径分发而不是一个固定响应</b>：
 * 同一份契约断言要喂给多个实现，
 * 而各实现的协议路径不同（配置中心读 {@code /config}、
 * 注册中心操作 {@code /instance}、威胁扫描走 {@code /scan}）——
 * 一个「按路径返回预置响应」的通用服务端才能覆盖它们。
 *
 * <p><b>为什么支持按请求体分支</b>：
 * 有些契约要求服务端<b>按内容</b>给出不同结论
 * （威胁扫描：安全内容放行、风险内容拒绝）。
 * 服务端若一律放行，风险内容那条断言就会<b>空转</b> ——
 * 断言通过不是因为实现正确，而是因为断言根本没被检验。
 */
public final class ContractHttpServer implements AutoCloseable {

    /** 工作线程数。 */
    private static final int WORKER_THREADS = 4;

    /** 工作队列容量。 */
    private static final int WORKER_QUEUE_CAPACITY = 64;

    /** 服务端监听端口 —— 0 表示由系统分配空闲端口。 */
    private final HttpServer server;

    /**
     * 处理请求的工作线程池。
     *
     * <p><b>为什么显式建 {@link ThreadPoolExecutor} 而不用 {@code Executors.newFixedThreadPool}</b>：
     * 后者的任务队列是<b>无界</b>的 —— 契约测试若因断言失败而反复请求，
     * 队列会无声地涨到把堆吃满，失败现场反而丢掉了。
     * 有界队列 + {@link ThreadPoolExecutor.AbortPolicy} 让「压不垮」成为显式选择，
     * 而不是默认值带来的副作用。
     */
    private final ThreadPoolExecutor workerPool;

    /** 路径 → 响应体。 */
    private final Map<String, String> responsesByPath = new ConcurrentHashMap<>();

    /** 路径 → 响应状态码。 */
    private final Map<String, Integer> statusByPath = new ConcurrentHashMap<>();

    /** 路径 → 请求体标记片段。 */
    private final Map<String, String> bodyMarkers = new ConcurrentHashMap<>();

    /** 路径 → 命中标记时的响应体。 */
    private final Map<String, String> markerResponses = new ConcurrentHashMap<>();

    /**
     * 启动服务端。
     *
     * @throws IOException 端口绑定失败时抛出
     */
    public ContractHttpServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        workerPool = new ThreadPoolExecutor(
                WORKER_THREADS,
                WORKER_THREADS,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(WORKER_QUEUE_CAPACITY),
                runnable -> {
                    Thread thread = new Thread(runnable, "contract-http-server");
                    // 守护线程：JVM 退出时不被测试服务卡住。
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy());
        server.setExecutor(workerPool);
        server.createContext("/", this::handle);
        server.start();
    }

    /**
     * 服务端基址 —— 供实现类构造时使用。
     *
     * @return 基址（不含尾斜杠）
     */
    public String baseUri() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /**
     * 为某路径预置一个 JSON 响应。
     *
     * @param path 路径
     * @param json 响应体
     * @return 本服务端（便于链式调用）
     */
    public ContractHttpServer respond(String path, String json) {
        responsesByPath.put(path, json);
        statusByPath.putIfAbsent(path, 200);
        return this;
    }

    /**
     * 为某路径预置一个按请求体分支的响应。
     *
     * <p><b>为什么要按请求体分支</b>：
     * 有些契约要求服务端对不同内容给出不同结论
     * （威胁扫描：命中风险内容则拒绝，否则放行）。
     * 一律返回同一结论会让其中一条断言<b>空转</b> ——
     * 断言通过不是因为实现正确，而是因为断言根本没被检验。
     *
     * @param path 路径
     * @param bodyContains 请求体中出现的标记片段；命中则返回 {@code matchedJson}
     * @param matchedJson 命中标记时的响应体
     * @param otherJson 未命中时的响应体
     * @return 本服务端（便于链式调用）
     */
    public ContractHttpServer respondByBody(
            String path, String bodyContains, String matchedJson, String otherJson) {
        responsesByPath.put(path, otherJson);
        statusByPath.putIfAbsent(path, 200);
        bodyMarkers.put(path, bodyContains);
        markerResponses.put(path, matchedJson);
        return this;
    }

    /**
     * 为某路径预置一个指定状态码的响应。
     *
     * @param path 路径
     * @param status 状态码
     * @param body 响应体
     * @return 本服务端（便于链式调用）
     */
    public ContractHttpServer respondWithStatus(String path, int status, String body) {
        responsesByPath.put(path, body);
        statusByPath.put(path, status);
        return this;
    }

    /**
     * 处理一次请求。
     *
     * @param exchange 交换对象
     * @throws IOException 写出响应失败时抛出
     */
    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String requestBody = new String(
                exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String body = responsesByPath.getOrDefault(path, "{}");
        String marker = bodyMarkers.get(path);
        if (marker != null && requestBody.contains(marker)) {
            body = markerResponses.getOrDefault(path, body);
        }
        int status = statusByPath.getOrDefault(path, 200);
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    @Override
    public void close() {
        server.stop(0);
        // 线程池必须显式关停 ——
        // 守护线程虽不阻止 JVM 退出，但残留线程会跨用例泄漏状态。
        workerPool.shutdownNow();
    }
}
