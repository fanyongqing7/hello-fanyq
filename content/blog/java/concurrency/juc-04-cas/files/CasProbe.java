import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicStampedReference;

/** 使用相同的 A、B 对象和相同的线程顺序，对照引用 CAS 与带版本戳的 CAS。 */
public final class CasProbe {
    /** T1 保存快照，等 T2 做完 A→B→A 再尝试更新。超时或子线程异常直接向外报告。 */
    public static void main(String[] args) throws Exception {
        // 不使用装箱值或字符串，确保实验中出现的两次 A 都指向同一个对象。
        Object a = new Object();
        Object b = new Object();
        Object c = new Object();
        AtomicReference<Object> ref = new AtomicReference<>(a);
        AtomicStampedReference<Object> pair = new AtomicStampedReference<>(a, 0);

        // 主线程充当 T1。带戳快照一次读出两个分量，避免拼接出从未存在过的组合。
        Object oldRef = ref.get();
        int[] stamp = new int[1];
        Object oldPairRef = pair.get(stamp);

        // T2 对两个容器各做两次替换，带戳组在每次替换时都显式递增版本。
        FutureTask<Void> change = new FutureTask<>(() -> {
            // 第一次改为 B，检查初始状态，失败时不要继续第二次替换。
            if (!ref.compareAndSet(a, b) || !pair.compareAndSet(a, b, 0, 1)) {
                throw new AssertionError("T2 未能完成 A→B");
            }
            // 再写回原来的 A，同时保留版本历史，确认已构造出 ABA。
            if (!ref.compareAndSet(b, a) || !pair.compareAndSet(b, a, 1, 2)) {
                throw new AssertionError("T2 未能完成 B→A");
            }
            return null;
        });
        // Future.get 把 T2 的异常传回 T1，并保证接下来的提交一定发生在两次替换之后。
        new Thread(change, "T2").start();
        change.get(5, TimeUnit.SECONDS);

        // 两组都只使用 T1 的旧快照。旧引用仍匹配，旧版本戳已经不匹配。
        boolean referenceOnly = ref.compareAndSet(oldRef, c);
        boolean withStamp = pair.compareAndSet(oldPairRef, c, stamp[0], stamp[0] + 1);
        System.out.printf("reference=%b, stamped=%b, stamp=%d%n",
                referenceOnly, withStamp, pair.getStamp());
        // 除了返回值，还检查失败的 CAS 没有改动带戳容器中的引用或版本。
        if (!referenceOnly || ref.get() != c || withStamp || pair.getReference() != a || pair.getStamp() != 2) {
            throw new AssertionError("引用 CAS 应成功，带戳 CAS 应拒绝旧版本并保留 (A, 2)");
        }

        // 再用新快照提交，排除容器无法修改这一错误解释。
        Object fresh = pair.get(stamp);
        if (!pair.compareAndSet(fresh, c, stamp[0], stamp[0] + 1) || pair.getStamp() != 3) {
            throw new AssertionError("T1 用新快照应能把 (A, 2) 改成 (C, 3)");
        }
    }
}
