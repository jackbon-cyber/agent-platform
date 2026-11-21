-- =====================================================================
-- BI 演示数据 —— 表结构
--
-- 【口径与语义层的一致性】
-- 本文件的字段与 agent-platform-bi 的本体定义严格对应：
--   本体指标 total_sales_amount 的口径 = SUM(amount_paid - refund_amount)
--   本体维度 region  列在 sales_order.region
--   本体维度 quarter 列在 sales_order.quarter
--   本体实体 sales_order 映射到本表的 id/amount_paid/refund_amount/status/region/quarter/order_time
--
-- 【为什么放在 init/ 而不是 migrations/】
-- 这是演示用的一次性初始化脚本，不是生产迁移。
-- 生产环境的表结构变更必须走 Flyway/Liquibase，见 docs/secondary-development.md。
--
-- 【只读账号】
-- bi_reader 只有 SELECT 权限 —— 这是「可执行 SQL 走只读账号」这条约束的
-- 真正落点。应用层的 ReadOnlyGuard 只是第二道防线。
-- =====================================================================

-- ---------------------------------------------------------------------
-- 销售订单表
-- ---------------------------------------------------------------------
DROP TABLE IF EXISTS sales_order;
CREATE TABLE sales_order (
    id              BIGSERIAL PRIMARY KEY,
    -- 支付金额（分）。口径中的 amount_paid。
    amount_paid     BIGINT      NOT NULL,
    -- 退款金额（分）。口径中的 refund_amount，冲减销售额。
    refund_amount   BIGINT      NOT NULL DEFAULT 0,
    -- 订单状态。口径表达式过滤 status = 'PAID'。
    status          VARCHAR(32) NOT NULL,
    -- 大区。维度 region 的列。
    region          VARCHAR(32) NOT NULL,
    -- 季度。维度 quarter 的列，格式形如 2026Q1。
    quarter         VARCHAR(16) NOT NULL,
    -- 下单时间。
    order_time      TIMESTAMP   NOT NULL
);

COMMENT ON TABLE  sales_order               IS '销售订单（BI 演示表）';
COMMENT ON COLUMN sales_order.amount_paid   IS '支付金额（分），口径 SUM(amount_paid - refund_amount)';
COMMENT ON COLUMN sales_order.refund_amount IS '退款金额（分），冲减销售额';
COMMENT ON COLUMN sales_order.region        IS '大区，维度 region 的物理列';
COMMENT ON COLUMN sales_order.quarter       IS '季度，维度 quarter 的物理列';

CREATE INDEX idx_sales_order_region  ON sales_order (region);
CREATE INDEX idx_sales_order_quarter ON sales_order (quarter);

-- ---------------------------------------------------------------------
-- 只读账号
--
-- bi_reader：应用连接取数使用的账号，只有 SELECT。
-- 注意 pg_hba 需允许该账号以密码方式登录（见 docker-compose.yml 的环境变量）。
-- ---------------------------------------------------------------------
DROP ROLE IF EXISTS bi_reader;
CREATE ROLE bi_reader LOGIN PASSWORD 'bi_reader_pwd';

GRANT CONNECT ON DATABASE agent_platform_bi TO bi_reader;
GRANT USAGE   ON SCHEMA public            TO bi_reader;
GRANT SELECT  ON ALL TABLES IN SCHEMA public TO bi_reader;
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT ON TABLES TO bi_reader;
