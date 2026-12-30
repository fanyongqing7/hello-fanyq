import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/** 统一使用零等待预算，对比闩锁、屏障和信号量在条件不满足时的后续状态。 */
public final class SyncProbe {
    /** 先检查三种超时结果，再验证闩锁开放、屏障换代与信号量恢复。异常或中断向外传播。 */
    public static void main(String[] args) throws Exception {
        // 尚缺一次倒数，零预算等待应返回 false，不能替调用者扣减计数。
        CountDownLatch latch = new CountDownLatch(1);
        boolean passed = latch.await(0, TimeUnit.NANOSECONDS);
        if (passed || latch.getCount() != 1) {
            throw new AssertionError("闩锁等待超时不应修改计数");
        }
        // 计数归零后再次倒数不会重新关闭闩锁，零预算也能立即通过。
        latch.countDown();
        latch.countDown();
        boolean open = latch.await(0, TimeUnit.NANOSECONDS);
        System.out.printf("latch: first=%b, afterCountDown=%b%n", passed, open);
        if (!open || latch.getCount() != 0) {
            throw new AssertionError("闩锁应保持开放");
        }

        // 每轮最后一个到达者执行一次动作，记录成功结束的轮数。
        AtomicInteger rounds = new AtomicInteger();
        CyclicBarrier barrier = new CyclicBarrier(2, rounds::incrementAndGet);
        // 故意只让一个线程到达。零预算能直接暴露缺少第二个参与方的后果。
        try {
            barrier.await(0, TimeUnit.NANOSECONDS);
            throw new AssertionError("单方不应通过双人屏障");
        } catch (TimeoutException expected) {
            // 仅接受预期的等待超时，并确认失败轮没有触发屏障动作。
            if (!barrier.isBroken() || rounds.get() != 0) {
                throw new AssertionError("超时应破坏当前轮次", expected);
            }
        }
        // 在同一破损轮次再次尝试，调用者应看到破损异常，而非新的超时。
        try {
            barrier.await(0, TimeUnit.NANOSECONDS);
            throw new AssertionError("破损的屏障不应直接复用");
        } catch (BrokenBarrierException expected) {
            // 此处只剩主线程，确认没有旧参与者后再重置。
            barrier.reset();
        }

        // T1 和主线程各到达两次，验证成功后屏障会自动换代。
        FutureTask<Void> task = new FutureTask<>(() -> {
            // 第一轮成功后直接进入第二轮，任一轮超时都应通过 Future 报告。
            for (int i = 0; i < 2; i++) {
                barrier.await(5, TimeUnit.SECONDS);
            }
            return null;
        });
        new Thread(task, "T1").start();
        // 主线程充当 T2，与 T1 使用完全相同的屏障和轮数。
        for (int i = 0; i < 2; i++) {
            barrier.await(5, TimeUnit.SECONDS);
        }
        // 两边都结束后再核验动作的执行次数，确保两轮之间没有手动重置。
        task.get(6, TimeUnit.SECONDS);
        System.out.printf("barrier: timeout -> broken, afterReset=%d%n", rounds.get());
        if (barrier.isBroken() || rounds.get() != 2) {
            throw new AssertionError("重置后应连续完成两轮");
        }

        // 占用唯一许可，第二次申请应立即失败。只有第一次成功的申请才负责归还。
        Semaphore permits = new Semaphore(1);
        if (!permits.tryAcquire()) {
            throw new AssertionError("第一次申请应成功");
        }
        try {
            // 信号量没有重入特权，同一线程再次申请仍要消耗一份许可。
            if (permits.tryAcquire(0, TimeUnit.NANOSECONDS) || permits.availablePermits() != 0) {
                throw new AssertionError("第二次申请应失败，许可仍为零");
            }
        } finally {
            // 严格归还第一次申请到的那一份许可。
            permits.release();
        }
        // 为展示信号量不强制初始上限，故意额外释放一次，仅作用于本实验的局部实例。
        int restored = permits.availablePermits();
        permits.release();
        System.out.printf("semaphore: restored=%d, extraRelease=%d%n", restored, permits.availablePermits());
        if (restored != 1 || permits.availablePermits() != 2) {
            throw new AssertionError("额外 release 会把可用许可数从 1 提高到 2");
        }
    }
}
