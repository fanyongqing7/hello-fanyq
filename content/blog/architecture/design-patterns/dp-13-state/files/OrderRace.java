import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 用两个来自同一时刻的状态快照模拟付款和取消竞争，明确区分迁移决定与提交结果。
 * 状态图无环，单进程的引用比较足以演示旧快照失效。跨进程仍需共享存储。
 */
public final class OrderRace {
    /** 事件均已由上游检查来源，示例只处理生命周期，不接入真实支付服务。 */
    enum Event { PAY, CANCEL, SHIP }

    /** 枚举常量只保存所有订单共用的迁移规则，每笔订单的当前值由调用方持有。 */
    enum State {
        WAITING {
            // 待支付订单只接受支付确认或取消。由调用方负责持久化迁移结果。
            @Override State next(Event event) {
                // 逐项列出合法后继，避免将将来新增的事件默认为取消。
                return switch (event) {
                    // 已核实的到账通知允许订单进入履约阶段。
                    case PAY -> PAID;
                    // 用户取消后，订单不再允许发货。
                    case CANCEL -> CANCELLED;
                    // 待支付时没有发货资格，沿用统一拒绝路径。
                    case SHIP -> super.next(event);
                };
            }
        },
        PAID {
            /** 支付完成后只允许进入发货流程，重复支付与退款需交给外层核对。 */
            @Override State next(Event event) {
                // 仅发货能推动本示例的已支付订单离开当前状态。
                if (event == Event.SHIP) return SHIPPED;
                // 其余情况交由公共拒绝逻辑报告原状态和事件。
                return super.next(event);
            }
        },
        // 两种终态都没有后继，继承默认拒绝行为。
        CANCELLED, SHIPPED;

        /** 拒绝状态表中未放行的事件，保留原状态与事件供调用者分流处理。 */
        State next(Event event) {
            throw new IllegalStateException(this + " cannot accept " + event);
        }
    }

    /** 固定先后顺序重放两个请求，校验第二次提交不能覆盖第一笔结果。 */
    static void race(Event first, Event second, State expected) {
        // 两个读取都发生在写入之前，确定性地重现并发请求读到相同旧值的情形。
        var order = new AtomicReference<>(State.WAITING);
        State a = order.get();
        State b = order.get();

        // 各按读取的快照提议迁移，提交时原子检查当前状态是否仍与快照一致。
        boolean won = order.compareAndSet(a, a.next(first));
        boolean stale = order.compareAndSet(b, b.next(second));

        // 同时检查提交次数与最终值，避免仅验证最终值而漏掉重复成功。
        if (!won || stale || order.get() != expected) {
            throw new AssertionError(first + " / " + second + " -> " + order.get());
        }
        // 输出先后关系，读者可直接核对颠倒提交顺序后的差异。
        System.out.println(first + " accepted, " + second + " stale -> " + order.get());
    }

    /** 无需外部参数。验证两种竞争顺序和全部状态事件组合，失败时抛出断言错误。 */
    public static void main(String[] args) {
        // 两种合法首写都要验证，以防实现意外地给某种请求固定优先级。
        race(Event.PAY, Event.CANCEL, State.PAID);
        race(Event.CANCEL, Event.PAY, State.CANCELLED);

        // 表格以状态、事件的枚举声明顺序排列，null 表示需要交给外层处理。
        State[][] targets = {
            {State.PAID, State.CANCELLED, null},
            {null, null, State.SHIPPED},
            {null, null, null},
            {null, null, null}
        };
        // 包括终态在内逐行检查，防止遗忘已取消订单的晚到事件。
        for (State state : State.values()) {
            // 每行覆盖三个事件，分别验证合法后继和拒绝路径。
            for (Event event : Event.values()) {
                State expected = targets[state.ordinal()][event.ordinal()];
                // 合法路径必须给出明确后继，不能用空值假装拒绝。
                try {
                    State actual = Objects.requireNonNull(state.next(event));
                    // 返回任何非预期状态都表示迁移规则与约定不符。
                    if (actual != expected) throw new AssertionError(state + " / " + event);
                } catch (IllegalStateException rejected) {
                    // 只有表格标明拒绝的格子才允许抛出迁移异常，其他异常保留原始上下文。
                    if (expected != null) throw new AssertionError("Expected " + expected, rejected);
                }
            }
        }
        // 仅在全部断言通过后报告结果，普通 java 命令无需开启 -ea。
        System.out.println("12 transitions checked");
    }
}
