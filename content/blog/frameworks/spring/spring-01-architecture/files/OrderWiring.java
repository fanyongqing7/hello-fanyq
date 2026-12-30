import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 用固定运费的订单对比手动装配与容器装配，并检查同名 Bean 在不同容器中的身份。 */
public final class OrderWiring {
    /** 每个报价只持有自己的运费，金额全部用分表示。 */
    record Shipping(int fee) {}

    /** 构造器要求提供运费规则，订单服务无需知道容器或运费规则的来源。 */
    record Checkout(Shipping shipping) {
        /** 对实验中的小额、非负商品合计加一次运费，返回应付金额（分）。 */
        int total(int subtotal) {
            // 两条装配路径共用同一计算，避免把规则变化误判为容器行为。
            return Math.addExact(subtotal, shipping.fee());
        }
    }

    /** 所有依赖通过方法参数注入，无需拦截配置类内部的方法调用。 */
    @Configuration(proxyBeanMethods = false)
    static class Orders {
        /** 每个上下文提供自己的固定运费规则，便于验证跨容器隔离。 */
        @Bean
        Shipping shipping() {
            // 为当前容器创建计费依赖，500 分即 5 元。
            return new Shipping(500);
        }

        /** 用容器提供的运费规则创建订单服务，旧名称 cashier 和新名称 checkout 指向同一定义。 */
        @Bean({"checkout", "cashier"})
        Checkout checkout(Shipping shipping) {
            // 把依赖传入构造器，计算规则保持独立。
            return new Checkout(shipping);
        }
    }

    /** 无需参数。比较结果与引用身份，任何条件不成立都抛出 AssertionError。 */
    public static void main(String[] args) {
        // 在普通 Java 中组装一份基准对象，避免把计费差异归因于 Spring。
        Checkout manual = new Checkout(new Shipping(500));
        // 用相同配置创建两个互不关联的容器，退出时均关闭。
        try (var first = new AnnotationConfigApplicationContext(Orders.class);
             var second = new AnnotationConfigApplicationContext(Orders.class)) {
            // 同一笔订单在两种装配路径下都应收 3500 分。
            Checkout managed = first.getBean("checkout", Checkout.class);
            int amount = managed.total(3000);
            if (amount != 3500 || manual.total(3000) != amount) {
                // 既检查绝对值，也检查两种装配得到的计算结果。
                throw new AssertionError("订单金额异常，容器结果为 " + amount);
            }

            // record 内容相同会导致 equals 返回 true，这里用 == 验证是否为同一实例。
            boolean aliasSame = managed == first.getBean("cashier");
            boolean crossSame = managed == second.getBean("checkout");
            if (!aliasSame || crossSame) {
                // 两个环境分别创建实例，别名只应在本环境复用。
                throw new AssertionError("aliasSame=" + aliasSame + ", crossSame=" + crossSame);
            }
            // 输出只依赖固定数据，便于改变装配条件后对照。
            System.out.println("amount=" + amount + ", aliasSame=" + aliasSame + ", crossSame=" + crossSame);
        }
    }
}
