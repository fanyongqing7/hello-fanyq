import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/** 模拟订单和事件同写、发送确认丢失及积分重复消费。只访问进程内 H2，不连接真实消息队列。 */
public final class OrderReplay {
    /** 订单号与事件号分开，重投时带回相同事件号，积分使用整数。 */
    record Reward(String eventId, String orderId, int points) {}

    /** 无需参数。事务或断言失败时保留异常，关闭最后一个数据库连接后自动释放内存库。 */
    public static void main(String[] args) throws Exception {
        // 将事务管理器和 JDBC 模板绑定到同一数据源，每一轮 execute 都从事务外发起。
        var source = new DriverManagerDataSource("jdbc:h2:mem:replay;LOCK_TIMEOUT=2000");
        var sql = new JdbcTemplate(source);
        sql.setQueryTimeout(3);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        tx.setTimeout(5);

        // 使用一条空闲连接维持 H2 内存库寿命，其他操作均由 Spring 管理各自的连接。
        try (Connection keeper = source.getConnection()) {
            // DDL 单独执行，避免建表的隐式提交干扰事务实验。积分账户固定只有一行。
            sql.execute("create table orders (id varchar primary key)");
            sql.execute("create table outbox (event_id varchar primary key, order_id varchar, points int, sent boolean)");
            sql.execute("create table inbox (event_id varchar primary key, order_id varchar, points int)");
            sql.execute("create table account (balance int)");
            sql.update("insert into account values (0)");

            // 一笔订单模拟业务失败，另一笔正常提交，两者都先写订单与待发事件。
            for (String id : List.of("O-41", "O-42")) {
                // 订单和事件在一个事务中，回滚时不应向后续扫描暴露任何孤立记录。
                tx.executeWithoutResult(status -> {
                    sql.update("insert into orders values (?)", id);
                    sql.update("insert into outbox values (?, ?, 100, false)", "award-" + id, id);
                    if (id.equals("O-41")) {
                        // 显式模拟校验未通过，无需制造网络故障或人为等待。
                        status.setRollbackOnly();
                    }
                });
            }
            // 既要看订单，也要看待发记录，防止一边误提交而另一边正确回滚。
            if (!sql.queryForList("select id from orders", String.class).equals(List.of("O-42"))
                    || !sql.queryForList("select order_id from outbox", String.class).equals(List.of("O-42"))) {
                throw new AssertionError("订单和待发记录必须只剩 O-42");
            }

            // 两次扫描模拟中继进程恢复，列表只表示消息已被接收，不模拟持久化或真实网络。
            var deliveries = new ArrayList<Reward>();
            for (int round = 1; round <= 2; round++) {
                // 此实验每轮只允许一条待发记录，重复发送从表中读取同一个事件号。
                Reward message = sql.queryForObject("select event_id, order_id, points from outbox where not sent",
                        // 将数据库里持久化的三个字段原样交给接收端，重投时不生成新 ID。
                        (row, index) -> new Reward(row.getString(1), row.getString(2), row.getInt(3)));
                deliveries.add(message);
                if (round == 1) {
                    // 首轮故意丢弃发送确认，模拟消息已经收到但中继进程来不及标记成功。
                    continue;
                }
                // 第二轮收到确认才标为已发送，更新条件要求仍处于待发状态。
                int marked = sql.update("update outbox set sent=true where event_id=? and not sent", message.eventId());
                if (marked != 1) {
                    throw new AssertionError("确认后应更新一条待发记录");
                }
            }

            // 对每次投递独立开事务，唯一约束与积分更新共同决定该消息是否生效。
            int duplicates = 0;
            for (Reward reward : deliveries) {
                try {
                    // 先抢占消费记录，只有抢到的事务才会增加积分，后续失败也会回滚占位。
                    tx.executeWithoutResult(status -> {
                        sql.update("insert into inbox values (?, ?, ?)", reward.eventId(), reward.orderId(), reward.points());
                        int changed = sql.update("update account set balance=balance+?", reward.points());
                        if (changed != 1) {
                            // 若目标账户缺失或行数异常，撤销本次消费，给后续重试保留机会。
                            throw new IllegalStateException("目标账户行数异常 " + changed);
                        }
                    });
                } catch (DuplicateKeyException duplicate) {
                    // 本事务唯一可能冲突的是 inbox 主键。等事务回滚后，另查原记录核实载荷。
                    int same = sql.queryForObject("select count(*) from inbox where event_id=? and order_id=? and points=?",
                            Integer.class, reward.eventId(), reward.orderId(), reward.points());
                    if (same != 1) {
                        // 相同 ID 对应不同业务数据时不能确认消费，保留异常供排查。
                        throw new IllegalStateException("重复事件与已入账记录不一致 " + reward.eventId(), duplicate);
                    }
                    // 只有确认相同事件已经入账，才将此次投递计为安全重复。
                    duplicates++;
                }
            }

            // 最终检查实际业务余额和投递状态，同时验证有一条重复消息确实命中了去重分支。
            int pending = sql.queryForObject("select count(*) from outbox where not sent", Integer.class);
            int balance = sql.queryForObject("select balance from account", Integer.class);
            if (deliveries.size() != 2 || duplicates != 1 || pending != 0 || balance != 100) {
                throw new AssertionError("重投状态异常 " + deliveries + ", duplicates=" + duplicates
                        + ", pending=" + pending + ", balance=" + balance);
            }
            // 所有数据库检查通过后才打印结果，避免只凭消费方法调用次数判断入账次数。
            System.out.println("deliveries=" + deliveries.size() + ", duplicates=" + duplicates
                    + ", pending=" + pending + ", balance=" + balance);
        }
    }
}
