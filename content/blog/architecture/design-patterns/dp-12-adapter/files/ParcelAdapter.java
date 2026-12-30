import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.Objects;

/** 演示订单系统怎样适配两套快递查询协议。所有回包均由本地替身提供。 */
public final class ParcelAdapter {
    /** 区分明确的业务结果与供应商返回了新枚举值的情况。 */
    enum State { IN_TRANSIT, DELIVERED, NOT_FOUND, UNKNOWN }

    /** 订单详情依赖的目标接口。调用方只需提供保留前导零的运单号。 */
    interface Tracking {
        /** 返回运输状态，通信失败和无效响应通过 IOException 交给调用方处理。 */
        State lookup(String number) throws IOException;
    }

    /** 假设旧供应商要求站点编号和运单号分开传入，返回两位业务码。 */
    interface DepotApi {
        /** 由供应商完成查询，网络超时会抛出 SocketTimeoutException。 */
        String trace(int depot, String number) throws IOException;
    }

    /** 在构造时绑定供应商与站点，避免把站点参数泄漏给订单服务。 */
    record DepotTracking(DepotApi api, int depot) implements Tracking {
        /** 服务启动时拒绝缺失的客户端或无效站点，以免把配置错误误报成无此运单。 */
        DepotTracking {
            // 绑定一个可用的客户端，自检时可以换成内存替身。
            Objects.requireNonNull(api, "未配置快递客户端");
            // 该供应商约定站点编号从 1 开始。
            if (depot <= 0) {
                throw new IllegalArgumentException("站点编号应为正数");
            }
        }

        /** 按旧协议查询，保留通信异常，对空回包报错，对新增业务码返回未知状态。 */
        @Override
        public State lookup(String number) throws IOException {
            // 调用前拒绝空运单号。号码可能以零开头，不能解析为整数。
            if (number == null || number.isBlank()) {
                throw new IllegalArgumentException("运单号不能为空");
            }
            // 站点由适配器补齐。只调用一次，不在业务层不知情时重复请求。
            String code = api.trace(depot, number);
            // 空值违反回包约定，缺少证据判断是否有此运单。
            if (code == null || code.isBlank()) {
                throw new IOException("快递响应缺少业务码");
            }
            // 只将文档明确约定的状态映射为确定结果。
            return switch (code) {
                // 运输中的运单需要继续跟踪。
                case "10" -> State.IN_TRANSIT;
                // 供应商明确返回签收码才能展示已签收。
                case "20" -> State.DELIVERED;
                // 站点明确查无此单，区别于网络故障。
                case "40" -> State.NOT_FOUND;
                // 协议扩展时不猜测新码的含义，由上游展示待确认。
                default -> State.UNKNOWN;
            };
        }
    }

    /** 不访问网络，验证参数转换、业务结果以及异常是否按原有语义传递。 */
    public static void main(String[] args) throws IOException {
        // 用内存替身检查适配器传给供应商的站点，按运单号模拟不同结果。
        DepotApi fake = (depot, number) -> {
            // 站点丢失或被错误改写时立即终止实验。
            if (depot != 7) {
                throw new AssertionError("站点转换错误");
            }
            // 不同号码覆盖成功、协议升级、空响应与通信失败。
            return switch (number) {
                // 前导零丢失就无法命中这笔已签收的运单。
                case "0007" -> "20";
                // 普通运输状态应继续展示配送中。
                case "0008" -> "10";
                // 新状态码只能显示待确认。
                case "0009" -> "91";
                // 缺少回包不能解释成没有运单。
                case "0010" -> null;
                // 保留特定异常类型，便于上游决定是否重试。
                case "0011" -> throw new SocketTimeoutException("模拟查询超时");
                // 剩余的有效号码在本站点无记录。
                default -> "40";
            };
        };
        // 从订单侧只调用目标接口，检查四种互斥的业务结果。
        Tracking tracking = new DepotTracking(fake, 7);
        if (tracking.lookup("0007") != State.DELIVERED || tracking.lookup("0008") != State.IN_TRANSIT
                || tracking.lookup("0009") != State.UNKNOWN || tracking.lookup("0012") != State.NOT_FOUND) {
            throw new AssertionError("状态映射不符合约定");
        }
        // 无效输入必须在访问供应商之前被拒绝。
        try {
            tracking.lookup(" ");
            throw new AssertionError("空运单号未被拒绝");
        } catch (IllegalArgumentException expected) {
            // 打印校验结果，避免把业务校验失败与网络错误混淆。
            System.out.println(expected.getMessage());
        }
        // 空响应应暴露协议异常，不能返回任何确定的业务状态。
        try {
            tracking.lookup("0010");
            throw new AssertionError("空响应被当成业务结果");
        } catch (IOException expected) {
            // 展示协议错误，供读者与下一个网络异常对照。
            System.out.println(expected.getMessage());
        }
        // 只接受原本的超时类型，若被改写成笼统网络异常则自检失败。
        try {
            tracking.lookup("0011");
            throw new AssertionError("超时被当成业务结果");
        } catch (SocketTimeoutException expected) {
            // 走到此处说明调用者仍可根据具体异常类型作决定。
            System.out.println(expected.getMessage());
        }
    }
}
