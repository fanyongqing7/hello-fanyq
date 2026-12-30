import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** T1 持有 gate，观察 T2 争锁时的中断标志。普通字段等确认 T2 终止后再由 T1 读取。 */
public final class ThreadSignals {
    // 保存进入监视器时、抛出中断异常后、恢复中断后的标志，分别与期望值核对。
    private boolean entered;
    private boolean caught;
    private boolean restored;
    // 无异常或未执行时保留 true，防止实验未命中中断路径却读到默认 false 造成误判。
    private boolean afterThrow = true;

    /** 运行一次有界观察。若未观察到争用、中断或目标线程终止则显式报错。 */
    public static void main(String[] args) throws InterruptedException, TimeoutException {
        // 主线程充当 T1。用独立的门锁，避免占用 join 实现需要的 Thread 实例监视器。
        Object gate = new Object();
        ThreadSignals result = new ThreadSignals();

        // T2 在争锁时被中断，获取 gate 后先检查标志，再调用可中断方法观察差别。
        Thread t2 = new Thread(() -> {
            // 只有 T1 退出临界区后 T2 才能继续，普通的 synchronized 争用不会抛出中断异常。
            synchronized (gate) {
                result.entered = Thread.currentThread().isInterrupted();
            }
            // 已有中断标志时 sleep 应立即抛出异常。若标志丢失，短暂等待后由 T1 检出失败。
            try {
                Thread.sleep(100);
            } catch (InterruptedException expected) {
                // 确认进入了中断处理路径，并在恢复之前记录异常是否清除了标志。
                result.caught = true;
                result.afterThrow = Thread.currentThread().isInterrupted();
                // Runnable 无法直接抛出受检异常，这里恢复取消信号并结束线程。
                Thread.currentThread().interrupt();
                result.restored = Thread.currentThread().isInterrupted();
            }
        }, "T2");

        // 在启动 T2 之前持有 gate，使竞争状态持续到 T1 完成观察。
        synchronized (gate) {
            t2.start();
            long start = System.nanoTime();
            // 仅在实验里轮询线程快照，业务线程不要用 getState 代替同步协议。
            while (t2.getState() != Thread.State.BLOCKED) {
                // 极端调度延迟或误改锁对象时停止观察，避免无限等待。
                if (System.nanoTime() - start >= TimeUnit.SECONDS.toNanos(3)) {
                    throw new TimeoutException("未观察到 T2 争用 gate，当前状态为 " + t2.getState());
                }
                // 让出短暂的观察间隔。sleep 期间 T1 仍然持有 gate。
                Thread.sleep(1);
            }
            // 发出中断请求，再限时等待。T2 仍需得到 gate，不可能在 T1 释放前结束。
            t2.interrupt();
            t2.join(10);
            // 限时 join 返回后单独检查存活状态，验证取消请求没有强制终止 T2。
            if (!t2.isAlive() || !t2.isInterrupted()) {
                throw new AssertionError("T2 应仍存活且带有中断标志");
            }
            // 仍持有 gate，确保输出描述的是第一次限时等待后的结果。
            System.out.println("contended=BLOCKED aliveAfterTimedJoin=true");
        }

        // 放锁后再次等待，只有确认线程已终止才可以读取其写入的普通字段。
        t2.join(3000);
        if (t2.isAlive()) {
            throw new TimeoutException("T2 在放锁后未及时终止");
        }
        // 明确验证 catch 已执行，防止因提前退出或异常而把默认值当成成功。
        if (!result.entered || !result.caught || result.afterThrow || !result.restored) {
            throw new AssertionError("预期进入同步块时已中断，抛异常清除，捕获后恢复");
        }
        // 报告三个时间点，最终状态只在已确认终止后读取。
        System.out.printf("entered=%b afterThrow=%b restored=%b state=%s%n",
                result.entered, result.afterThrow, result.restored, t2.getState());
    }
}
