import java.sql.Connection;
import java.sql.SQLException;
import org.h2.jdbcx.JdbcDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 让内层正常结束，外层主动回滚。比较三种传播行为下 JDBC 资源和审计记录的去向。 */
public class TxRoutes {
    /** 无需参数。只使用进程内 H2，关闭最后一条连接即释放数据库。连接错误交给调用者。 */
    public static void main(String[] args) throws SQLException {
        // H2 为每次普通取连接创建独立连接。限制锁等待，避免修改例子后出现长时间阻塞。
        JdbcDataSource db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:routes;LOCK_TIMEOUT=2000");
        // 保留空闲连接，确保建表、运行事务和事后查询之间内存库始终存在。
        try (Connection keeper = db.getConnection()) {
            JdbcTemplate jdbc = new JdbcTemplate(db);
            // 使用独立表和不同主键，排除外键检查或相同行锁对内层的影响。
            jdbc.execute("create table orders (route varchar(32) primary key)");
            jdbc.execute("create table audit_log (route varchar(32) primary key)");
            DataSourceTransactionManager manager = new DataSourceTransactionManager(db);
            TransactionTemplate outer = new TransactionTemplate(manager);

            // 除内层传播属性外，各轮使用相同管理器和操作顺序，按传播名称隔离查询结果。
            for (Propagation mode : new Propagation[]{Propagation.REQUIRED, Propagation.REQUIRES_NEW, Propagation.NESTED}) {
                String route = mode.name();
                TransactionTemplate inner = new TransactionTemplate(manager);
                inner.setPropagationBehavior(mode.value());
                // 外层先建订单，再尝试写入审计，模拟内层返回后才发现订单必须撤销。
                outer.executeWithoutResult(order -> {
                    jdbc.update("insert into orders values (?)", route);
                    // 记录外层在当前线程绑定的资源，分别在内层和回到外层时验证身份。
                    Object holder = TransactionSynchronizationManager.getResource(db);
                    if (holder == null) {
                        // 若没有绑定，比较两个空引用没有意义。
                        throw new AssertionError(route + " 外层缺少 JDBC 资源");
                    }
                    // 内层比较绑定的 ConnectionHolder，验证是否真正挂起了外层资源。
                    inner.executeWithoutResult(audit -> {
                        Object active = TransactionSynchronizationManager.getResource(db);
                        // 只有独立事务应切换资源，其余两种传播方式共用当前连接。
                        boolean shouldShare = mode != Propagation.REQUIRES_NEW;
                        if (active == null || (active == holder) != shouldShare) {
                            // 缺少绑定和复用了错误连接都说明当前实验条件不成立。
                            throw new AssertionError(route + " 内层资源不符合传播规则");
                        }
                        // 记录一次成功的审计写入，内层回调正常返回。
                        jdbc.update("insert into audit_log values (?)", route);
                    });
                    if (holder != TransactionSynchronizationManager.getResource(db)) {
                        // 挂起的外层资源应在内层结束后恢复，其他两轮应一直保留。
                        throw new AssertionError(route + " 外层资源没有恢复");
                    }
                    // 明确要求外层回滚，不依赖异常类型或 catch 位置。
                    order.setRollbackOnly();
                });

                // 等两个逻辑作用域都结束，再从事务之外检查最终可见的行。
                int orders = jdbc.queryForObject("select count(*) from orders where route=?", Integer.class, route);
                int audits = jdbc.queryForObject("select count(*) from audit_log where route=?", Integer.class, route);
                if (orders != 0 || audits != (mode == Propagation.REQUIRES_NEW ? 1 : 0)) {
                    // 仅独立提交的审计应当保留，任何轮次都不能保留订单。
                    throw new AssertionError(route + " orders=" + orders + " audits=" + audits);
                }
                System.out.println(route + " orders=" + orders + " audits=" + audits);
            }
        }
    }
}
