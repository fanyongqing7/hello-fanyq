import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.context.event.*;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.ContextRefreshedEvent;

/** 在单个非 Web 上下文里观察启动顺序。只记录默认同步广播及启动线程上的回调。 */
@Configuration(proxyBeanMethods = false)
public class StartupTrace {
    // 这个实验进程只启动一次，所有标记都来自同一线程，省去时间戳排序的不确定性。
    private static final List<String> trace = new ArrayList<>();

    /** 工厂调用发生在容器刷新期间。返回的回调留到 Started 之后执行。 */
    @Bean
    ApplicationRunner warmup() {
        // 创建预热任务只留下构造标记，不能据此判断预热完成。
        trace.add("bean");
        // 在 Runner 执行时才检查规则，模拟已打印 Started、业务仍未就绪的情况。
        return args -> {
            // 两次实验只改变预热结果。失败时同步抛出异常，让 Boot 进入失败处理路径。
            if (args.containsOption("fail")) {
                throw new IllegalStateException("规则文件缺失");
            }
            // 只有完成预热的路径才打印实际加载的规则类型。
            trace.add("warmup=" + args.getOptionValues("catalog").get(0));
        };
    }

    /** 过滤其他事件，只保留从准备环境到允许接流量之间的关键节点。 */
    private static void observe(ApplicationEvent event) {
        // 环境准备在上下文创建前发生，普通监听器 Bean 看不到这个早期事件。
        if (event instanceof ApplicationEnvironmentPreparedEvent) {
            trace.add("environment");
        } else if (event instanceof ApplicationPreparedEvent) {
            // 配置源已经载入，下一步才进入 refresh。
            trace.add("prepared");
        } else if (event instanceof ContextRefreshedEvent) {
            // Spring Framework 在完成刷新时发布这个事件。
            trace.add("refreshed");
        } else if (event instanceof ApplicationStartedEvent) {
            // Boot 这时还没有执行 Runner。
            trace.add("started");
        } else if (event instanceof ApplicationReadyEvent) {
            // 标记 Runner 全部返回之后发布的 Ready 事件。
            trace.add("ready");
        } else if (event instanceof AvailabilityChangeEvent<?> change
                && change.getState() == ReadinessState.ACCEPTING_TRAFFIC) {
            // 只记录接流量信号，忽略 Started 后的存活信号。
            trace.add("accepting");
        } else if (event instanceof ApplicationFailedEvent failure) {
            // 失败时 run 不会正常返回。在事件现场保留轨迹，便于与成功路径逐项对比。
            trace.add("failed=" + failure.getException().getClass().getSimpleName());
            System.err.println(String.join(" -> ", trace));
        }
    }

    /** 默认核对完整事件顺序。单独传入 --fail 可触发预热异常，异常保留给启动器处理。 */
    public static void main(String[] args) {
        // 只接收实验约定的开关，不把任意启动参数透传给 Boot。
        if (args.length > 1 || (args.length == 1 && !"--fail".equals(args[0]))) {
            throw new IllegalArgumentException("只支持无参数或 --fail");
        }
        // 保持两次启动的环境与规则类型一致，失败组只多一个模拟故障开关。
        var options = new ArrayList<>(List.of("--spring.main.web-application-type=none", "--catalog=orders"));
        options.addAll(List.of(args));
        // 显式禁用 Web 环境，不因实验目录中同时有 MVC 依赖就启动服务器。
        var app = new SpringApplication(StartupTrace.class);
        app.setWebApplicationType(WebApplicationType.NONE);
        app.setBannerMode(Banner.Mode.OFF);
        app.setLogStartupInfo(false);
        // 在 run 前注册监听器，覆盖尚未创建容器的阶段。
        app.addListeners((ApplicationListener<ApplicationEvent>) StartupTrace::observe);
        // 在资源块内检查完整顺序，成功和断言失败时都会触发关闭。
        try (var context = app.run(options.toArray(String[]::new))) {
            // 只有 run 已经返回，调用方才拿到了可使用的上下文。
            trace.add("return");
            var expected = List.of("environment", "prepared", "bean", "refreshed", "started",
                    "warmup=orders", "ready", "accepting", "return");
            // 完整比较可发现事件缺失、重复或前后颠倒，避免只验证最终状态。
            if (!context.isActive() || !trace.equals(expected)) {
                throw new AssertionError("Unexpected startup trace: " + trace);
            }
            System.out.println(String.join(" -> ", trace));
        }
    }
}
