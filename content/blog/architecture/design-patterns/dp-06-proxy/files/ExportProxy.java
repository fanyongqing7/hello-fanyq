import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicInteger;

/** 通过真实对象调用次数与代理检查次数，观察拒绝、异常和自调用的区别。 */
public final class ExportProxy {
    /** 代理与目标共同暴露的导出契约，调用方能按原类型处理输出异常。 */
    interface Export {
        /** 导出一条正整数订单号，输出失败时抛出 IOException。 */
        String one(long id) throws IOException;

        /** 导出两条订单，内部调用单条导出，任何一次失败都向上传播。 */
        String pair(long first, long second) throws IOException;
    }

    /** 用内存文本模拟输出。测试顺序执行，计数器只供主线程检查。 */
    static final class Report implements Export {
        // 用单条方法的进入次数判断拒绝请求是否真的被拦在目标对象之外。
        int entered;

        /** 模拟成功、输入错误与特定订单触发的输出故障。 */
        public String one(long id) throws IOException {
            // 进入方法就计数，便于区分代理拒绝与目标校验失败。
            entered++;
            // 订单号必须是正整数，调用方负责修正输入。
            if (id <= 0) {
                throw new IllegalArgumentException("订单号须为正");
            }
            // 固定一个测试值模拟 I/O 故障，无需依赖文件系统或网络。
            if (id == 99) {
                throw new IOException("模拟写出失败");
            }
            // 仅返回演示用的订单号，不执行真实写入。
            return Long.toString(id);
        }

        /** 在目标内部直接调用两次 one，观察这两次是否经过代理。 */
        public String pair(long first, long second) throws IOException {
            // 此处的 this 指向目标本身，两个调用都不会重新进入代理。
            return this.one(first) + "\n" + this.one(second);
        }
    }

    /** 用固定的授权结果模拟当前任务的策略，checks 记录业务入口的检查次数。 */
    static Export guard(Export target, boolean allowed, AtomicInteger checks) {
        // 仅代理 Export 接口。处理器按方法类别分发，原样传回结果或业务异常。
        return (Export) Proxy.newProxyInstance(Export.class.getClassLoader(),
                new Class<?>[]{Export.class}, (proxy, method, args) -> {
                    // 对象身份方法不执行导出，也不应触发业务授权或递归调用。
                    if (method.getDeclaringClass() == Object.class) {
                        return switch (method.getName()) {
                            // 使用代理自身的身份比较，保证代理与自己相等。
                            case "equals" -> proxy == args[0];
                            // 身份哈希与引用相等语义保持一致。
                            case "hashCode" -> System.identityHashCode(proxy);
                            // 固定描述避免在处理器中拼接 proxy 引发递归。
                            case "toString" -> "GuardedExport";
                            // 这里仅预期 JDK 分派的三个 Object 方法。
                            default -> throw new AssertionError(method);
                        };
                    }
                    // 每次外部业务调用检查一次，拒绝时不能触达目标。
                    checks.incrementAndGet();
                    if (!allowed) {
                        throw new SecurityException("当前任务无导出权限");
                    }
                    try {
                        // 反射必须调用真正的目标，调用代理自身会重新进入处理器。
                        return method.invoke(target, args);
                    } catch (InvocationTargetException wrapped) {
                        // 去掉反射包装层，使已声明的 IOException 仍能被调用者捕获。
                        throw wrapped.getCause();
                    }
                });
    }

    /** 验证代理身份、拒绝路径、自调用检查次数以及两种目标异常的类型。 */
    public static void main(String[] args) throws IOException {
        // 同一目标分别模拟已授权和无权限的两次任务。
        var target = new Report();
        var checks = new AtomicInteger();
        Export denied = guard(target, false, checks);
        Export allowed = guard(target, true, checks);
        // 身份方法无需业务权限，且不同代理在本例中不相等。
        if (!denied.equals(denied) || denied.equals(allowed) || !denied.toString().equals("GuardedExport")
                || denied.hashCode() != System.identityHashCode(denied) || checks.get() != 0) {
            throw new AssertionError("代理身份方法异常");
        }
        try {
            // 拒绝分支应在调用目标之前终止。
            denied.one(7);
            throw new AssertionError("越权导出未被拒绝");
        } catch (SecurityException expected) {
            // 同时检查入口与目标计数，防止先导出再抛出权限异常。
            if (checks.get() != 1 || target.entered != 0) {
                throw new AssertionError("拒绝前已调用目标", expected);
            }
        }
        // 清空检查次数，隔离上一条拒绝路径的影响。
        checks.set(0);
        if (!allowed.pair(7, 8).equals("7\n8") || checks.get() != 1 || target.entered != 2) {
            throw new AssertionError("自调用路径与预期不一致");
        }
        try {
            // 明确声明的受检异常应保留原类型和故障信息。
            allowed.one(99);
            throw new AssertionError("输出故障被吞掉");
        } catch (IOException expected) {
            // 未预期的输出错误连同原堆栈一起传播。
            if (!"模拟写出失败".equals(expected.getMessage())) {
                throw expected;
            }
        }
        try {
            // 非法输入应保留原始参数异常，不能变成反射包装异常。
            allowed.one(0);
            throw new AssertionError("非法订单未被拒绝");
        } catch (IllegalArgumentException expected) {
            // 防止把代理本身的参数传递错误当成订单校验失败。
            if (!"订单号须为正".equals(expected.getMessage())) {
                throw expected;
            }
        }
        // 只有权限、调用计数和异常类型全部正确才报告成功。
        System.out.println("PASS ExportProxy");
    }
}
