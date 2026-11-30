package io.github.itaudio.agentplatform.loop.demo;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeDriverService;
import org.openqa.selenium.chrome.ChromeOptions;

/**
 * 本地浏览器驱动 —— 驱动<b>已装</b>的 Chrome，不下载浏览器。
 *
 * <p><b>为什么不下载浏览器</b>：
 * Selenium Manager 会自动下载匹配版本的浏览器与驱动，
 * 那需要几百 MB 的网络流量与磁盘空间，
 * 而本机<b>已经装了 Chrome</b> ——
 * 重复下载一份既慢又没有意义。
 * 因此这里显式指向本机 Chrome 二进制。
 *
 * <p><b>驱动版本必须与 Chrome 主版本一致</b>：
 * chromedriver 与 Chrome 主版本不一致时会直接报
 * 「session not created: This version of ChromeDriver only supports Chrome version N」——
 * 那是<b>版本不匹配</b>，不是「浏览器没装」。
 * 因此驱动路径可由系统属性显式指定：
 * {@code -Ddemo.webdriver.chromedriver=D:/tools/chromedriver/chromedriver.exe}。
 *
 * <p><b>为什么关闭窗口内的日志与密码管理器</b>：
 * 无头模式下弹出密码保存提示会让页面加载卡住，
 * 而那与被测逻辑无关 ——
 * 与其等超时，不如把无关的干扰源关掉。
 */
final class LocalChromeDriver {

    /** Chrome 二进制的候选路径 —— 按平台习惯依次尝试。 */
    private static final List<String> CHROME_BINARY_CANDIDATES = List.of(
            "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
            "C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe",
            "/usr/bin/google-chrome",
            "/usr/bin/chromium",
            "/usr/bin/chromium-browser",
            "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome");

    /** chromedriver 路径的系统属性键 —— 未指定时按候选路径查找。 */
    static final String CHROMEDRIVER_PROPERTY = "demo.webdriver.chromedriver";

    /**
     * 本机已安装的 chromedriver 候选路径 —— 与本仓库的本地验证环境对应。
     *
     * <p><b>为什么把它写进候选列表</b>：
     * Selenium Manager 在找不到驱动时会<b>联网</b>去下载，
     * 而那一步在受限网络里会一直等到超时（实测约 5 分钟），
     * 表现为「测试卡住」而不是「快速失败」。
     * 把已知路径列进来，驱动能就地命中，Manager 根本不会被触发。
     */
    private static final List<String> CHROMEDRIVER_BINARY_CANDIDATES = List.of(
            "D:\\tools\\chromedriver\\chromedriver.exe",
            "C:\\Program Files\\Google\\Chrome\\Application\\chromedriver.exe",
            "C:\\Program Files (x86)\\Google\\Chrome\\Application\\chromedriver.exe",
            "/usr/local/bin/chromedriver",
            "/usr/bin/chromedriver");

    /**
     * 私有构造函数 —— 本类是工具类。
     */
    private LocalChromeDriver() {
    }

    /**
     * 创建本地 Chrome 驱动。
     *
     * @return 浏览器驱动；调用方负责退出
     */
    static WebDriver create() {
        ChromeOptions options = new ChromeOptions();
        options.addArguments("--headless=new");
        options.addArguments("--no-sandbox");
        options.addArguments("--disable-dev-shm-usage");
        options.addArguments("--disable-gpu");
        options.addArguments("--window-size=1280,1024");
        // 关掉与被测逻辑无关的干扰源 —— 密码保存提示会让无头浏览器卡在弹窗上。
        options.addArguments("--no-first-run");
        options.addArguments("--no-default-browser-check");
        options.addArguments("--disable-notifications");
        options.addArguments("--disable-popup-blocking");
        options.addArguments("--disable-features=PasswordManagerEnabled,Translate");
        // 让页面访问不必等待真实网络 —— 端点是本机进程内的 HTTP。
        options.addArguments("--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE localhost, EXCLUDE 127.0.0.1");

        String binary = locateChromeBinary();
        if (binary != null) {
            options.setBinary(binary);
        }
        String driverPath = locateChromeDriver();
        if (driverPath != null) {
            System.setProperty(ChromeDriverService.CHROME_DRIVER_EXE_PROPERTY, driverPath);
        }
        return new ChromeDriver(options);
    }

    /**
     * 定位本机 Chrome 二进制。
     *
     * @return Chrome 路径；未找到时返回 {@code null}（交给 Selenium 自行判定）
     */
    static String locateChromeBinary() {
        String configured = System.getProperty("demo.webdriver.chrome.binary");
        if (configured != null && !configured.isBlank() && new File(configured).isFile()) {
            return configured;
        }
        for (String candidate : CHROME_BINARY_CANDIDATES) {
            if (new File(candidate).isFile()) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 定位 chromedriver 可执行文件。
     *
     * <p><b>为什么找不到时不立刻报错</b>：
     * 驱动也可能已随 Chrome 装在别处 ——
     * 先交给 Selenium Manager 判定，
     * 它给出的错误信息（缺驱动 / 版本不匹配）比我们自己编的更准确。
     *
     * @return chromedriver 路径；未找到时返回 {@code null}
     */
    static String locateChromeDriver() {
        String configured = System.getProperty(CHROMEDRIVER_PROPERTY);
        if (configured != null && !configured.isBlank()) {
            Path path = Path.of(configured);
            if (Files.isRegularFile(path)) {
                return path.toAbsolutePath().toString();
            }
        }
        for (String candidate : CHROMEDRIVER_BINARY_CANDIDATES) {
            if (new File(candidate).isFile()) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 判断浏览器环境是否齐备 —— Chrome 二进制与 chromedriver 都在位才算齐备。
     *
     * <p><b>为什么不做版本匹配校验</b>：
     * 版本不匹配会在创建驱动时报「session not created」——
     * 那条消息已经足够定位，
     * 而在这里再做一次版本比对，等于把同一件事实现两遍，
     * 两遍实现迟早会不一致。
     *
     * @return 齐备返回 {@code true}
     */
    static boolean isAvailable() {
        return locateChromeBinary() != null && locateChromeDriver() != null;
    }

    /**
     * 返回当前环境的驱动可用性说明 —— 供测试在跳过时给出可定位的原因。
     *
     * @return 说明文本
     */
    static String availabilityNote() {
        String binary = locateChromeBinary();
        String driver = locateChromeDriver();
        return String.format(
                Locale.ROOT,
                "Chrome 二进制: %s；chromedriver: %s（可通过 -D%s 指定）",
                binary == null ? "未找到" : binary,
                driver == null ? "未找到" : driver,
                CHROMEDRIVER_PROPERTY);
    }
}
