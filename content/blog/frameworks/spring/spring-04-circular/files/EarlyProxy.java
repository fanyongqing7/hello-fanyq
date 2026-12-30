import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.framework.autoproxy.DefaultAdvisorAutoProxyCreator;
import org.springframework.aop.support.AopUtils;
import org.springframework.aop.support.NameMatchMethodPointcutAdvisor;
import org.springframework.beans.factory.BeanCurrentlyInCreationException;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/** 比较允许和禁止早期引用的两次装配，验证库存服务得到的订单对象是否就是最终代理。 */
public final class EarlyProxy {
    /** 双方按接口依赖，使早期生成的 JDK 代理也能注入。 */
    public interface Orders {
        /** 返回订单是否已接好库存依赖，实验只在容器刷新完成后调用。 */
        String status();
    }

    /** 先构造订单服务 A，再为它解析库存服务 B。 */
    public static class OrderService implements Orders {
        // 此处特意用属性填充形成可观察的依赖环。
        @Autowired
        StockService stock;

        /** 只有依赖填充完成后，订单才处于就绪状态。 */
        @Override
        public String status() {
            // 在调用时读取目标对象的真实字段，可检测过早使用。
            return stock == null ? "pending" : "ready";
        }
    }

    /** 库存服务 B 回头依赖 A，创建过程中只保存引用，不调用业务方法。 */
    public static class StockService {
        // 通过 B 持有的引用验证后续调用是否也能经过拦截器。
        @Autowired
        Orders orders;
    }

    /** 以固定的装配次序刷新上下文，只有 allow 控制是否允许早期引用。 */
    static void assemble(boolean allow) {
        // 两次运行各用新的单例表，成功和失败路径都关闭上下文。
        try (var context = new AnnotationConfigApplicationContext()) {
            // 单文件源码运行时目标类型由专用加载器定义，代理需能看见 Orders。
            context.setClassLoader(EarlyProxy.class.getClassLoader());
            context.getDefaultListableBeanFactory().setAllowCircularReferences(allow);

            // 对 status 增加可观测前缀，继续原调用并保留原始异常。
            MethodInterceptor trace = call -> "advised-" + call.proceed();
            var advisor = new NameMatchMethodPointcutAdvisor(trace);
            advisor.setMappedName("status");
            // 注册通知与自动代理创建器，确保 A 需要代理而 B 无须代理。
            context.getBeanFactory().registerSingleton("traceAdvisor", advisor);
            context.registerBean(DefaultAdvisorAutoProxyCreator.class);
            context.registerBean("order", OrderService.class);
            context.registerBean("stock", StockService.class);
            context.refresh();

            // 容器成功刷新后，再从 B 的字段和容器两条路径取 A，核对代理身份和真实行为。
            Orders published = context.getBean(Orders.class);
            Orders early = context.getBean(StockService.class).orders;
            String result = early.status();
            if (!allow || published != early || !AopUtils.isAopProxy(early) || !"advised-ready".equals(result)) {
                // 禁止早期引用却成功、引用分裂、通知缺失或目标未就绪都说明条件发生变化。
                throw new AssertionError("allow=" + allow + ", same=" + (published == early) + ", status=" + result);
            }
            // 输出断言通过的同一引用及经增强的实际结果。
            System.out.println("same=" + (published == early) + ", status=" + result);
        } catch (BeanCreationException failure) {
            // 只接受禁用早期引用时由 A 的重复创建引起的错误，其余异常连同上下文原样传递。
            if (allow || !(failure.getMostSpecificCause() instanceof BeanCurrentlyInCreationException cause)
                    || !"order".equals(cause.getBeanName())) {
                throw failure;
            }
            // 装配失败是第二组对照的预期结果，保留根异常名称供核对。
            System.out.println("allow=false, cause=" + cause.getClass().getSimpleName());
        }
    }

    /** 无需参数。两组装配唯一的变量是是否允许处理单例循环引用。 */
    public static void main(String[] args) {
        // 先验明早期代理与最终代理是同一引用。
        assemble(true);
        // 再禁用早期引用，验证相同的环会在刷新时被拒绝。
        assemble(false);
    }
}
