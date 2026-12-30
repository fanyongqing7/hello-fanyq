import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.Arrays;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/** 在独立 JVM 中构成可中断的双锁环，采集持有关系，再验证统一加锁顺序后的执行结果。 */
public final class LockCycle {
    /** 启动一个使用双锁的任务。传入屏障时强制两方各持一把锁，否则连续申请。结果表示是否进入临界区。 */
    private static FutureTask<Boolean> submit(String name, ReentrantLock first,
            ReentrantLock second, CyclicBarrier barrier) {
        // 通过 FutureTask 把执行错误传回主线程，区分主动撤销与屏障故障。
        FutureTask<Boolean> task = new FutureTask<>(() -> {
            // 实验中唯一被撤销的任务可以在任一加锁点响应 interrupt。
            try {
                first.lockInterruptibly();
                try {
                    // 仅故障组需要在第一把锁处会合，防止一方提前拿到两把锁。
                    if (barrier != null) {
                        barrier.await(3, TimeUnit.SECONDS);
                    }
                    // 成功获取后才进入对应的 finally，避免释放未持有的锁。
                    second.lockInterruptibly();
                    try {
                        // 两个资源都可用才算完成，这里没有数据库或网络副作用。
                        return true;
                    } finally {
                        // 先归还最后取得的资源。
                        second.unlock();
                    }
                } finally {
                    // 第二次获取被打断或会合失败时，也要归还第一把锁，打破等待环。
                    first.unlock();
                }
            } catch (InterruptedException cancelled) {
                // 撤销是本实验的明确结果，恢复中断标志，主线程还会核对哪一方被撤销。
                Thread.currentThread().interrupt();
                return false;
            }
        });
        // 使用独立名称与线程转储对应。若诊断本身异常，守护线程不会拖住演示进程。
        Thread worker = new Thread(task, name);
        worker.setDaemon(true);
        worker.start();
        return task;
    }

    /** 在独立进程中最多等三秒采集环。JVM 不支持同步器诊断、等待超时或任务失败时明确报错。 */
    public static void main(String[] args) throws Exception {
        // ReentrantLock 属于可拥有的同步器，仅检测对象监视器的 API 会漏报。
        ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        if (!bean.isSynchronizerUsageSupported()) {
            throw new UnsupportedOperationException("当前 JVM 不支持同步器诊断");
        }
        ReentrantLock lockA = new ReentrantLock();
        ReentrantLock lockB = new ReentrantLock();
        CyclicBarrier bothOwnOne = new CyclicBarrier(2);
        // T1 先申请 A，T2 先申请 B。屏障确保第二次申请前两个资源已经分别被占有。
        FutureTask<Boolean> t1 = submit("T1", lockA, lockB, bothOwnOne);
        FutureTask<Boolean> t2 = submit("T2", lockB, lockA, bothOwnOne);
        try {
            // 检测发生在单独的主线程，只做有界轮询。耗时的转储不适合高频线上采集。
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            long[] ids;
            while ((ids = bean.findDeadlockedThreads()) == null) {
                // 没有证据就报告失败，不能把普通的等待超时当成死锁。
                if (System.nanoTime() - deadline >= 0) {
                    throw new AssertionError("三秒内未检测到锁环");
                }
                Thread.sleep(10);
            }
            // 在撤销任务前取快照。成环的两个线程必须互为所等资源的持有者。
            ThreadInfo[] pair = bean.getThreadInfo(ids, false, true);
            if (pair.length != 2 || pair[0].getLockOwnerId() != ids[1]
                    || pair[1].getLockOwnerId() != ids[0]) {
                throw new AssertionError("预期独立双锁环：" + Arrays.toString(ids));
            }
            // 输出两条等待边，不依赖 JVM 返回的遍历次序和本次分配的线程编号。
            for (ThreadInfo thread : pair) {
                System.out.println(thread.getThreadName() + " 等待 " + thread.getLockOwnerName());
            }
        } finally {
            // 只取消自己启动的 T2。cancel 返回并不表示工作线程已退出。
            t2.cancel(true);
        }
        // T1 能获取锁 B 并完成，才说明 T2 已经执行了释放逻辑。
        if (!t1.get(3, TimeUnit.SECONDS)) {
            throw new AssertionError("T1 被意外撤销");
        }

        // 修复组都先获取 A 再获取 B，去掉只为故障组安排的屏障。
        FutureTask<Boolean> a = submit("T1-fixed", lockA, lockB, null);
        FutureTask<Boolean> b = submit("T2-fixed", lockA, lockB, null);
        // 两个任务都必须成功，不能靠取消其中一个伪造修复效果。
        if (!a.get(3, TimeUnit.SECONDS) || !b.get(3, TimeUnit.SECONDS)) {
            throw new AssertionError("修复组有任务未完成");
        }
        System.out.println("统一顺序后两个任务均完成");
    }
}
