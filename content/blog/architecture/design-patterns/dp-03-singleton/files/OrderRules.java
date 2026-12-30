import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** 订单号规则只编译一次。导出任务共享规则，各自创建匹配器。 */
public final class OrderRules {
    // 示例限定订单号为 OD 加六位十进制数字，编译结果可由多个线程并发读取。
    private final Pattern format = Pattern.compile("OD[0-9]{6}");

    /** 限制外部直接构造，让本类的常规调用者统一通过 instance 访问。 */
    private OrderRules() {}

    /** 把唯一实例放进独立的类，直到首次读取该字段才触发持有类初始化。 */
    private static final class Holder {
        // 由类初始化协议协调首次创建并安全发布，业务代码不再维护锁。
        static final OrderRules INSTANCE = new OrderRules();
    }

    /** 返回本次类定义持有的共享规则。初始化异常交给调用方处理。 */
    public static OrderRules instance() {
        // 这里读取对象引用，不能被编译器当成基本类型或字符串常量内联。
        return Holder.INSTANCE;
    }

    /** 检查完整订单号。缺失值与格式错误都返回 false，避免输出脏数据。 */
    public boolean accepts(String orderId) {
        // 空值不进入正则匹配。每次调用独享有游标状态的 Matcher。
        return orderId != null && format.matcher(orderId).matches();
    }

    /** 并发取实例，再检查边界值。线程中断、任务失败或超时均使自检失败。 */
    public static void main(String[] args) throws Exception {
        // 线程数与任务数固定，避免把一次性演示变成压力测试。
        var pool = Executors.newFixedThreadPool(4);
        try {
            // 交给工作线程首次访问 Holder。限时未完成的任务会被取消，取值时会报错。
            Callable<OrderRules> lookup = OrderRules::instance;
            var results = pool.invokeAll(List.of(lookup, lookup, lookup, lookup), 5, TimeUnit.SECONDS);
            // 比较引用身份，不能让自定义 equals 掩盖重复创建。
            for (var result : results) {
                // 任何一次读取拿到另一份对象，都违反本例约定。
                if (result.get() != instance()) {
                    throw new AssertionError("同一份规则出现多个实例");
                }
            }
        } finally {
            // 即使某个任务异常也释放线程池，以免阻止进程退出。
            pool.shutdownNow();
        }

        // 覆盖首尾数字、空输入、长度不足和多余字符。
        var rules = instance();
        if (!rules.accepts("OD000000") || !rules.accepts("OD999999")
                || rules.accepts(null) || rules.accepts("") || rules.accepts("OD12345")
                || rules.accepts("OD123456X")) {
            throw new AssertionError("订单号格式校验不符合约定");
        }
        // 只有引用与业务规则都符合预期才输出成功标记。
        System.out.println("PASS OrderRules");
    }
}
