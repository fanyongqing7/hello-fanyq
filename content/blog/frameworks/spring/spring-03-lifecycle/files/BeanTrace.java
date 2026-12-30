import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.BeanNameAware;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 在单线程、单次运行中只记录订单客户端的回调，关闭容器后核对完整顺序。 */
public final class BeanTrace {
    // 容器关闭后仍需检查销毁顺序，实验将事件留在外部表中。
    private static final List<String> events = new ArrayList<>();

    /** 模拟一个供订单客户端在初始化时使用的依赖。 */
    static class Credentials {}

    /** 用多个互不重名的回调观察先后关系，实际业务只需选用合适的一种。 */
    static class Client implements BeanNameAware, InitializingBean, DisposableBean {
        // 留空直至容器注入，便于检测初始化是否发生过早。
        private Credentials credentials;

        /** 构造阶段仅标记实例存在，不读取尚未注入的依赖。 */
        Client() {
            events.add("new");
        }

        /** 接收容器解析出的凭证并记录属性填充。 */
        @Autowired
        void setCredentials(Credentials credentials) {
            // 记录依赖进入对象的时点，供初始化检查。
            this.credentials = credentials;
            events.add("inject");
        }

        /** 使用容器提供的 Bean 名标记 Aware 回调，最终断言同时核对该名称。 */
        @Override
        public void setBeanName(String name) {
            events.add("aware(" + name + ")");
        }

        /** 只有凭证已注入，才允许客户端进入初始化流程。 */
        @PostConstruct
        void validate() {
            if (credentials == null) {
                // 依赖缺失时立即阻止创建，避免把错误延迟到处理订单时。
                throw new IllegalStateException("客户端尚未获得凭证");
            }
            // 注解回调执行成功后再记录。
            events.add("post");
        }

        /** 标记 Spring 初始化接口的回调时点。 */
        @Override
        public void afterPropertiesSet() {
            events.add("properties");
        }

        /** 由 Bean 定义指定为自定义初始化方法，模拟客户端已能接单。 */
        public void open() {
            events.add("open");
        }

        /** 标记注解声明的销毁动作，模拟停止接收订单。 */
        @PreDestroy
        void stop() {
            events.add("pre");
        }

        /** 标记 Spring 销毁接口的调用时点。 */
        @Override
        public void destroy() {
            events.add("destroy");
        }

        /** 标记 Bean 定义主动指定的最后一项资源释放动作。 */
        public void release() {
            events.add("release");
        }
    }

    /** 以容器配置额外声明自定义初始化和销毁方法。 */
    @Configuration(proxyBeanMethods = false)
    static class Orders {
        /** 工厂只创建原始实例，凭证注入和生命周期回调均交给容器。 */
        @Bean(initMethod = "open", destroyMethod = "release")
        Client client() {
            return new Client();
        }
    }

    /** 无需参数。关闭上下文后对照完整序列，任一回调缺失、重复或乱序均失败。 */
    public static void main(String[] args) {
        // 让同一容器负责凭证和客户端，正常关闭时自动触发单例的销毁回调。
        try (var context = new AnnotationConfigApplicationContext(Orders.class, Credentials.class)) {
            // 在取得可用对象后留下标记，区分使用阶段和退出阶段。
            context.getBean(Client.class);
            events.add("use");
        }
        // 只有容器关闭后，才应检查销毁阶段的三条记录。
        var expected = List.of("new", "inject", "aware(client)", "post", "properties",
                "open", "use", "pre", "destroy", "release");
        if (!events.equals(expected)) {
            // 直接报告真实序列，便于改动作用域后定位分歧。
            throw new AssertionError("回调顺序变化 " + events);
        }
        // 按时间顺序展示上面实际捕获的事件。
        System.out.println(String.join(" -> ", events));
    }
}
