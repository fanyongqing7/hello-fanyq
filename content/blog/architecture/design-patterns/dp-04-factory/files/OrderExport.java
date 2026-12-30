/** 同一份数字订单可以导出成 CSV 或 TSV，示范三处创建决策。 */
public final class OrderExport {
    /** 负责生成表头，列序与数据行必须一致。 */
    interface Header {
        /** 返回不带换行符的列名行，供任务统一拼接。 */
        String text();
    }

    /** 只接受任务已验证的正订单号与非负分值，避免涉及文本转义。 */
    interface Row {
        /** 把订单号、金额分值格式化为一行，不加行尾换行符。 */
        String text(long id, long cents);
    }

    /** 抽象工厂将两种产品成组提供，让任务只选一次格式。 */
    interface Format {
        /** 取得当前格式的表头生成器。 */
        Header header();

        /** 取得与表头兼容的数据行生成器。 */
        Row row();
    }

    /** 逗号分隔的两个生成器必须遵守相同的字段顺序。 */
    static final class Csv implements Format {
        /** 创建输出固定 CSV 列名的回调。 */
        public Header header() {
            // 每次生成表头时使用逗号分隔列名。
            return () -> "id,cents";
        }

        /** 创建按列顺序输出数字的 CSV 回调。 */
        public Row row() {
            // 输入来自任务的校验结果，直接拼接两个整数。
            return (id, cents) -> id + "," + cents;
        }
    }

    /** 制表符分隔的两种产品交给同一实现选择。 */
    static final class Tsv implements Format {
        /** 创建输出固定 TSV 列名的回调。 */
        public Header header() {
            // 表头与数据行都使用制表符。
            return () -> "id\tcents";
        }

        /** 创建按列顺序输出数字的 TSV 回调。 */
        public Row row() {
            // 只有中间的分隔符使用制表符，不附加空白列。
            return (id, cents) -> id + "\t" + cents;
        }
    }

    /** 任务决定何时请求格式，子类决定提供哪一种。 */
    abstract static class Job {
        /** 工厂方法返回本次任务所用的格式工厂。 */
        abstract Format createFormat();

        /** 检查正整数订单号与非负分值，返回带表头的一条记录。 */
        final String run(long id, long cents) {
            // 遇到无效订单直接拒绝，避免先创建输出对象再失败。
            if (id <= 0 || cents < 0) {
                throw new IllegalArgumentException("订单号须为正，金额不能为负");
            }
            // 一次选择同时约束表头和数据行，防止在两处分开路由。
            Format format = createFormat();
            return format.header().text() + "\n" + format.row().text(id, cents);
        }
    }

    /** CSV 任务只负责提供逗号分隔的格式工厂。 */
    static final class CsvJob extends Job {
        /** 创建一套匹配的 CSV 产品。 */
        Format createFormat() {
            return new Csv();
        }
    }

    /** TSV 任务沿用父类校验和拼接顺序。 */
    static final class TsvJob extends Job {
        /** 创建一套匹配的 TSV 产品。 */
        Format createFormat() {
            return new Tsv();
        }
    }

    /** 简单工厂只接受约定的小写格式名，缺失或不支持时拒绝创建。 */
    static Job select(String key) {
        // 提前处理缺失值，避免 switch 对 null 抛出缺少上下文的异常。
        if (key == null) {
            throw new IllegalArgumentException("缺少导出格式");
        }
        // 格式名来自请求，只允许显式登记的任务。
        return switch (key) {
            // 财务下载采用逗号分隔。
            case "csv" -> new CsvJob();
            // 对账文件采用制表符分隔。
            case "tsv" -> new TsvJob();
            // 未约定的格式不能静默降级，否则文件名与正文可能不一致。
            default -> throw new IllegalArgumentException("不支持的导出格式");
        };
    }

    /** 自检完整输出、零金额、非法格式和非法订单，失败时抛错。 */
    public static void main(String[] args) {
        // 比较整个文件，捕获表头和数据使用不同分隔符的错误。
        if (!select("csv").run(7, 0).equals("id,cents\n7,0")
                || !select("tsv").run(7, 99).equals("id\tcents\n7\t99")) {
            throw new AssertionError("导出产品不匹配");
        }
        // 三类格式错误都应在创建任务前被拒绝。
        for (String key : new String[]{null, "", "xls"}) {
            try {
                // 若选择成功，则说明错误输入触发了隐式回退。
                select(key);
                throw new AssertionError("接受了非法格式");
            } catch (IllegalArgumentException expected) {
                // 只有明确的格式错误可视为预期失败。
                if (!expected.getMessage().contains("格式")) {
                    throw expected;
                }
            }
        }
        // 订单号为零与负金额分别验证父类的两条校验规则。
        for (long[] order : new long[][]{{0, 1}, {7, -1}}) {
            try {
                // 合法格式必须继续遵守订单约束。
                select("csv").run(order[0], order[1]);
                throw new AssertionError("接受了非法订单");
            } catch (IllegalArgumentException expected) {
                // 其他参数异常不能冒充订单校验失败。
                if (!expected.getMessage().contains("订单号")) {
                    throw expected;
                }
            }
        }
        // 仅全部路径符合预期时输出成功标记。
        System.out.println("PASS OrderExport");
    }
}
