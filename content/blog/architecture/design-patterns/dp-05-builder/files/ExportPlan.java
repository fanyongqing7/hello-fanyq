import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** 一份已校验的订单导出计划，日期两端都包含，列顺序按调用方指定。 */
public record ExportPlan(LocalDate from, LocalDate to, List<Column> columns, int pageSize) {
    /** 只允许选择约定的列，调用方不能传入任意表达式。 */
    public enum Column { ID, CENTS, CREATED }

    /** 所有创建入口都检查日期、分页和列配置，并隔离调用者的可变列表。 */
    public ExportPlan {
        // 明确指出缺失的边界，避免在日期运算中才触发空指针。
        Objects.requireNonNull(from, "缺少开始日期");
        Objects.requireNonNull(to, "缺少结束日期");
        // 间隔 30 天对应含首尾的 31 个自然日。同一天导出合法。
        long gap = ChronoUnit.DAYS.between(from, to);
        if (gap < 0 || gap > 30) {
            throw new IllegalArgumentException("日期范围应为 1 到 31 天");
        }
        // 限制单批行数，显式传入 0 不等同于没有配置。
        if (pageSize < 1 || pageSize > 1000) {
            throw new IllegalArgumentException("每页行数应为 1 到 1000");
        }
        // 在检查内容前获得不可修改的快照，空列表引用或空元素交由 copyOf 拒绝。
        columns = List.copyOf(columns);
        // 业务要求至少一列且列名唯一。仅用集合查重，不改变原有输出顺序。
        if (columns.isEmpty() || new HashSet<>(columns).size() != columns.size()) {
            throw new IllegalArgumentException("导出列不能为空或重复");
        }
    }

    /** 只在一个任务内逐步收集参数，交给计划构造器执行最终校验。 */
    public static final class Builder {
        // 必填日期在创建时提供，可选的每页行数采用业务默认值。
        private final LocalDate from;
        private final LocalDate to;
        private int pageSize = 200;
        // 保留列的添加顺序。生成的计划不会继续引用这个可变列表。
        private final List<Column> columns = new ArrayList<>();

        /** 固定含首尾的查询区间，构建最终计划时统一检查日期约束。 */
        public Builder(LocalDate from, LocalDate to) {
            // 记录边界，后续添加列或指定分页都不改变查询范围。
            this.from = from;
            this.to = to;
        }

        /** 追加一列并返回当前建造者，拒绝缺失的列名。 */
        public Builder add(Column column) {
            // 在写入前检查，避免失败调用污染后续构建。
            columns.add(Objects.requireNonNull(column, "列名不能为空"));
            return this;
        }

        /** 覆盖单批行数并返回当前建造者，同一任务最后一次设置生效。 */
        public Builder pageSize(int size) {
            // 保留调用者的实际输入，便于构建时识别非法的零值。
            pageSize = size;
            return this;
        }

        /** 每次返回一个独立计划，若参数非法则抛错且不返回半成品。 */
        public ExportPlan build() {
            // 唯一的最终校验与列表快照都在产品构造器中完成。
            return new ExportPlan(from, to, columns, pageSize);
        }
    }

    /** 执行应被拒绝的操作，若未失败或异常类型错误就让自检失败。 */
    private static void rejects(Class<? extends RuntimeException> type, Runnable attempt) {
        try {
            // 被测调用正常返回意味着业务校验失效。
            attempt.run();
            throw new AssertionError("未拒绝非法操作，预期 " + type.getSimpleName());
        } catch (RuntimeException error) {
            // 原样传播意外异常，保留堆栈便于定位。
            if (!type.isInstance(error)) {
                throw error;
            }
        }
    }

    /** 对照两次构建的结果，覆盖可变列表、日期边界及绕过 Builder 的输入。 */
    public static void main(String[] args) {
        // 固定日期，避免自检结果受系统时钟或月底跨月影响。
        LocalDate day = LocalDate.of(2026, 1, 1);
        var builder = new Builder(day, day.plusDays(30)).add(Column.ID);
        var first = builder.build();
        var second = builder.add(Column.CENTS).pageSize(1000).build();
        // 二次构建必须保留原列序，也不能回写第一次的列或分页。
        if (!first.columns().equals(List.of(Column.ID)) || first.pageSize() != 200
                || !second.columns().equals(List.of(Column.ID, Column.CENTS)) || second.pageSize() != 1000) {
            throw new AssertionError("计划快照或默认值错误");
        }
        // 同一天、每批一行合法，直接使用构造器也必须复制输入列表。
        var input = new ArrayList<>(List.of(Column.CREATED));
        var single = new ExportPlan(day, day, input, 1);
        input.clear();
        if (!single.columns().equals(List.of(Column.CREATED))) {
            throw new AssertionError("调用者能回写已构建的列");
        }
        // 尝试通过访问器修改快照，必须被不可修改的列表拒绝。
        rejects(UnsupportedOperationException.class, () -> first.columns().clear());
        // 缺失日期或列名应在各自的非空检查处失败。
        rejects(NullPointerException.class, () -> new Builder(null, day).add(Column.ID).build());
        rejects(NullPointerException.class, () -> builder.add(null));
        // 日期倒置或首尾合计 32 天均不允许。
        rejects(IllegalArgumentException.class, () -> new Builder(day, day.minusDays(1)).add(Column.ID).build());
        rejects(IllegalArgumentException.class, () -> new Builder(day, day.plusDays(31)).add(Column.ID).build());
        // 空列和重复列不能产生含义不明的报表。
        rejects(IllegalArgumentException.class, () -> new Builder(day, day).build());
        rejects(IllegalArgumentException.class, () -> new Builder(day, day).add(Column.ID).add(Column.ID).build());
        // 显式的 0 不触发默认值，超过上限也不能绕过最终校验。
        rejects(IllegalArgumentException.class, () -> builder.pageSize(0).build());
        rejects(IllegalArgumentException.class, () -> new ExportPlan(day, day, List.of(Column.ID), 1001));
        // 所有约束及隔离行为均通过后才报告成功。
        System.out.println("PASS ExportPlan");
    }
}
