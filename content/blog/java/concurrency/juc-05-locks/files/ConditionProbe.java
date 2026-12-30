import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/** 在只有一个等待者的受控实验中观察 Condition 转队，并验证重入深度会恢复。 */
public final class ConditionProbe {
    // ready 的读写都在同一把锁内进行。闩锁只协调实验起点，不参与 ready 的判断。
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition changed = lock.newCondition();
    private final CountDownLatch entered = new CountDownLatch(1);
    private boolean ready;

    /** T1 重入两次后等待 ready，返回重新获取锁时的持有次数。超时或中断向外传递。 */
    private int waitForReady() throws InterruptedException, TimeoutException {
        // 在持锁时才发布起点，防止 T2 提前发送信号，错过条件队列里的节点。
        if (!lock.tryLock(5, TimeUnit.SECONDS)) {
            throw new TimeoutException("T1 首次获取锁超时");
        }
        try {
            // 同一线程再次获取同一把锁，直接增加重入计数，不需要等其他线程。
            lock.lock();
            try {
                // 通知 T2 可以开始争锁。T2 在 T1 完整释放锁之前仍进不来。
                entered.countDown();
                long left = TimeUnit.SECONDS.toNanos(5);
                // 每次醒来都要重新检查条件，不能单凭收到信号就假设 ready 已经成立。
                while (!ready) {
                    // 预算耗尽仍不满足条件时，主动终止，避免演示程序无限等待。
                    if (left <= 0) {
                        throw new TimeoutException("T1 没有等到 ready");
                    }
                    // 释放全部持有次数，返回时已重新获取锁，继续使用剩余等待预算。
                    left = changed.awaitNanos(left);
                }
                // 在退出两层 finally 之前记录恢复的深度。
                return lock.getHoldCount();
            } finally {
                // 配对本线程第二次加锁，深度从 2 回到 1。
                lock.unlock();
            }
        } finally {
            // 配对首次加锁，让其他线程能再次进入。
            lock.unlock();
        }
    }

    /** 主线程充当 T2，先观察等待队列，再发信号检查同步队列，最后读取 T1 恢复后的深度。 */
    public static void main(String[] args) throws Exception {
        // FutureTask 将 T1 的异常和结果安全地传回 T2。
        ConditionProbe probe = new ConditionProbe();
        FutureTask<Integer> result = new FutureTask<>(probe::waitForReady);
        Thread t1 = new Thread(result, "T1");
        t1.start();

        // 主线程要在 T1 持锁登记起点后才尝试进入，所有等待都有截止条件。
        if (!probe.entered.await(5, TimeUnit.SECONDS) || !probe.lock.tryLock(5, TimeUnit.SECONDS)) {
            throw new TimeoutException("T2 未能在 T1 释放锁后进入");
        }
        try {
            // 这些监控方法只用于受控实验。此时仅有 T1 可能在该条件上等待。
            boolean before = probe.lock.hasWaiters(probe.changed);
            probe.ready = true;
            // 发出信号后暂时保留锁，观察 T1 是否已转移到同步队列。
            probe.changed.signal();
            boolean after = probe.lock.hasWaiters(probe.changed);
            boolean queued = probe.lock.hasQueuedThread(t1);
            System.out.printf("condition=%b->%b, queued=%b, done=%b%n",
                    before, after, queued, result.isDone());
            // 若 signal 直接交出锁，T1 就可能已结束。这里还要核对两条队列的变化。
            if (!before || after || !queued || result.isDone()) {
                throw new AssertionError("T1 应已离开条件队列，尚未取得 T2 持有的锁");
            }
        } finally {
            // T2 在读取 T1 的结果前必须解锁，否则会阻止 T1 从 awaitNanos 返回。
            probe.lock.unlock();
        }

        // 等 T1 完成并逐层解锁，检查等待结束时恢复的是全部持有次数。
        int depth = result.get(6, TimeUnit.SECONDS);
        System.out.println("restored=" + depth);
        if (depth != 2 || probe.lock.isLocked()) {
            throw new AssertionError("重入深度应恢复到 2，任务结束后应完全解锁");
        }
    }
}
