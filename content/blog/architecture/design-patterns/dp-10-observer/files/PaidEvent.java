import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** 单线程演示同步观察者的失败顺序和重放效果，不涉及真实支付、事务或外部通知。 */
public class PaidEvent {
    /** 同一笔支付的每次重放都携带原流水号，所有监听器读到相同的事实。 */
    record Paid(String paymentId) {}

    /** 按注册顺序同步通知，只要一个监听器抛错，就把异常交还发布者。 */
    static void publish(Paid event, List<Consumer<Paid>> listeners) {
        // 当前调用栈逐个执行，异常自然终止遍历，不在这里假装所有副作用都能回滚。
        for (Consumer<Paid> listener : listeners) {
            // 交付同一份不可变事件，监听器自行决定如何处理重复通知。
            listener.accept(event);
        }
    }

    /** 首次发布时通知节点失败，恢复后重放同一事件，断言积分只记一次且报表最终收到。 */
    public static void main(String[] args) {
        // 仅在演示进程中保留已入账的流水号。每条记录代表固定的 100 积分。
        Set<String> credited = new HashSet<>();
        List<String> trace = new ArrayList<>();
        Paid payment = new Paid("P-42");

        // 只有首次插入流水号才计算一笔积分，重复交付只记一条跳过记录。
        Consumer<Paid> points = event ->
            trace.add(credited.add(event.paymentId()) ? "入账" : "跳过重复积分");
        // 故障监听器故意在通知送出前抛错，便于观察同步调用的中止位置。
        IllegalStateException unavailable = new IllegalStateException("通知不可用");
        Consumer<Paid> broken = event -> {
            // 记录确实到达通知步骤，再把同一个异常对象交给发布者。
            trace.add("通知失败");
            throw unavailable;
        };
        // 这两个无故障监听器只记录执行顺序，不产生外部副作用。
        Consumer<Paid> notify = event -> trace.add("通知成功");
        // 报表排在最后，用它的缺席辨别首次发布是否中途停止。
        Consumer<Paid> report = event -> trace.add("更新报表");

        // 失败必须传播给发布者，便于决定是否重放。
        try {
            publish(payment, List.of(points, broken, report));
            throw new AssertionError("通知异常未传回发布者");
        } catch (IllegalStateException failure) {
            // 只接受预先安排的异常，其他系统错误仍应保留现场。
            if (failure != unavailable) {
                throw failure;
            }
            // 发布失败后，前一项副作用仍在，后一项尚未开始。
            if (!trace.equals(List.of("入账", "通知失败")) || !credited.contains("P-42")) {
                throw new AssertionError(trace.toString(), failure);
            }
            System.out.println(trace);
        }

        // 模拟组件恢复，清除观测记录但保留积分流水，用相同支付号重放。
        trace.clear();
        publish(payment, List.of(points, notify, report));
        // 二次通知仍会到达积分监听器，但不应产生第二笔入账。
        if (!trace.equals(List.of("跳过重复积分", "通知成功", "更新报表")) || credited.size() != 1) {
            throw new AssertionError(trace);
        }
        // 在测试进程内，积分总数由唯一流水记录数推导。
        System.out.println(trace + " 积分=" + credited.size() * 100);
    }
}
