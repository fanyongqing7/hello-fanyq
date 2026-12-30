import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 比较同一个 volatile 标志的两种发布顺序。每个实例只有一个写者和一个读者。 */
public final class Publication {
    // 普通字段的写入能否通过 ready 发布，取决于它在程序次序中的位置。
    private int data;
    // T1 只写一次 true，T2 确认该值后才会读取 data。
    private volatile boolean ready;

    /** early 为真时故意先发布再写数据。返回 T2 的观测值，超时或执行失败时向上抛出。 */
    private int observe(boolean early) throws Exception {
        // T2 只通过 ready 判断能否读取，不在读取之前依赖额外的同步工具。
        FutureTask<Integer> read = new FutureTask<>(() -> {
            // 记录单调时间起点，限制演示中的自旋时长。
            long start = System.nanoTime();
            // 每次循环重新读取标志，观察到发布后才允许读取普通字段。
            while (!ready) {
                // T1 没有在预算内发布时显式失败，不把超时当作观察到了零。
                if (System.nanoTime() - start >= TimeUnit.SECONDS.toNanos(3)) {
                    throw new TimeoutException("3 秒内未观察到 ready 为真");
                }
                // 仅提示处理器当前在自旋，读取的可见性由 volatile 提供。
                Thread.onSpinWait();
            }
            // 对 data 的读位于对 ready 的成功读取之后。
            return data;
        });
        // 先启动 T2，再由主线程 T1 写 data，排除 start 自动发布启动前写入的影响。
        new Thread(read, "T2").start();

        // 对照组先发布，再等读者完成，固定一种过早发布允许的交错。
        if (early) {
            ready = true;
            int seen = read.get(5, TimeUnit.SECONDS);
            // 后来的写入无法修改 T2 已经返回的整数。
            data = 42;
            return seen;
        }

        // 修复组先写数据再发布，T2 看到 true 时可以安全读取这次写入。
        data = 42;
        ready = true;
        // 只在发布之后收集结果，get 负责带回读取值及可能的异常。
        return read.get(5, TimeUnit.SECONDS);
    }

    /** 使用两个独立实例分别校验提前发布和正确发布时 T2 的观测值。 */
    public static void main(String[] args) throws Exception {
        // 全新实例保证 ready 初始为 false，排除第一次写入干扰第二次试验。
        int early = new Publication().observe(true);
        int complete = new Publication().observe(false);
        System.out.printf("early=%d complete=%d%n", early, complete);
        // 即便未开启 -ea 也核对反例和正例，错误时用非零状态结束进程。
        if (early != 0 || complete != 42) {
            throw new AssertionError("预期提前发布读到 0，完整发布读到 42");
        }
    }
}
