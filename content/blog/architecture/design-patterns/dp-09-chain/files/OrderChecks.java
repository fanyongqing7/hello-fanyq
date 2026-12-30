import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/** 用固定顺序的校验链演示首个拒绝、技术故障和空链配置的不同处理方式。 */
public class OrderChecks {
    /** 只读请求快照。库存值只用于演示预检，不能据此推断下单时仍有库存。 */
    record Order(int quantity, int available, boolean blocked) {}

    /** PASS 表示继续，其他枚举值既是停止信号，也是调用方可处理的业务原因。 */
    enum Result { PASS, INVALID_QUANTITY, NO_STOCK, BLOCKED }

    // 使用只读有序快照，避免调用方在校验途中增删节点。
    private final List<Function<Order, Result>> steps;

    /** 按传入顺序装配处理器，拒绝没有任何校验的配置，空节点由 copyOf 拒绝。 */
    OrderChecks(List<Function<Order, Result>> rules) {
        // 下单场景不允许因遗漏配置而全部放行。
        if (rules.isEmpty()) {
            throw new IllegalArgumentException("校验链为空");
        }
        // 复制列表结构，处理器自身也必须能够安全复用。
        steps = List.copyOf(rules);
    }

    /** 返回首个业务拒绝原因。技术异常保留原始上下文，交给调用方决定是否重试。 */
    Result check(Order order) {
        // 禁止节点在缺少请求时自行决定默认值。
        Objects.requireNonNull(order, "缺少订单");
        // 本次请求使用局部迭代器，另一次调用始终从头开始。
        for (var step : steps) {
            // 空结果属于实现错误，不能按校验通过处理。
            Result result = Objects.requireNonNull(step.apply(order), "节点未返回结果");
            // 首个拒绝决定返回值，失败后的节点不得继续执行。
            if (result != Result.PASS) {
                return result;
            }
        }
        // 所有节点都明确通过，调用方才可以尝试正式下单。
        return Result.PASS;
    }

    /** 以互相重叠的拒绝条件验证优先级，并用必定抛错的末节点验证短路。 */
    public static void main(String[] args) {
        // 第一关排除无效数量，避免负数绕过库存比较。
        Function<Order, Result> quantity = o -> o.quantity() > 0 ? Result.PASS : Result.INVALID_QUANTITY;
        // 第二关预判是否有足够库存，等于库存时允许进入风控。
        Function<Order, Result> stock = o -> o.quantity() <= o.available() ? Result.PASS : Result.NO_STOCK;
        // 第三关用布尔值模拟风控已返回的业务结论。
        Function<Order, Result> risk = o -> o.blocked() ? Result.BLOCKED : Result.PASS;
        // 同一条链多次调用，既覆盖首个拒绝，又覆盖全部通过。
        OrderChecks chain = new OrderChecks(List.of(quantity, stock, risk));
        if (chain.check(new Order(0, 1, true)) != Result.INVALID_QUANTITY
                || chain.check(new Order(3, 2, true)) != Result.NO_STOCK
                || chain.check(new Order(2, 2, true)) != Result.BLOCKED
                || chain.check(new Order(2, 2, false)) != Result.PASS) {
            throw new AssertionError("结果或顺序不符合约定");
        }
        // 替换末节点，模拟风控服务没有给出任何业务结论。
        IllegalStateException offline = new IllegalStateException("风控不可用");
        Function<Order, Result> unavailable = order -> {
            // 只要走到此处就必须中止，便于验证前置拒绝是否真的短路。
            throw offline;
        };
        OrderChecks broken = new OrderChecks(List.of(quantity, stock, unavailable));
        // 库存不足时不会触发故障节点。
        if (broken.check(new Order(3, 2, false)) != Result.NO_STOCK) {
            throw new AssertionError("库存应优先拒绝");
        }
        // 库存足够时应触达末节点，技术异常不能被改写成业务结果。
        try {
            broken.check(new Order(2, 2, false));
            throw new AssertionError("风控故障被忽略");
        } catch (IllegalStateException failure) {
            // 核对异常身份，排除其他编程错误造成的假阳性。
            if (failure != offline) {
                throw failure;
            }
            System.out.println(failure.getMessage());
        }
        // 缺少整条校验链时，应在装配时失败而非接单后放行。
        try {
            new OrderChecks(List.of());
            throw new AssertionError("空链被接受");
        } catch (IllegalArgumentException expected) {
            // 确认配置错误在启动阶段暴露。
            System.out.println(expected.getMessage());
        }
        // 打印关键业务结果，方便观察同一请求切换库存后的变化。
        System.out.println(chain.check(new Order(3, 2, true)) + " → " + chain.check(new Order(3, 3, true)));
    }
}
