import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** 用同一个键对比原子方法的组合、单键原子合并和条件插入，屏障固定两次读取的时序。 */
public final class MapAtomicity {
    /** 无需参数。若单键原子性或映射删除语义不符则断言失败，超时、中断和线程异常向外传播。 */
    public static void main(String[] args) throws Exception {
        // 三张表互不影响，均从空表开始；键 k 缺失时计数的初值约定为零。
        var split = new ConcurrentHashMap<String, Integer>();
        var merged = new ConcurrentHashMap<String, Integer>();
        var inserted = new ConcurrentHashMap<String, Integer>();
        CyclicBarrier readDone = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);

        // T1、T2 各运行一次。回调返回条件插入的旧值，null 表示当前线程完成了首次插入。
        Callable<Integer> increment = () -> {
            // 两个线程都先读到 0，等待另一方读完再写回，故意让两次操作丢失一次增量。
            int before = split.getOrDefault("k", 0);
            readDone.await(3, TimeUnit.SECONDS);
            split.put("k", before + 1);

            // 键缺失时直接写 1；已存在时使用纯函数 Integer.sum 把旧值和本次增量相加。
            merged.merge("k", 1, Integer::sum);
            // 同一个键持续存在时，只有首次插入返回 null，后续调用都返回已有的 1。
            return inserted.putIfAbsent("k", 1);
        };
        try {
            // 先提交两份工作再等结果，保证屏障的第二位参与者也能开始执行。
            Future<Integer> t1 = pool.submit(increment);
            Future<Integer> t2 = pool.submit(increment);
            Integer x = t1.get(5, TimeUnit.SECONDS);
            Integer y = t2.get(5, TimeUnit.SECONDS);

            // 不假设竞争胜者的身份。两次返回中只能有一个 null，另一个必须是 1。
            int winners = (x == null ? 1 : 0) + (y == null ? 1 : 0);
            if (winners != 1 || !Integer.valueOf(1).equals(x == null ? y : x)) {
                throw new AssertionError("putIfAbsent 应有且仅有一次首次插入");
            }
            // 等两次写入都完成后检查最终计数，排除未完成任务带来的暂时性少计。
            if (!Integer.valueOf(1).equals(split.get("k")) || !Integer.valueOf(2).equals(merged.get("k"))) {
                throw new AssertionError("分步计数应为 1，原子合并应为 2");
            }
            System.out.println("split=" + split.get("k") + ", merged=" + merged.get("k")
                    + ", winners=" + winners);

            // 合并函数故意返回 null，按 merge 契约删除已有映射，下一次条件插入应能再次成功。
            merged.merge("k", 1, (oldValue, delta) -> null);
            if (merged.containsKey("k") || merged.putIfAbsent("k", 3) != null) {
                throw new AssertionError("合并结果为 null 时应删除旧映射并允许重新插入");
            }
            System.out.println("reinserted=" + merged.get("k"));
        } finally {
            // 任何路径都中断可能仍在屏障等待的线程，避免实验失败时遗留工作线程。
            pool.shutdownNow();
        }
    }
}
