package io.github.itaudio.agentplatform.bi.query;

/**
 * 只读账号护栏 —— 校验取数使用的数据库账号不具备写权限。
 *
 * <p><b>为什么这需要代码而不能只靠配置</b>：
 * 「用只读账号」是<b>部署配置</b>的事，而 DDL 权限往往由 DBA 在数据库侧另行授予 ——
 * 应用代码看不到。于是就出现一种危险状态：
 * 配置里写着「用 {@code bi_reader} 账号」，但那个账号实际被授予了 UPDATE 权限。
 * 应用层完全无感，写操作一路畅通。
 *
 * <p><b>本护栏的定位</b>：
 * 它校验的是<b>「当前连接使用的账号是什么」</b>这一事实，
 * 并把「必须落在白名单内」这条规则显式化。
 * 它<b>不能</b>证明数据库侧真的没授予写权限 ——
 * 那只能靠 DBA 侧的授权配置保证。
 * 本类的价值在于：把「我们以为用只读账号」变成「我们确认用的是只读账号」。
 */
public final class ReadOnlyAccountGuard {

    /** 允许的只读账号白名单。 */
    private final java.util.Set<String> allowedAccounts;

    /**
     * 以白名单创建。
     *
     * @param allowedAccounts 允许的账号清单；不可为 {@code null} 或空
     * @throws IllegalArgumentException 白名单为 {@code null} 或空时抛出
     */
    public ReadOnlyAccountGuard(java.util.Collection<String> allowedAccounts) {
        if (allowedAccounts == null || allowedAccounts.isEmpty()) {
            throw new IllegalArgumentException("只读账号白名单不能为空");
        }
        this.allowedAccounts = java.util.Set.copyOf(allowedAccounts);
    }

    /**
     * 校验当前数据库账号在只读白名单内。
     *
     * @param currentAccount 当前连接使用的账号；不可为空白
     * @throws IllegalArgumentException 账号为空白时抛出
     * @throws ReadOnlyAccountViolationException 账号不在白名单内时抛出
     */
    public void assertReadOnlyAccount(String currentAccount) {
        if (currentAccount == null || currentAccount.isBlank()) {
            throw new IllegalArgumentException("当前数据库账号不能为空");
        }
        String normalized = currentAccount.trim();
        if (!allowedAccounts.contains(normalized)) {
            throw new ReadOnlyAccountViolationException(normalized, allowedAccounts);
        }
    }

    /**
     * 只读账号违规异常。
     */
    public static class ReadOnlyAccountViolationException extends RuntimeException {

        /** 实际使用的账号。 */
        private final String account;

        /**
         * 以账号与白名单构造。
         *
         * @param account         实际使用的账号
         * @param allowedAccounts 允许的账号白名单
         */
        public ReadOnlyAccountViolationException(
                String account, java.util.Set<String> allowedAccounts) {
            super("当前数据库账号 " + account
                    + " 不在只读账号白名单内，允许的账号: " + allowedAccounts);
            this.account = account;
        }

        /**
         * 取实际使用的账号。
         *
         * @return 账号
         */
        public String account() {
            return account;
        }
    }
}
