import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.context.annotation.*;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 把事件的触发阶段和方法的执行线程分开观察，所有数据均仅用于本次进程。 */
@Configuration(proxyBeanMethods = false)
@EnableTransactionManagement
@EnableAsync
public class OrderEvents {
    /** 仅传递不可变订单编号，不向工作线程传递连接、请求或事务对象。 */
    public record Placed(String orderId) {}

    /** 记录实际执行方法的线程与该线程的事务标志，供调用方限时读取。 */
    public record Sample(Thread thread, boolean active) {}

    /** 让异步调用通过接口代理，明确区分外部调用和实现类内部调用。 */
    public interface Probe {
        /** 返回工作线程的快照，调用线程通过 Future 观察异常与执行结果。 */
        CompletableFuture<Sample> read();
    }

    /** 在实际执行任务的线程上读取命令式事务上下文。 */
    public static class Worker implements Probe {
        /** 用指定执行器运行，只读事务标志，不接触调用线程上的 JDBC 连接。 */
        @Async("mail")
        @Override
        public CompletableFuture<Sample> read() {
            return CompletableFuture.completedFuture(new Sample(Thread.currentThread(),
                    TransactionSynchronizationManager.isActualTransactionActive()));
        }
    }

    /** 用真实 H2 本地事务驱动同步回调，在没有业务表的情况下也可区分提交和回滚。 */
    @Bean
    DataSourceTransactionManager txManager() {
        return new DataSourceTransactionManager(new DriverManagerDataSource("jdbc:h2:mem:events;LOCK_TIMEOUT=2000"));
    }

    /** 将实现类交给容器注册，便于异步后置处理器为它创建代理。 */
    @Bean
    Probe probe() {
        return new Worker();
    }

    /** 限制为一个工作线程和一个等待位置，容器关闭时负责销毁执行器。 */
    @Bean
    ThreadPoolTaskExecutor mail() {
        ThreadPoolTaskExecutor pool = new ThreadPoolTaskExecutor();
        // 小容量用来限定本实验的资源占用，实验只提交一次探测任务。
        pool.setThreadNamePrefix("mail-");
        pool.setCorePoolSize(1);
        pool.setMaxPoolSize(1);
        pool.setQueueCapacity(1);
        return pool;
    }

    // 只有发布者线程上的同步监听器会写这份轨迹，异步方法仅返回不可变快照。
    private final List<String> trace = new ArrayList<>();

    /** 立即记录所有订单事件，保留事务最终回滚及事务外发布的记录作为对照。 */
    @EventListener
    public void received(Placed event) {
        trace.add("now-" + event.orderId());
    }

    /** 默认阶段 AFTER_COMMIT，只有事务成功提交才记录，默认忽略事务外发布。 */
    @TransactionalEventListener
    public void committed(Placed event) {
        trace.add("commit-" + event.orderId());
    }

    /** 只在事务回滚完成后触发，可以与提交监听器逐项对比。 */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_ROLLBACK)
    public void rolledBack(Placed event) {
        trace.add("rollback-" + event.orderId());
    }

    /** 发布三次事件并探测一次线程切换。失败时传播原始异常并自动关闭上下文。 */
    public static void main(String[] args) throws Exception {
        // 用单独的应用上下文隔离监听器、线程池和事务管理器，退出时统一释放资源。
        try (var ctx = new AnnotationConfigApplicationContext()) {
            // JDK 单文件启动器把示例类放在独立类加载器中，代理生成前需让容器能看到 Probe 接口。
            ctx.setClassLoader(OrderEvents.class.getClassLoader());
            ctx.register(OrderEvents.class);
            ctx.refresh();
            // 为本次实验的事务设置超时，轨迹只在当前发布线程上读写。
            var tx = new TransactionTemplate(ctx.getBean(DataSourceTransactionManager.class));
            tx.setTimeout(5);
            var log = ctx.getBean(OrderEvents.class).trace;
            Thread caller = Thread.currentThread();

            // A 事务正常提交。探测任务在提交前发出，工作线程不会自动得到发布者的事务。
            CompletableFuture<Sample> future = tx.execute(status -> {
                // 发布后立即核对轨迹，普通监听器已经执行，提交回调还没有执行。
                ctx.publishEvent(new Placed("A"));
                if (!log.equals(List.of("now-A")) || !TransactionSynchronizationManager.isActualTransactionActive()) {
                    throw new AssertionError("发布者应处于事务内，且只能看到普通监听器 " + log);
                }
                // 从容器获取接口代理，确保这次调用经过异步拦截器。
                return ctx.getBean(Probe.class).read();
            });
            // 限时等待并检查线程身份，避免任务没执行或调用绕过代理造成误判。
            Sample sample = future.get(3, TimeUnit.SECONDS);
            if (sample.thread() == caller || sample.active()) {
                throw new AssertionError("应切换到没有调用方事务的线程 " + sample);
            }

            // B 的事件已发布，再强制事务回滚，验证成功监听器不会为 B 执行。
            tx.executeWithoutResult(status -> {
                ctx.publishEvent(new Placed("B"));
                // 显式标记回滚，避免引入异常类型和回滚规则的干扰。
                status.setRollbackOnly();
            });
            // C 在事务外发布，用来验证默认的 fallbackExecution=false。
            ctx.publishEvent(new Placed("C"));
            if (!log.equals(List.of("now-A", "commit-A", "now-B", "rollback-B", "now-C"))) {
                throw new AssertionError("监听器阶段或触发次数与预期不符 " + log);
            }
            // 输出两组独立的证据。异步任务启动时机不受事务提交先后的约束。
            System.out.println(log);
            System.out.println("otherThread=" + (sample.thread() != caller) + ", workerTx=" + sample.active());
        }
    }
}
