import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** T2 重入同一监视器并等待 phase 到达 2。T1 先让它在条件仍为假时收到一次通知。 */
public final class MonitorProbe {
    // 阶段值只在持有当前实例的监视器时访问。两个闩锁仅用于固定实验顺序。
    private int phase;
    private final CountDownLatch sawZero = new CountDownLatch(1);
    private final CountDownLatch sawOne = new CountDownLatch(1);

    /** T1 每次将阶段推进一步，再通知等待者。退出同步方法时才释放监视器。 */
    private synchronized void advance() {
        // 在同一临界区内完成状态更新和通知，确保 T2 重新获得锁后可检查新值。
        phase++;
        notifyAll();
    }

    /** T2 在外层同步块内重入此同步方法。等待 phase 达到 2，超时或中断时向外报告。 */
    private synchronized int awaitTwo() throws InterruptedException, TimeoutException {
        // 整次调用共用一个等待预算，防止重复通知无限延长等待。
        long start = System.nanoTime();
        // 每次重新获得监视器后都检查谓词，不能仅靠通知次数判断阶段。
        while (phase < 2) {
            // 记录 T2 实际观察到的值，虚假唤醒时重复倒数同一闩锁不会放行下一阶段。
            if (phase == 0) {
                // 条件初次为假，允许 T1 将 phase 从 0 改为 1。
                sawZero.countDown();
            } else {
                // 第一次通知后条件仍为假，允许 T1 将 phase 从 1 改为 2。
                sawOne.countDown();
            }
            // 剩余时间不为正时 timedWait 会立即返回，因此先检测耗尽并报告当前阶段。
            long left = TimeUnit.SECONDS.toNanos(5) - (System.nanoTime() - start);
            if (left <= 0) {
                throw new TimeoutException("等待阶段 2 超时，当前阶段为 " + phase);
            }
            // timedWait 调用此实例的 wait，暂时释放两层重入，返回前重新获得监视器。
            TimeUnit.NANOSECONDS.timedWait(this, left);
        }
        // 仍在同一临界区里读取满足条件时的实际阶段值。
        return phase;
    }

    /** 启动 T2 并分两次推进阶段。各检查点限时等待，任务执行结果由 get 传回。 */
    public static void main(String[] args) throws Exception {
        // T1、T2 通过同一实例进行状态更新和等待。
        MonitorProbe gate = new MonitorProbe();
        // T2 外层使用同步块，内部调用同步方法，便于观察两种加锁方式与重入。
        FutureTask<Integer> waitForTwo = new FutureTask<>(() -> {
            // 如果 wait 没有释放完整的重入层数，T1 就无法进入 advance。
            synchronized (gate) {
                int seen = gate.awaitTwo();
                // 内层方法已退出，外层仍应持有锁。重入状态异常时立即报告。
                if (!Thread.holdsLock(gate)) {
                    throw new AssertionError("退出内层后未持有外层监视器");
                }
                return seen;
            }
        });
        // 先让 T2 看到阶段 0，再由主线程 T1 推进，消除对线程调度速度的依赖。
        new Thread(waitForTwo, "T2").start();
        if (!gate.sawZero.await(3, TimeUnit.SECONDS)) {
            throw new TimeoutException("T2 未观察到 phase = 0");
        }
        // 等 T2 明确报告阶段 1，验证第一次通知后仍然会检查条件。
        gate.advance();
        if (!gate.sawOne.await(3, TimeUnit.SECONDS)) {
            throw new TimeoutException("T2 未重新检查 phase = 1");
        }
        // 第二次通知后 T2 应通过检查。若任务失败，则由 get 报告原始原因。
        gate.advance();
        int result = waitForTwo.get(6, TimeUnit.SECONDS);
        // 返回值必须与最终阶段一致，过早返回意味着条件检查有误。
        if (result != 2) {
            throw new AssertionError("应在阶段 2 返回，实际为 " + result);
        }
        // 只有阶段检查和外层持锁断言均通过后才报告结果。
        System.out.printf("rechecked=[0,1] returned=%d outerHeld=true%n", result);
    }
}
