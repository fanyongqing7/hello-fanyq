import java.util.Map;
import java.util.function.LongUnaryOperator;

/** 三种互斥的订单计价策略。所有金额均为非负整数分，活动资格由调用方事先核定。 */
public class PriceRules {
    // 固定三条业务编码，Map.of 在初始化时就会拒绝重复键和空值。
    private static final Map<String, LongUnaryOperator> RULES = Map.of(
        // 无优惠也有明确编码，避免把缺失或拼错的编码当成原价。
        "BASE", cents -> cents,
        // 九折按优惠额向下取整。先除以十，避免大额订单先乘后除时溢出。
        "VIP", cents -> cents - cents / 10,
        // 恰好满 100 元也减 20 元，门槛以下保持原价，整单只减一次。
        "CUT", cents -> cents >= 10_000 ? cents - 2_000 : cents
    );

    /** 按已核定的活动编码返回应付分数。输入无效时拒绝报价，策略违反金额约定时中断结算。 */
    static long quote(String code, long cents) {
        // 入口先排除退款金额和缺失的活动，避免把空键传入不可修改的 Map。
        if (cents < 0 || code == null) {
            throw new IllegalArgumentException("需要非负订单金额与活动编码");
        }
        // 只有注册过的规则允许参与报价，未知编码不能悄悄改成原价。
        LongUnaryOperator rule = RULES.get(code);
        if (rule == null) {
            throw new IllegalArgumentException("未知活动编码");
        }
        // 只调用一个策略，所有策略共用同一套金额范围检查。
        long due = rule.applyAsLong(cents);
        if (due < 0 || due > cents) {
            throw new IllegalStateException("优惠后金额越界");
        }
        return due;
    }

    /** 校验门槛、舍入、极端金额和拒绝路径，任何偏差都让本次自检失败。 */
    public static void main(String[] args) {
        // 这组样本能发现满减边界写成大于、舍入方向颠倒和先乘后除溢出。
        if (quote("BASE", 0) != 0 || quote("CUT", 9_999) != 9_999
                || quote("CUT", 10_000) != 8_000 || quote("VIP", 10_001) != 9_001
                || quote("VIP", Long.MAX_VALUE) != Long.MAX_VALUE - Long.MAX_VALUE / 10) {
            throw new AssertionError("报价不符合约定");
        }
        // 逐个验证缺失、空白和未知编码不会退回原价。
        for (String code : new String[] {null, "", "NONE"}) {
            // 错误编码一旦产生报价就是失败，断言错误不会被参数异常分支捕获。
            try {
                quote(code, 10_000);
                throw new AssertionError("无效编码被接受");
            } catch (IllegalArgumentException expected) {
                // 记录实际拒绝原因，确认执行了对应的输入校验。
                System.out.println(expected.getMessage());
            }
        }
        // 退款不属于报价，合法活动编码也不能让负数通过。
        try {
            quote("BASE", -1);
            throw new AssertionError("负金额被接受");
        } catch (IllegalArgumentException expected) {
            // 只接受预期的参数异常，其余错误由运行时原样报告。
            System.out.println(expected.getMessage());
        }
        // 所有断言通过后打印同一金额下的两个合法报价，便于人工对照。
        System.out.println("VIP=" + quote("VIP", 10_001) + " CUT=" + quote("CUT", 10_001));
    }
}
