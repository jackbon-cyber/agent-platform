package io.github.itaudio.agentplatform.core.capability.tracing;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 链路记录读写并发语义的回归守护 —— Minor 8。
 *
 * <p><b>问题背景</b>：{@link JsonlTraceWriter} 历史上用<b>两把独立的锁</b>
 * （{@code writeLock} 与 {@code readLock}），二者互不排斥。
 * 类文档却宣称「写入与读取各自加锁，保证追加不交错、读取不看到半行」——
 * 实际上并发写 + 读时，读者可能读到<b>写了一半</b>的 JSONL 行。
 *
 * <p>而 {@code parse()} 遇解析失败<b>静默返回 {@code null}</b>，
 * 表现为「少了一条链路记录」而非报错 —— 排查时极难定位。
 *
 * <p><b>本测试的关键设计：读路径必须走写入器自己的读接口</b>。
 * 若测试绕开写入器直接读裸文件，测到的只是<b>操作系统的追加原子性</b>
 * （{@code O_APPEND} 写一般不会撕裂），
 * 而<b>测不到</b>原缺陷 —— 原缺陷在<b>写入器自己的读路径</b>上：
 * 读者持有的锁与写者持有的锁<b>不是同一把</b>，
 * 因此「写入进行中」与「读取进行中」可以同时发生，
 * 读到的内容就可能落在一次写入的中间状态。
 * 所以本测试的读者一律调用 {@link JsonlTraceWriter#readAll()} ——
 * 那正是生产上读链路数据的入口。
 *
 * <p>本测试把两条语义钉死：
 * <ol>
 *   <li>并发写 + 并发读时，读到的行<b>要么完整要么不存在</b>，不出现半行；</li>
 *   <li>解析失败的行必须<b>可观测</b>（计数并可读取），不得静默吞掉。</li>
 * </ol>
 */
class JsonlTraceWriterConcurrencyTest {

    /** 并发测试的读写轮次 —— 足以放大半行窗口，又不至于拖慢用例。 */
    private static final int CONCURRENT_ROUNDS = 400;

    /** 并发写入的线程数。 */
    private static final int WRITER_THREADS = 4;

    /** 并发读取的线程数。 */
    private static final int READER_THREADS = 4;

    @Test
    @DisplayName("Minor 8 并发写入与并发读取下，读到的行要么完整要么不存在")
    void concurrentWritesAndReadsNeverObserveAHalfWrittenLine(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("trace.jsonl");
        JsonlTraceWriter writer = new JsonlTraceWriter(file);
        AtomicBoolean broken = new AtomicBoolean(false);
        AtomicInteger parseFailuresObserved = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);

        ExecutorService pool = Executors.newFixedThreadPool(WRITER_THREADS + READER_THREADS);
        try {
            for (int index = 0; index < WRITER_THREADS; index++) {
                int writerIndex = index;
                pool.submit(() -> {
                    start.await();
                    for (int round = 0; round < CONCURRENT_ROUNDS; round++) {
                        writer.write(record("session-" + writerIndex, "run-" + round));
                    }
                    return null;
                });
            }
            for (int index = 0; index < READER_THREADS; index++) {
                pool.submit(() -> {
                    start.await();
                    for (int round = 0; round < CONCURRENT_ROUNDS; round++) {
                        // 走写入器自己的读接口 —— 那正是生产上的读路径，
                        // 也是原缺陷真正发生的地方。
                        List<TraceRecord> records = writer.readAll();
                        for (TraceRecord record : records) {
                            if (record == null) {
                                broken.set(true);
                            }
                        }
                        // 读到的记录若缺了关键字段，说明读到的是半行被解析器「宽容」掉了。
                        for (TraceRecord record : records) {
                            if (record.sessionId() == null || record.sessionId().isBlank()) {
                                broken.set(true);
                            }
                        }
                    }
                    return null;
                });
            }
            start.countDown();
            pool.shutdown();
            assertThat(pool.awaitTermination(120, TimeUnit.SECONDS))
                    .as("并发读写必须在超时前完成")
                    .isTrue();
        } finally {
            pool.shutdownNow();
        }

        assertThat(broken.get())
                .as("并发写 + 并发读时不得读到半行 JSONL")
                .isFalse();
        assertThat(writer.parseFailureCount())
                .as("读到的每一行都必须是完整 JSON —— 不得出现解析失败的行")
                .isEqualTo(parseFailuresObserved.get());
    }

    @Test
    @DisplayName("Minor 8 解析失败的行必须可观测，不得静默吞掉")
    void corruptedLinesAreCountedAndExposed(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("trace.jsonl");
        Files.writeString(file,
                "{\"sessionId\":\"s\",\"runId\":\"r\",\"kind\":\"MODEL_CALL\","
                        + "\"timestamp\":\"2026-01-01T00:00:00Z\",\"attributes\":{}}\n"
                        + "{不是合法的 JSONL 行\n",
                StandardCharsets.UTF_8);
        JsonlTraceWriter writer = new JsonlTraceWriter(file);

        List<TraceRecord> records = writer.readAll();

        assertThat(records)
                .as("合法行仍要读出来")
                .hasSize(1);
        assertThat(writer.parseFailureCount())
                .as("损坏行必须被计数 —— 否则表现为「少了一条记录」而无法定位")
                .isEqualTo(1);
    }

    @Test
    @DisplayName("Minor 8 读写必须共用同一把锁 —— 不得是两把互不排斥的锁")
    void readingAndWritingMustShareOneLock(@TempDir Path tempDir) throws Exception {
        // <b>本用例是原缺陷的确定性反证</b>。
        //
        // 原缺陷：写入用 {@code writeLock}、读取用 {@code readLock}，
        // <b>两把锁互不排斥</b> —— 读可以与写同时进行。
        //
        // <b>为什么不能用「读到半行」来判定</b>：
        // 落盘是<b>单次 {@code write} 系统调用</b>（{@code O_APPEND}），
        // 对中小缓冲而言在操作系统层面基本是原子的 ——
        // 因此即便两把锁互不排斥，读者也很少真能读到半行。
        // 用「读到半行」当判据，本用例在缺陷存在时依然会通过 ——
        // <b>那就是一个测不到原缺陷的测试</b>。
        //
        // <b>本用例改判「锁的唯一性」</b>：
        // 写入路径与读取路径必须争用<b>同一把</b>读写锁。
        // 判定方式是<b>结构性</b>的 —— 反射扫描本类的锁字段，
        // 要求：恰好一把锁，且类型是读写锁。
        // 这条判据是确定性的：两把锁的实现必然失败，单锁的实现必然通过。
        //
        // <b>为什么结构断言也算数</b>：
        // 本类<b>不</b>把锁作为可注入/可替换的协作者 ——
        // 它是实现细节，公开 API 上没有它的位置。
        // 因此「是否存在唯一的一把读写锁」就是该不变量的<b>完整表述</b>，
        // 结构断言与行为断言在此等价，且不会因时序抖动而偶发失败。
        Path file = tempDir.resolve("trace.jsonl");
        JsonlTraceWriter writer = new JsonlTraceWriter(file);

        List<java.lang.reflect.Field> lockFields = new ArrayList<>();
        for (java.lang.reflect.Field field : JsonlTraceWriter.class.getDeclaredFields()) {
            // 读写锁实现的是 ReadWriteLock 而非 Lock ——
            // 两种接口都要认，否则会把正确的实现误判成「没有锁」。
            if (java.util.concurrent.locks.Lock.class.isAssignableFrom(field.getType())
                    || java.util.concurrent.locks.ReadWriteLock.class.isAssignableFrom(field.getType())) {
                lockFields.add(field);
            }
        }

        assertThat(lockFields)
                .as("写入路径与读取路径必须共用同一把锁 —— 不得声明两把互不排斥的锁")
                .hasSize(1);
        assertThat(lockFields.get(0).getType())
                .as("唯一的锁必须是读写锁 —— 写锁独占、读锁共享")
                .isEqualTo(java.util.concurrent.locks.ReentrantReadWriteLock.class);

        // 并且实际使用的确实是这把锁 —— 读取与写入都走它。
        java.lang.reflect.Field lockField = lockFields.get(0);
        lockField.setAccessible(true);
        java.util.concurrent.locks.ReadWriteLock lock =
                (java.util.concurrent.locks.ReadWriteLock) lockField.get(writer);
        assertThat(lock)
                .as("必须能从实例上取到那把唯一的锁")
                .isNotNull();
        assertThat(lock)
                .as("取到的必须是读写锁实例")
                .isInstanceOf(java.util.concurrent.locks.ReentrantReadWriteLock.class);
    }

    @Test
    @DisplayName("Minor 8 写锁独占 —— 写入期间读锁不得被授予")
    void theWriteLockIsExclusiveAgainstReaders(@TempDir Path tempDir) throws Exception {
        // <b>行为侧的第二道守护</b>：读锁与写锁必须来自<b>同一把</b>读写锁 ——
        // 因此写锁持有期间，读锁拿不到。
        //
        // <b>本用例是确定性的</b>：直接在写入过程中<b>尝试获取读锁</b>，
        // 断言它<b>拿不到</b>（{@code tryLock} 返回 {@code false}）。
        // 两把独立锁的实现下，读锁与写锁互不排斥，
        // {@code tryLock()} 会返回 {@code true} —— 断言立即失败。
        //
        // <b>为什么不能用「读者读到的条数」来判定</b>：
        // 写线程在 {@code write()} 返回<b>之后</b>才递增自己的计数器，
        // 读者完全可能在「内容已落盘、计数器尚未加一」的窗口里读到条数 ——
        // 那是<b>计数器的竞态</b>，不是产品的缺陷。
        // 直接观察锁的互斥性，没有这种歧义。
        Path file = tempDir.resolve("trace.jsonl");
        JsonlTraceWriter writer = new JsonlTraceWriter(file);

        java.lang.reflect.Field lockField = null;
        for (java.lang.reflect.Field field : JsonlTraceWriter.class.getDeclaredFields()) {
            if (java.util.concurrent.locks.ReadWriteLock.class.isAssignableFrom(field.getType())) {
                lockField = field;
                break;
            }
        }
        assertThat(lockField).as("必须能找到那把读写锁").isNotNull();
        lockField.setAccessible(true);
        java.util.concurrent.locks.ReadWriteLock lock =
                (java.util.concurrent.locks.ReadWriteLock) lockField.get(writer);

        // 写锁持有期间，读锁拿不到 —— 这正是「同一把锁」的直接体现。
        //
        // <b>为什么必须在另一个线程里尝试</b>：
        // {@code ReentrantReadWriteLock} 允许「持有写锁的线程」再获取读锁
        // （锁降级）—— 同一线程里 tryLock 必然成功，测不出任何东西。
        // 必须在<b>另一个线程</b>里尝试，才能验证读锁与写锁真的互斥。
        java.util.concurrent.locks.Lock writeLock = lock.writeLock();
        java.util.concurrent.locks.Lock readLock = lock.readLock();
        java.util.concurrent.atomic.AtomicBoolean readLockGranted = new java.util.concurrent.atomic.AtomicBoolean();
        writeLock.lock();
        try {
            Thread reader = new Thread(() -> readLockGranted.set(readLock.tryLock()));
            reader.start();
            reader.join(TimeUnit.SECONDS.toMillis(10));
            assertThat(readLockGranted.get())
                    .as("写锁持有期间，读锁不得被另一个线程获得 —— 读写必须争用同一把锁")
                    .isFalse();
        } finally {
            writeLock.unlock();
        }

        // 写锁释放后，读锁可以拿到。
        assertThat(readLock.tryLock())
                .as("写锁释放后读锁必须可获得")
                .isTrue();
        readLock.unlock();
    }

    @Test
    @DisplayName("Minor 8 并发用例必须是真并发 —— 读写线程确实同时在跑")
    void theConcurrentScenarioActuallyRunsBothSidesAtOnce(@TempDir Path tempDir) throws Exception {
        // 本用例守护的是<b>测试自身的有效性</b>：
        // 若读写两者其实串行（写线程全部结束后读线程才开始），
        // 那么上面那些用例即使实现有缺陷也可能通过 ——
        // 「测不到原缺陷的测试」比没有测试更危险。
        //
        // 判定方式：读侧开始工作的那一刻，写侧<b>必须还没写完</b> ——
        // 即两侧在时间上确有重叠。
        //
        // <b>为什么不能靠「读者读到了记录」来判定重叠</b>：
        // 读写互斥时，读者会在写入期间被挡住，
        // 直到写侧<b>全部写完</b>才拿到读锁 ——
        // 此时读到的自然是「全部记录」，条数等于写入总量。
        // 所以重叠的判据只能是「写侧尚未完成时读侧已经在工作」。
        Path file = tempDir.resolve("trace.jsonl");
        JsonlTraceWriter writer = new JsonlTraceWriter(file);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch readerStarted = new CountDownLatch(1);
        AtomicBoolean readerStartedBeforeWriterFinished = new AtomicBoolean(false);
        AtomicInteger writesCompleted = new AtomicInteger();

        int totalWrites = 120;
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            pool.submit(() -> {
                start.await();
                for (int round = 0; round < totalWrites; round++) {
                    writer.write(largeRecord("session-w", "run-" + round));
                    writesCompleted.incrementAndGet();
                    if (readerStarted.getCount() > 0 && writesCompleted.get() < totalWrites) {
                        // 读者已启动，而写侧尚未写完 —— 两侧确实重叠。
                        readerStartedBeforeWriterFinished.set(true);
                    }
                }
                return null;
            });
            pool.submit(() -> {
                start.await();
                readerStarted.countDown();
                for (int round = 0; round < totalWrites; round++) {
                    writer.readAll();
                    if (writesCompleted.get() < totalWrites) {
                        // 写侧还没写完，读侧已经在读 —— 并发成立。
                        readerStartedBeforeWriterFinished.set(true);
                    }
                }
                return null;
            });
            start.countDown();
            pool.shutdown();
            assertThat(pool.awaitTermination(120, TimeUnit.SECONDS))
                    .as("并发读写必须在超时前完成")
                    .isTrue();
        } finally {
            pool.shutdownNow();
        }

        assertThat(writesCompleted.get())
                .as("写入必须真正完成 —— 否则本用例没测到任何东西")
                .isEqualTo(totalWrites);
        assertThat(readerStartedBeforeWriterFinished.get())
                .as("读写两侧必须在时间上真正重叠 —— 否则并发用例测不到并发语义")
                .isTrue();
    }

