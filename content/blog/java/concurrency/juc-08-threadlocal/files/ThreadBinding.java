import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** 检查同一线程连续执行两个任务时的值残留，以及 set(null) 和 remove 对初始化器的不同影响。 */
public final class ThreadBinding {
    // 所有线程共用键，首次访问各自的绑定时初始化器返回 -1，用于区分已绑定的 null。
    private static final ThreadLocal<Integer> X = ThreadLocal.withInitial(() -> -1);

    /** 无需参数。每个任务有独立的等待上限，非预期失败连同其原因传给调用者。 */
    public static void main(String[] args) throws Exception {
        // 只使用一个工作线程 T1，每次等待上一个任务结束后再提交下一个。
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            // 主线程和 T1 都给 X 赋值，第一项任务故意不清理，并返回 T1 供后续核对线程身份。
            X.set(20);
            Thread first = worker.submit(() -> {
                // 绑定在线程 T1 上，任务结束后线程仍然存活。
                X.set(10);
                return Thread.currentThread();
            }).get(3, TimeUnit.SECONDS);
            // 主线程单独读取并清理自己的值，再由 T1 执行 get，观察是否仍保留 10。
            int mainValue = X.get();
            X.remove();
            Integer retained = worker.submit(X::get).get(3, TimeUnit.SECONDS);
            if (mainValue != 20 || !Integer.valueOf(10).equals(retained)) {
                throw new AssertionError("两个线程应各有独立绑定，且 T1 的值跨任务保留");
            }

            // 让 T1 显式绑定 null，再立即读取；若 get 无条件重新初始化，就会错误地得到 -1。
            Integer boundNull = worker.submit(() -> {
                // set(null) 保留条目，当前值应原样返回。
                X.set(null);
                return X.get();
            }).get(3, TimeUnit.SECONDS);
            if (boundNull != null) {
                throw new AssertionError("set(null) 后的 get 不应触发初始化器");
            }

            // 模拟任务中途抛错。submit 捕获异常保存在 Future 中，工作线程仍可继续执行。
            IllegalStateException failure = new IllegalStateException("预设的任务异常");
            try {
                // 任务在实际执行的 T1 中创建绑定，并在异常退出前解除绑定。
                worker.submit(() -> {
                    X.set(30);
                    try {
                        // 强制走异常路径，让调用者同时验证清理行为与异常传播。
                        throw failure;
                    } finally {
                        // 删除当前条目，使同一线程下次 get 时重新计算初值。
                        X.remove();
                    }
                }).get(3, TimeUnit.SECONDS);
                // 若任务正常完成，说明预期异常没有传递给主线程。
                throw new AssertionError("任务异常未传给提交者");
            } catch (ExecutionException error) {
                // 只接收本例预先构造的异常，其他错误保留完整堆栈向外传递。
                if (error.getCause() != failure) {
                    throw error;
                }
            }

            // 回调核对当前线程仍为 T1，排除换线程也能读到初值的干扰。
            Integer reset = worker.submit(() -> {
                if (Thread.currentThread() != first) {
                    throw new AssertionError("工作线程已经更换，无法验证清理效果");
                }
                // 读取初始化后的值，并在探针退出时释放新产生的绑定。
                try {
                    return X.get();
                } finally {
                    X.remove();
                }
            }).get(3, TimeUnit.SECONDS);
            if (!Integer.valueOf(-1).equals(reset)) {
                // 旧值残留或把 remove 替换为 set(null) 都会触发该断言。
                throw new AssertionError("异常清理后，下一次 get 应恢复初值 -1");
            }
            System.out.println("main=" + mainValue + ", retained=" + retained
                    + ", setNull=" + boundNull + ", afterRemove=" + reset);
        } finally {
            // 即使前面某项校验失败，也清理主线程并终止实验专用的执行器。
            X.remove();
            worker.shutdownNow();
        }
    }
}
