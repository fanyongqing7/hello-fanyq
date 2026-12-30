import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.AbstractQueuedSynchronizer;
import java.util.concurrent.locks.LockSupport;

/** 通过一次性共享同步器验证普通字段的发布、共享唤醒和后续零等待获取。 */
public final class SharedGate {
    /** 0 表示尚未发布，1 表示永久开放。只供本实验调用，两个钩子的参数均不表示数量。 */
    private static final class Ready extends AbstractQueuedSynchronizer {
        /** 关闭时返回负数，开放时允许本线程及后续读者通过。重试不会消费已发布的状态。 */
        @Override
        protected int tryAcquireShared(int unused) {
            // 每次唤醒后都重读状态，不能根据是否收到过通知来决定放行。
            return getState() == 1 ? 1 : -1;
        }

        /** 仅首次从关闭变为开放时触发通知，重复发布返回 false，避免重新关闭或重复计数。 */
        @Override
        protected boolean tryReleaseShared(int unused) {
            // CAS 将检查与状态转换合成一次原子操作，先写入的数据由这次转换发布给读者。
            return compareAndSetState(0, 1);
        }
    }

    // 只有主线程写一次。工作线程必须成功通过同一个门后才能读普通字段。
    private static int payload;

    /** 依次检验未开放、排队、共享传播和迟到四个场景。超时、中断和任务异常交给运行者。 */
    public static void main(String[] args) throws Exception {
        Ready gate = new Ready();
        // 零预算只允许立即通过。若初始状态即放行，读者有机会读到默认数据 0。
        if (gate.tryAcquireSharedNanos(1, 0)) {
            throw new AssertionError("数据尚未发布");
        }

        // 两个任务复用相同的读操作，但各有自己的线程和结果，避免重复运行同一个 FutureTask。
        java.util.concurrent.Callable<Integer> read = () -> {
            // 设置最长等待时间，错误的共享传播也能以失败结束，不会无限阻塞。
            if (!gate.tryAcquireSharedNanos(1, TimeUnit.SECONDS.toNanos(5))) {
                throw new AssertionError("未等到开放信号");
            }
            // 只有成功获取后才能使用数据。超时路径绝不读取未发布的数据。
            return payload;
        };
        FutureTask<Integer> first = new FutureTask<>(read);
        FutureTask<Integer> second = new FutureTask<>(read);
        Thread a = new Thread(first, "T1");
        Thread b = new Thread(second, "T2");
        a.start();
        b.start();
        try {
            // 为了展示慢路径，暂缓发布，直到两个指定线程都进入队列。业务代码不依赖队列快照。
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (!gate.isQueued(a) || !gate.isQueued(b)) {
                // 诊断等待也要响应中断，并在超出实验预算时给出明确错误。
                if (Thread.interrupted()) {
                    throw new InterruptedException("观察排队时中断");
                }
                if (System.nanoTime() - deadline >= 0) {
                    throw new AssertionError("未观察到两人同时排队");
                }
                // 短暂让出处理器，下一轮仍以队列快照为准。
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
            }
            System.out.println("发布前：两个共享节点已入队");

            // 先填好普通字段，再开放。第二次 release 不应再次改变状态。
            payload = 42;
            if (!gate.releaseShared(1) || gate.releaseShared(1)) {
                throw new AssertionError("开放必须恰好生效一次");
            }
            // 通过两个独立结果回收异常，避免仅凭某一名读者成功就断言所有人都通过。
            int v1 = first.get(3, TimeUnit.SECONDS);
            int v2 = second.get(3, TimeUnit.SECONDS);
            if (v1 != 42 || v2 != 42) {
                throw new AssertionError("数据不一致：" + v1 + "/" + v2);
            }
            // 门保持开放，后来的线程即使没有等待预算，也应直接获取成功。
            if (!gate.tryAcquireSharedNanos(1, 0)) {
                throw new AssertionError("迟到读者没有通过");
            }
            System.out.println("T1=" + v1 + "，T2=" + v2 + "，后续获取无需等待");
        } finally {
            // 观察或断言失败时，打断仍然等待的任务，确保程序能退出。
            a.interrupt();
            b.interrupt();
        }
    }
}