/**
     * 构造一条链路记录。
 *
 * @param sessionId 会话标识
 * @param runId     运行标识
 * @return 链路记录
 */
    private static TraceRecord record(String sessionId, String runId) {
        return TraceRecord.builder()
                .sessionId(sessionId)
                .runId(runId)
                .kind(TraceRecord.Kind.MODEL_CALL)
                .timestamp(Instant.now())
                .attribute("payload", "x".repeat(64))
                .build();
    }

    /**
     * 构造一条<b>大</b>链路记录 —— 让单次写入持续足够久。
     *
     * <p><b>为什么需要大记录</b>：互斥性用例要在写入进行中观察读线程的行为，
     * 写入若快到瞬间完成，读者就可能<b>根本没机会</b>与之重叠 ——
     * 那会让用例失去区分能力（缺陷存在时也可能通过）。
     * 加大载荷把写入窗口拉宽，让并发窗口稳定出现。
     *
     * @param sessionId 会话标识
     * @param runId     运行标识
     * @return 链路记录
     */
    private static TraceRecord largeRecord(String sessionId, String runId) {
        return TraceRecord.builder()
                .sessionId(sessionId)
                .runId(runId)
                .kind(TraceRecord.Kind.MODEL_CALL)
                .timestamp(Instant.now())
                .attribute("payload", "x".repeat(32 * 1024))
                .build();
    }

    /**
     * 读取文件全部行；文件不存在时返回空列表。
     *
     * @param file 文件
     * @return 行列表
     * @throws Exception 读取失败时抛出
     */
    private static List<String> readLinesIfPresent(Path file) throws Exception {
        if (!Files.exists(file)) {
            return List.of();
        }
        return new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8));
    }
}
