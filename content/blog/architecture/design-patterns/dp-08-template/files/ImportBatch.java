import java.util.ArrayList;
import java.util.List;

/** 同一批次的数量校验和结果交付由父类控制，子类只解释各渠道的输入格式。 */
public abstract class ImportBatch {
    /** 将渠道文本解析为整数，范围交由父类校验。格式不符时抛出参数异常，由模板追加行号。 */
    protected abstract int parse(String row);

    /** 默认保留首行数据。渠道若约定了表头，可以检查首行并在确认后跳过。 */
    protected boolean hasHeader(String first) {
        // 普通数量文件没有表头，不能无条件丢掉第一条记录。
        return false;
    }

    /** 将小批量文本转成不可修改的数量列表。空批次或坏行导致整批拒绝，调用期间不写外部存储。 */
    public final List<Integer> read(List<String> rows) {
        // 先检查容器，保证钩子读首行时不会越界。
        if (rows == null || rows.isEmpty()) {
            throw new IllegalArgumentException("空批次");
        }
        // 子类只能决定是否跳过表头，结果暂存于本次调用，避免重用导入器时串批。
        int start = hasHeader(rows.get(0)) ? 1 : 0;
        if (start == rows.size()) {
            throw new IllegalArgumentException("只有表头");
        }
        List<Integer> batch = new ArrayList<>();
        // 保留输入下标，便于按原文件行号定位错误。
        for (int i = start; i < rows.size(); i++) {
            // 解析和领域校验都在追加之前完成，出错时不会交付半批结果。
            try {
                String row = rows.get(i);
                // 空行统一拒绝，避免各个解析器自行决定是否跳过。
                if (row == null || row.isBlank()) {
                    throw new IllegalArgumentException("缺少数量");
                }
                // 子类负责格式，父类限制所有渠道的数量范围。
                int quantity = parse(row);
                if (quantity < 1 || quantity > 999) {
                    throw new IllegalArgumentException("数量必须在 1 到 999 之间");
                }
                // 验证通过后才把这一行加入局部批次。
                batch.add(quantity);
            } catch (IllegalArgumentException cause) {
                // 附上从 1 开始的行号，同时保留格式错误或越界的原始原因。
                throw new IllegalArgumentException("第 " + (i + 1) + " 行无效", cause);
            }
        }
        // 仅在所有数据行通过后交付快照，调用方再决定是否落库。
        return List.copyOf(batch);
    }

    /** 渠道 A 每行一个十进制整数，没有表头。 */
    static final class Plain extends ImportBatch {
        /** 直接解析整数，溢出和非数字输入由父类标记行号。 */
        @Override protected int parse(String row) {
            // 保持严格输入格式，带空格的值无法静默入库。
            return Integer.parseInt(row);
        }
    }

    /** 渠道 B 可带一行 QTY 表头，数据行使用 Q= 前缀。 */
    static final class Tagged extends ImportBatch {
        /** 只跳过完整匹配的表头，未识别的首行留给数据校验。 */
        @Override protected boolean hasHeader(String first) {
            // 常量放左侧，空值会进入模板的缺失校验。
            return "QTY".equals(first);
        }

        /** 去掉渠道前缀后解析数量，拒绝错用其他渠道的文件。 */
        @Override protected int parse(String row) {
            // 未带前缀时不能盲目截掉头两个字符。
            if (!row.startsWith("Q=")) {
                throw new IllegalArgumentException("缺少 Q= 前缀");
            }
            // 前缀后没有数字或数字溢出时由模板统一处理。
            return Integer.parseInt(row.substring(2));
        }
    }

    /** 验证两种输入等价，空文件、表头和坏行按原始位置报告，失败不影响下批。 */
    public static void main(String[] args) {
        // 用同一组边界值对照两条渠道，检验首行是否被错误跳过。
        Tagged tagged = new Tagged();
        List<Integer> expected = List.of(1, 999);
        if (!new Plain().read(List.of("1", "999")).equals(expected)
                || !tagged.read(List.of("QTY", "Q=1", "Q=999")).equals(expected)) {
            throw new AssertionError("两个渠道应得到相同数量");
        }
        // 位置与错误类型分开校验，防止提前返回部分数据。
        List<List<String>> bad = List.of(List.of(), List.of("QTY"), List.of("2"), List.of("QTY", "Q=1", "Q=1000"));
        List<String> reasons = List.of("空批次", "只有表头", "第 1 行无效", "第 3 行无效");
        for (int i = 0; i < bad.size(); i++) {
            // 所有非法样本都应整体拒绝，返回空结果也算失败。
            try {
                tagged.read(bad.get(i));
                throw new AssertionError("错误批次被接收");
            } catch (IllegalArgumentException expectedFailure) {
                // 只有定位与样本一致才算通过，保留意外异常的完整上下文。
                if (!reasons.get(i).equals(expectedFailure.getMessage())) {
                    throw expectedFailure;
                }
                System.out.println(expectedFailure.getMessage());
            }
        }
        // 复用刚刚出错的导入器，上一批的首条合法记录不能混入新批次。
        List<Integer> next = tagged.read(List.of("Q=2"));
        if (!next.equals(List.of(2))) {
            throw new AssertionError("上批数据残留");
        }
        System.out.println("下一批 " + next);
    }
}
