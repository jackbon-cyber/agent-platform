package io.github.itaudio.agentplatform.adapter.vector;

/**
 * 向量列的 SQL 方言 —— 把「表结构与检索算子」从具体实现里抽出来的<b>接缝</b>。
 *
 * <p><b>为什么需要这层抽象</b>：向量检索的 SQL 若全部内联在方法里，
 * 后果是它<b>只能</b>在「装了 pgvector 的 PostgreSQL」上被真正执行 ——
 * 而本机拉不到该镜像，于是持久化语义长期处于「被跳过」状态，
 * <b>等于没有测试</b>。
 *
 * <p>把 SQL 抽成方言后，同一套<b>作用域过滤与软删除语义</b>可以在
 * 另一个真实 SQL 引擎（H2 的 PostgreSQL 兼容模式）上被完整执行 ——
 * 语义因此得到<b>始终执行</b>的守护，而不是「环境好时才算数」。
 *
 * <p><b>为什么放在 {@code adapter.vector} 而不留在记忆包里</b>：
 * 方言是<b>向量检索</b>的抽象，不是<b>长期记忆</b>的 ——
 * 知识检索（{@code KnowledgeRetrieverPort}）同样需要它。
 * 留在记忆包里会让知识检索侧<b>反向依赖记忆包</b>，
 * 而两者之间本无依赖关系。
 *
 * <p><b>本接口不引入任何技术栈类型</b>：只涉及表名、列类型名与算子文本，
 * 既不出现 JDBC 类型，也不出现数据库厂商名 ——
 * 它是「表结构约定」，不是「数据库客户端」。
 *
 * <p><b>生产默认仍是 pgvector</b>：{@link PgVectorDialect} 是唯一的生产实现，
 * 产出的 SQL 与抽接缝前<b>逐字一致</b>。
 */
public interface VectorSqlDialect {

    /**
     * 生成余弦距离表达式 —— 形参是「列」与「绑定参数」。
     *
     * <p>生产实现返回 pgvector 的 {@code <=> 算子}（配 HNSW 余弦距离索引）。
     *
     * @param columnExpression 向量列的表达式
     * @param boundExpression  绑定参数的表达式
     * @return 距离表达式
     */
    String cosineDistance(String columnExpression, String boundExpression);

    /**
     * 生成「该行的向量可参与距离计算」的<b>布尔谓词</b>表达式。
     *
     * <p><b>为什么要与 {@link #cosineDistance} 分开</b>：
     * 距离表达式返回的是<b>数值</b>，而 {@code WHERE} 的布尔位置只接受
     * {@code boolean} —— 把距离表达式放在谓词位置上，
     * PostgreSQL 会报 {@code argument of WHERE must be type boolean, not type double precision}。
     * 另建一条谓词让各方言显式表达「向量存在」这一事实。
     *
     * @param columnExpression 向量列的表达式
     * @param boundExpression  绑定参数的表达式
     * @return 布尔谓词表达式
     */
    String vectorPresencePredicate(String columnExpression, String boundExpression);

    /**
     * 声明 {@link #vectorPresencePredicate} 是否<b>消费</b>一个绑定参数。
     *
     * <p><b>为什么必须显式声明</b>：谓词表达式里的 {@code ?} 数量决定
     * {@link java.sql.PreparedStatement} 的参数总数 ——
     * 若绑定数与 SQL 里的占位符数不一致，数据库会在
     * <b>第一次执行</b>时报 {@code parameterIndex} 越界，
     * 而错误信息（"Invalid value 5 for parameterIndex"）完全不指向
     * 「某个方言少写了一个 {@code ?}」这个真实成因。
     *
     * @return 消费绑定参数时返回 {@code true}
     */
    boolean vectorPresencePredicateConsumesParameter();

    /**
     * 返回写入向量时使用的 JDBC 数组元素类型名。
     *
     * <p>生产实现为 {@code float4} —— pgvector 的 {@code vector} 列
     * 由 {@code float4[]} 承载。
     *
     * @return JDBC 数组元素类型名
     */
    String arrayElementTypeName();

