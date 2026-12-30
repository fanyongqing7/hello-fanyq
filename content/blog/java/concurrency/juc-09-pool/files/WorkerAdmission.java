import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 四个执行中的任务同时停在闸门前，记录两个排队任务和第七次提交的去向。 */
public final class WorkerAdmission {
    /** 不读取参数。仅当饱和时的任务编号、拒绝结果及释放后的全部返回值都正确时通过。 */
    public static void main(String[] args) throws Exception {
        // 实验从一个未预启动的空池开始，显式给出七个参数，队满且无法扩容时抛异常。
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                2, 4, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(2),
                Executors.defaultThreadFactory(), new ThreadPoolExecutor.AbortPolicy());
        // entered 用于确认四个任务都已开始，release 由主线程统一放行。
        CountDownLatch entered = new CountDownLatch(4);
        CountDownLatch release = new CountDownLatch(1);
        Set<Integer> started = ConcurrentHashMap.newKeySet();
        List<Future<Integer>> accepted = new ArrayList<>();

        // 按编号提交前六个任务，保存各自的 Future，稍后逐项验证是否执行成功。
        try {
            for (int index = 1; index <= 6; index++) {
                // 捕获当前编号，让池内的任务即使晚些启动也能返回对应的提交序号。
                int id = index;
                // 每个回调登记自己后限时等候主线程放行，超时或中断通过 Future 传播。
                accepted.add(pool.submit(() -> {
                    // 先登记后倒计数，主线程成功等待后即可读取完整的启动记录。
                    started.add(id);
                    entered.countDown();
                    if (!release.await(8, TimeUnit.SECONDS)) {
                        // 闸门超时会破坏饱和现场，必须使任务失败，不能报告正常完成。
                        throw new AssertionError("放行超时，任务 " + id);
                    }
                    // 放行后返回任务编号，以便验证没有丢失或替换任务。
                    return id;
                }));
            }
            // 四个线程都在等放行，此时排队的任务暂时没有机会启动。
            if (!entered.await(3, TimeUnit.SECONDS) || !started.equals(Set.of(1, 2, 5, 6))
                    || pool.getQueue().size() != 2) {
                throw new AssertionError("未形成预期饱和状态，已开始的任务为 " + started);
            }
            System.out.println("started=" + started.stream().sorted().toList()
                    + ", queued=" + pool.getQueue().size());

            // 提交任务 7 时线程和队列均无余量，AbortPolicy 应当在提交线程同步报错。
            try {
                // 若意外被调度，这个回调仅返回自己的编号，主线程会立即报告断言失败。
                pool.submit(() -> 7);
                throw new AssertionError("任务 7 本应在提交时被拒绝");
            } catch (RejectedExecutionException expected) {
                // 只接受明确的拒绝异常，输出其类型方便和处理策略对照。
                System.out.println("task 7=" + expected.getClass().getSimpleName());
            }

            // 保持四个工作线程处于等待状态，先关闭提交入口，验证 SHUTDOWN 允许未完成的任务继续。
            pool.shutdown();
            if (!pool.isShutdown() || pool.isTerminated()) {
                throw new AssertionError("已停止接收新任务，现有任务尚未完成，线程池不能终止");
            }
            // 解除等待，执行完已接收的六个任务，含关闭时仍在排队的两个任务。
            release.countDown();
            // get 会传播工作线程的异常，按提交次序核对结果不代表实际完成顺序。
            for (int i = 0; i < accepted.size(); i++) {
                if (accepted.get(i).get(3, TimeUnit.SECONDS) != i + 1) {
                    // 任意一项编号不匹配都不能认定本轮成功。
                    throw new AssertionError("返回编号不匹配，提交索引 " + i);
                }
            }
            // 所有结果已取回，继续限时等待工作线程退出，检查池的最终状态。
            if (!pool.awaitTermination(3, TimeUnit.SECONDS)) {
                throw new AssertionError("所有任务已返回，线程池仍未终止");
            }
            System.out.println("completed=" + accepted.size() + ", terminated=" + pool.isTerminated());
            // 此时队列为空且没有工作线程，提交仍应失败，说明拒绝也可能来自池的生命周期状态。
            try {
                // 若提交意外成功，回调只返回新编号，由主线程报告关闭语义不符合预期。
                pool.submit(() -> 8);
                throw new AssertionError("终止后的线程池不能接受任务 8");
            } catch (RejectedExecutionException expected) {
                // 与饱和时的拒绝作对照，状态已终止也会触发同一处理策略。
                System.out.println("task 8=" + expected.getClass().getSimpleName());
            }
        } finally {
            // 即使前面的断言提前失败，也不能让工作线程一直阻塞或保留未执行的实验任务。
            release.countDown();
            pool.shutdownNow();
        }
    }
}
