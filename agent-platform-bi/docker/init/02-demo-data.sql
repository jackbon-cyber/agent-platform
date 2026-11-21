-- =====================================================================
-- BI 演示数据 —— 数据装载
--
-- 【口径一致性】
-- 演示数据的数值必须与语义层的口径一致 ——
-- 也就是说，本表里 SUM(amount_paid - refund_amount) 的结果，
-- 就是「销售额」指标在该口径下的取值。
-- 若这里灌入的数与口径算出的数对不上，演示就失去意义：
-- 用户看到的数字和口径解释的数字会打架。
--
-- 【数据规模】
-- 刻意做到「一个季度一张表」的规模 —— 足以演示跨大区、跨季度的聚合，
-- 又小到可以用肉眼核对答案。
-- =====================================================================

INSERT INTO sales_order (amount_paid, refund_amount, status, region, quarter, order_time) VALUES
  -- 2026Q1 华东区
  (12000000,   0, 'PAID', '华东区', '2026Q1', TIMESTAMP '2026-01-08 10:15:00'),
  ( 8500000, 500000, 'PAID', '华东区', '2026Q1', TIMESTAMP '2026-01-19 14:32:00'),
  ( 5200000,   0, 'PAID', '华东区', '2026Q1', TIMESTAMP '2026-02-03 09:08:00'),
  ( 9600000, 300000, 'PAID', '华东区', '2026Q1', TIMESTAMP '2026-02-21 16:45:00'),
  ( 4300000,   0, 'PAID', '华东区', '2026Q1', TIMESTAMP '2026-03-11 11:27:00'),
  -- 2026Q1 华北区
  ( 7800000,   0, 'PAID', '华北区', '2026Q1', TIMESTAMP '2026-01-15 08:50:00'),
  ( 6100000, 200000, 'PAID', '华北区', '2026Q1', TIMESTAMP '2026-02-10 13:22:00'),
  ( 8800000,   0, 'PAID', '华北区', '2026Q1', TIMESTAMP '2026-03-05 17:41:00'),
  -- 2026Q1 华南区
  ( 5400000,   0, 'PAID', '华南区', '2026Q1', TIMESTAMP '2026-01-22 10:05:00'),
  ( 6700000, 150000, 'PAID', '华南区', '2026Q1', TIMESTAMP '2026-02-28 15:36:00'),
  -- 2026Q1 未支付订单 —— 口径表达式过滤 status = 'PAID'，这些不计入销售额
  ( 9900000,   0, 'PENDING', '华东区', '2026Q1', TIMESTAMP '2026-01-30 19:00:00'),
  ( 4500000,   0, 'CANCELLED', '华北区', '2026Q1', TIMESTAMP '2026-02-14 12:11:00'),
  -- 2026Q2 华东区
  (13500000,   0, 'PAID', '华东区', '2026Q2', TIMESTAMP '2026-04-06 09:30:00'),
  (10200000, 400000, 'PAID', '华东区', '2026Q2', TIMESTAMP '2026-04-24 14:55:00'),
  (11800000,   0, 'PAID', '华东区', '2026Q2', TIMESTAMP '2026-05-17 11:20:00'),
  ( 7200000, 250000, 'PAID', '华东区', '2026Q2', TIMESTAMP '2026-06-04 16:48:00'),
  -- 2026Q2 华北区
  ( 9100000,   0, 'PAID', '华北区', '2026Q2', TIMESTAMP '2026-04-12 10:44:00'),
  ( 8300000, 300000, 'PAID', '华北区', '2026Q2', TIMESTAMP '2026-05-28 13:19:00'),
  -- 2026Q2 华南区
  ( 6200000,   0, 'PAID', '华南区', '2026Q2', TIMESTAMP '2026-04-20 09:05:00'),
  ( 7600000, 100000, 'PAID', '华南区', '2026Q2', TIMESTAMP '2026-06-11 15:02:00'),
  -- 2026Q2 其他大区
  ( 3900000,   0, 'PAID', '西南区', '2026Q2', TIMESTAMP '2026-05-06 11:58:00');

-- ---------------------------------------------------------------------
-- 演示口径自检
--
-- 这些断言让「演示数据与语义层口径一致」这条要求<b>可执行</b>，
-- 而不是靠人肉核对。若日后有人改了演示数据但没改口径，
-- 装载脚本会直接失败而不是悄悄产出一个对不上的数字。
-- ---------------------------------------------------------------------
DO $$
DECLARE
    q1_east  BIGINT;
    q1_all   BIGINT;
    q2_east  BIGINT;
    pending  BIGINT;
BEGIN
    -- 2026Q1 华东区销售额（已支付口径）
    SELECT SUM(amount_paid - refund_amount) INTO q1_east
      FROM sales_order WHERE status = 'PAID' AND quarter = '2026Q1' AND region = '华东区';

    IF q1_east <> 38800000 THEN
        RAISE EXCEPTION '演示数据与口径不一致：2026Q1 华东区销售额应为 38800000，实际为 %', q1_east;
    END IF;

    -- 2026Q1 全区销售额
    SELECT SUM(amount_paid - refund_amount) INTO q1_all
      FROM sales_order WHERE status = 'PAID' AND quarter = '2026Q1';

    IF q1_all <> 73250000 THEN
        RAISE EXCEPTION '演示数据与口径不一致：2026Q1 全区销售额应为 73250000，实际为 %', q1_all;
    END IF;

    -- 2026Q2 华东区销售额
    SELECT SUM(amount_paid - refund_amount) INTO q2_east
      FROM sales_order WHERE status = 'PAID' AND quarter = '2026Q2' AND region = '华东区';

    IF q2_east <> 42050000 THEN
        RAISE EXCEPTION '演示数据与口径不一致：2026Q2 华东区销售额应为 42050000，实际为 %', q2_east;
    END IF;

    -- 未支付订单必须被口径排除 —— 否则「销售额」会把待付款也算进去
    SELECT COUNT(*) INTO pending FROM sales_order WHERE status <> 'PAID';

    IF pending <> 2 THEN
        RAISE EXCEPTION '演示数据与口径不一致：应有 2 条非 PAID 订单用于验证口径过滤，实际为 %', pending;
    END IF;

    RAISE NOTICE '演示数据口径自检通过：2026Q1 华东区 %, 2026Q1 全区 %, 2026Q2 华东区 %',
        q1_east, q1_all, q2_east;
END $$;
