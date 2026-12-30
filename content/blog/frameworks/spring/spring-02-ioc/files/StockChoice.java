import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Scope;

/** 对同一对仓库分别执行单值、限定值与集合注入，同时验证 prototype 的实际创建时机。 */
public final class StockChoice {
    /** 仓库代码标识库存来源，选择仓库的职责交给装配方。 */
    record Stock(String code) {}

    /** 每次预占库存申请一张独立的凭证，本例只比较它的引用。 */
    static class Ticket {}

    /** 默认单例同时持有直接注入的凭证和按需获取凭证的入口。 */
    record Reservation(Stock ordinary, @Qualifier("fast") Stock express, Map<String, Stock> all,
                       Ticket fixed, ObjectProvider<Ticket> tickets) {}

    /** 配置两种同类型依赖及一个每次查找都要新建的凭证。 */
    @Configuration(proxyBeanMethods = false)
    static class Warehouses {
        /** 普通订单默认走中心仓，未指定限定符的单值依赖优先选择它。 */
        @Bean
        @Primary
        Stock central() {
            // 同类型 Bean 通过不同代码区分，避免把名称当成业务值。
            return new Stock("C");
        }

        /** 把城内前置仓标记为快送候选，限定值与 Bean 名刻意不同。 */
        @Bean
        @Qualifier("fast")
        Stock local() {
            // 返回第二个候选，供快送订单及全集合使用。
            return new Stock("L");
        }

        /** 每次解析该原型定义时分配新凭证，不持有外部资源。 */
        @Bean
        @Scope("prototype")
        Ticket ticket() {
            // 每个凭证需要独立身份，不能返回缓存的对象。
            return new Ticket();
        }
    }

    /** 无需参数。容器用 Reservation 的唯一构造器注入依赖，结果与预期不同时抛出 AssertionError。 */
    public static void main(String[] args) {
        // 在容器中同时注册配置与订单预占服务，结束时统一关闭。
        try (var context = new AnnotationConfigApplicationContext(Warehouses.class, Reservation.class)) {
            // 只检查键集合和引用，不假设 Map 遍历顺序。
            Reservation service = context.getBean(Reservation.class);
            Map<String, Stock> all = service.all();
            if (!all.keySet().equals(Set.of("central", "local"))
                    || service.ordinary() != all.get("central") || service.express() != all.get("local")) {
                // 单值默认仓和快送仓必须分别指向对应的库存 Bean。
                throw new AssertionError("仓库选择与定义不符 " + service);
            }

            // 再取一次单例，读取已有字段，并对提供者连续发起两次新的解析请求。
            boolean fixedSame = service.fixed() == context.getBean(Reservation.class).fixed();
            boolean freshSame = service.tickets().getObject() == service.tickets().getObject();
            if (!fixedSame || freshSame) {
                // 固定字段随单例复用，原型提供者每次应得到新凭证。
                throw new AssertionError("fixedSame=" + fixedSame + ", freshSame=" + freshSame);
            }
            // 逐项输出判断结果，便于对照单值与集合的差异。
            System.out.println("ordinary=" + service.ordinary().code() + ", express=" + service.express().code()
                    + ", all=" + all.size() + ", fixedSame=" + fixedSame + ", freshSame=" + freshSame);
        }
    }
}
