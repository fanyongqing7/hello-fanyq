import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import org.h2.jdbcx.JdbcDataSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.annotation.Transactional;

/** 用真实的声明式事务比较谁先看到异常，并核对事务外的最终提交结果。 */
public class RollbackProbe {
    /** 只启用事务代理，不扫描其他文章中的组件，保证各个实验可放在同一目录。 */
    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    public static class Config {}

    /** 标记预设的库存不足，便于只捕获实验预期的业务异常。 */
    static class SoldOut extends RuntimeException {}

    /** 无接口服务使用类代理。显式传入调用对象仅用于对比两次走过的路径。 */
    public static class Orders {
        private final JdbcTemplate jdbc;

        /** 传入与事务管理器使用同一数据源的模板，使两次写入都参与本地事务。 */
        public Orders(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        /** route 标识实验轮次。若入口为空，走自调用，否则通过传入的代理扣库存。 */
        @Transactional
        public void place(String route, Orders entry) {
            // 先写订单，再在相同位置捕获库存异常，保持两轮的业务逻辑完全一致。
            jdbc.update("insert into journal values (?, 'order')", route);
            Orders receiver = entry == null ? this : entry;
            try {
                // 只切换调用接收者。代理会创建参与外层事务的逻辑作用域。
                receiver.reserve(route);
            } catch (SoldOut expected) {
                // 模拟错误恢复逻辑，故意让外层正常返回。此时共享事务可能已被标为只回滚。
                System.out.println(route + " caught=SoldOut");
            }
        }

        /** 写一行库存操作记录后固定失败，让测试能发现两条本应同时撤销的记录。 */
        @Transactional
        public void reserve(String route) {
            jdbc.update("insert into journal values (?, 'reserve')", route);
            // 由调用方决定在哪一层捕获该运行时异常，数据库本身保持正常。
            throw new SoldOut();
        }

        /** 写入后抛出受检异常，观察默认回滚规则。 */
        @Transactional
        public void checked(String route) throws IOException {
            jdbc.update("insert into journal values (?, 'order')", route);
            // 使用合成异常，不需要真实文件或网络。
            throw new IOException("预设的对账文件错误");
        }

        /** 外部进入本方法就按明确的回滚规则执行，复用原方法体以排除 SQL 差异。 */
        @Transactional(rollbackFor = IOException.class)
        public void strict(String route) throws IOException {
            // 此处自调用不会引入第二个事务拦截器，受检异常直接传给 strict 的代理。
            this.checked(route);
        }
    }

    /** 无需参数。每轮在代理返回或抛错后读取提交结果，非预设的数据库异常直接上抛。 */
    public static void main(String[] args) throws SQLException {
        // 每轮按名称区分数据，使用内存库并限制锁等待。最后一条连接关闭后自动释放。
        JdbcDataSource db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:rollback_probe;LOCK_TIMEOUT=2000");
        // 保持内存库在实验期间存活，并确保失败时也会先关容器再关连接。
        try (Connection keeper = db.getConnection();
                AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            JdbcTemplate jdbc = new JdbcTemplate(db);
            jdbc.execute("create table journal (route varchar(24), step_name varchar(24))");
            // JDK 17 单文件启动器使用独立的类加载器，生成代理时也需能看到本文件中的类。
            context.setClassLoader(Orders.class.getClassLoader());
            // 直接注册同一数据源上的模板与管理器，由容器为业务对象生成事务代理。
            context.getBeanFactory().registerSingleton("jdbc", jdbc);
            context.getBeanFactory().registerSingleton("transactionManager", new DataSourceTransactionManager(db));
            context.register(Config.class, Orders.class);
            context.refresh();
            Orders proxy = context.getBean(Orders.class);

            // 第一轮没有内层拦截器，外层捕获异常后两条记录都提交。
            proxy.place("self", null);
            verify(jdbc, "self", 2);
            try {
                // 第二轮让库存操作也经过代理，外层尝试提交时必须察觉共享事务被标记。
                proxy.place("proxy", proxy);
                throw new AssertionError("外层未报告意外回滚");
            } catch (UnexpectedRollbackException expected) {
                // 预设异常必须在代理外捕获，确保外层事务已经结束。
                System.out.println("proxy result=UnexpectedRollbackException");
            }
            verify(jdbc, "proxy", 0);

            // 最后两轮均向调用者抛 IOException，只有显式配置回滚的路径不保留记录。
            for (String route : new String[]{"checked", "strict"}) {
                try {
                    if (route.equals("checked")) {
                        // 默认规则下，抛出该受检异常仍会尝试提交。
                        proxy.checked(route);
                    } else {
                        // strict 的规则明确包含 IOException，因此这次必须回滚。
                        proxy.strict(route);
                    }
                    throw new AssertionError(route + " 未抛出预设异常");
                } catch (IOException expected) {
                    // 同时核对异常类型和提交结果，不能从抛错直接推断数据库已回滚。
                    verify(jdbc, route, route.equals("checked") ? 1 : 0);
                }
            }
        }
    }

    /** 事务外按轮次读取记录数，与期望不符时连同轮次及实测值报告。 */
    private static void verify(JdbcTemplate jdbc, String route, int expected) {
        int rows = jdbc.queryForObject("select count(*) from journal where route=?", Integer.class, route);
        if (rows != expected) {
            // 对比实际数据，避免仅凭日志把正常返回当作提交成功。
            throw new AssertionError(route + " expected=" + expected + " rows=" + rows);
        }
        System.out.println(route + " rows=" + rows);
    }
}