    /**
     * 返回「绑定参数表达式」在<b>距离算子</b>位置上所需的类型转换。
     *
     * <p><b>为什么必须有这一层</b>：JDBC 把 {@code float4[]} 绑定成
     * PostgreSQL 的 {@code real[]}，而 pgvector 的 {@code <=>} 算子只接受
     * {@code vector} —— 二者之间<b>不存在</b>隐式转换。
     * 不加显式转换时数据库报的是
     * {@code operator does not exist: vector <=> real[]}，
     * 这条错误完全看不出「参数类型不对」。
     *
     * <p>实测（PostgreSQL 16 + pgvector，Docker 29）：
     * {@code '{1,2,3}'::real[] <=> '[1,2,3]'::vector} 报
     * {@code operator does not exist: real[] <=> vector}；
     * 而 {@code '{1,2,3}'::real[]::vector <=> '[1,2,3]'::vector} 正常返回距离值。
     *
     * <p>H2 方言返回空串 —— H2 的向量列就是 {@code REAL ARRAY}，
     * 距离函数直接接收数组，不需要任何转换。
     *
     * @param boundExpression 绑定参数的表达式
     * @return 施加在绑定参数表达式上的类型转换；不需要转换时返回空串
     */
    String vectorDistanceParameterCast(String boundExpression);

    /**
     * 返回「绑定参数表达式」在<b>布尔谓词</b>位置上所需的类型转换。
     *
     * <p><b>为什么与 {@link #vectorDistanceParameterCast} 分开</b>：
     * 布尔谓词位置上需要的不是距离算子，而是「向量存在」这一事实 ——
     * 生产方言用 {@code IS NOT NULL} 表达，绑定参数在此处<b>根本不出现</b>。
     * 若复用距离表达式，PostgreSQL 会报
     * {@code argument of WHERE must be type boolean, not type double precision} ——
     * 因为 {@code <=>} 返回的是距离（数值），不是布尔值。
     *
     * @param boundExpression 绑定参数的表达式
     * @return 施加在绑定参数表达式上的类型转换；不需要转换时返回空串
     */
    String vectorPresenceParameterCast(String boundExpression);

    /**
     * 生成「同一来源标识重复写入时执行更新而非新增副本」的整条 INSERT 语句。
     *
     * <p><b>为什么这属于方言</b>：
     * 重复写入的处理方式<b>因数据库而异</b> ——
     * PostgreSQL 用 {@code INSERT ... ON CONFLICT ... DO UPDATE}，
     * 而「重复写入即新增副本」是<b>数据损坏</b>而非可接受的语义：
     * 知识摄取是幂等重试的常态，同一来源标识被摄取两次必须只对应一份生效文档，
     * 否则「哪条才是最新的」无从判断，检索结果的正确性随之失去依据。
     *
     * <p><b>为什么方言生成整条语句而不只是冲突子句</b>：
     * PostgreSQL 的 {@code ON CONFLICT} 是 INSERT 的<b>后缀</b>，
     * 而 H2 的 {@code MERGE INTO ... KEY (...)} 是<b>另一种句式</b> ——
     * 它的 {@code KEY} 子句出现在 {@code VALUES} <b>之前</b>。
     * 只抽「冲突子句」无法同时表达这两种句式，
     * 强行抽象会让方言实现里出现「拼一半再拼另一半」的拼接逻辑 ——
     * 那比直接生成整条语句更容易出错。
     *
     * <p><b>为什么不能靠「先删后插」绕开</b>：
     * 先删后插存在一个窗口 —— 两者之间该来源在库里<b>不存在</b>，
     * 此刻到达的检索会漏掉这条文档。
     * 单条 upsert 没有这个窗口。
     *
     * @param tableName       目标表名
     * @param insertColumns   待插入的列清单（逗号分隔）
     * @param placeholders    值占位符清单（逗号分隔，与列清单一一对应）
     * @param conflictColumns 冲突键列清单（逗号分隔）
     * @param updateColumns   需要被更新的列清单（逗号分隔，与冲突键列不重叠）
     * @return 完整的 upsert 语句
     */
    String upsertStatement(
            String tableName,
            String insertColumns,
            String placeholders,
            String conflictColumns,
            String updateColumns);
}
