import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 手动控制阶段的完成顺序，对照 allOf、anyOf 和三种超时作用域。无需线程池或外部服务。 */
public final class StageProbe {
    /** 确认指定阶段在给定时间内因预期类型失败。外层等待超时、异常不匹配或中断均向上传播。 */
    private static void expectFailure(CompletableFuture<?> stage,
            Class<? extends Throwable> expected) throws Exception {
        try {
            // 给整个实验加上独立等待上限，避免被测试的计时任务失效时永久阻塞。
            stage.get(3, TimeUnit.SECONDS);
            throw new AssertionError("阶段意外正常完成，预期 " + expected.getName());
        } catch (ExecutionException failure) {
            // 只接受来自阶段内部的目标异常，保留其他错误的堆栈与原始原因。
            if (!expected.isInstance(failure.getCause())) {
                throw failure;
            }
        }
    }

    /** 按固定顺序触发失败、成功、超时和迟到写入。每组断言独立，不需要启用 -ea。 */
    public static void main(String[] args) throws Exception {
        // 两个输入都未完成，先注册依赖，排除多个已完成输入之间的选择歧义。
        CompletableFuture<Integer> a = new CompletableFuture<>();
        CompletableFuture<Integer> b = new CompletableFuture<>();
        CompletableFuture<Void> all = CompletableFuture.allOf(a, b);
        CompletableFuture<Object> any = CompletableFuture.anyOf(a, b);

        // A 首先失败。anyOf 立刻看到失败，allOf 仍要等 B，也不会取消 B。
        a.completeExceptionally(new IllegalStateException("A 失败"));
        expectFailure(any, IllegalStateException.class);
        if (all.isDone() || b.isDone()) {
            throw new AssertionError("另一个输入仍未完成，allOf 不应提前结束");
        }
        System.out.println("A 失败后 any=失败 all=等待 B=等待");

        // B 正常完成只满足汇合条件，无法抹去 A 的失败。空集合的两个边界也分别核对。
        b.complete(42);
        expectFailure(all, IllegalStateException.class);
        if (!CompletableFuture.allOf().isDone() || CompletableFuture.anyOf().isDone()) {
            throw new AssertionError("空输入的完成语义不符");
        }
        System.out.println("B 成功后 all=失败，空 allOf 已完成，空 anyOf 仍等待");

        // 没有任何生产者时，零预算 get 只能让本次等待超时，不能写入共享结果。
        CompletableFuture<Integer> source = new CompletableFuture<>();
        try {
            source.get(0, TimeUnit.MILLISECONDS);
            throw new AssertionError("未完成的源不应直接返回");
        } catch (TimeoutException expected) {
            // 若源自身已被改写，其他调用者将失去接收后续真实值的机会。
            if (source.isDone()) {
                throw new AssertionError("get 超时改变了源状态", expected);
            }
        }

        // 只给副本安排计时任务，确定副本已超时后再完成源，避免用 sleep 猜测先后顺序。
        CompletableFuture<Integer> local = source.copy().orTimeout(30, TimeUnit.MILLISECONDS);
        expectFailure(local, TimeoutException.class);
        if (!source.complete(42) || source.get(1, TimeUnit.SECONDS) != 42) {
            throw new AssertionError("副本的超时影响了源");
        }
        System.out.println("get 超时后源未完成，副本超时后源仍可写入 42");

        // 直接操作源作为反例。计时任务先写入异常，迟到的 complete 必须失败。
        CompletableFuture<Integer> shared = new CompletableFuture<>();
        CompletableFuture<Integer> alias = shared.orTimeout(30, TimeUnit.MILLISECONDS);
        expectFailure(alias, TimeoutException.class);
        if (alias != shared || shared.complete(42)) {
            throw new AssertionError("原阶段已超时，迟到写入应被拒绝");
        }
        System.out.println("直接 orTimeout 返回原对象，迟到的 complete 返回 false");
    }
}
