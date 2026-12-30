import java.util.ArrayList;
import java.util.List;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.aop.support.AopUtils;

/** 使用同一个下单实现，分别观察 JDK 代理与类代理能看到哪些调用。 */
public class ProxyRoute {
    /** 两个入口都声明在接口上，让两种代理拥有相同的候选方法。 */
    public interface Orders {
        /** 创建一笔订单，内部也要扣一次库存。 */
        void place();

        /** 记录一次实际扣库存动作，供主程序核对是否执行了业务。 */
        void reserve();
    }

    /** 目标实例只供单线程实验使用，计数器用来区分业务次数与拦截次数。 */
    public static class Shop implements Orders {
        private int deductions;

        /** 从目标对象自身发起调用，验证它是否重新经过代理。 */
        public void place() {
            // 故意保留 this，便于与 main 中代理上的同名调用对照。
            this.reserve();
        }

        /** 每进入一次真实库存方法就自增，即使本次调用没有对应的通知。 */
        public void reserve() {
            deductions++;
        }
    }

    /** 不接收参数。两种代理都应拦截两个外部入口，任何次数或顺序偏差都会抛出断言错误。 */
    public static void main(String[] args) {
        // 每轮重建目标和记录表，排除上一轮状态对下一种代理的干扰。
        for (boolean subclass : new boolean[]{false, true}) {
            Shop shop = new Shop();
            List<String> trace = new ArrayList<>();
            // ProxyFactory 从目标推断接口，第二轮显式要求以目标类生成代理。
            ProxyFactory factory = new ProxyFactory(shop);
            factory.setProxyTargetClass(subclass);
            // 给所有候选方法添加同一环绕拦截器，只记录方法名，原样传回结果或异常。
            factory.addAdvice((MethodInterceptor) call -> {
                String name = call.getMethod().getName();
                trace.add("+" + name);
                try {
                    // 恰好推进一次，否则扣库存的次数也会改变。
                    return call.proceed();
                } finally {
                    // 无论成功还是失败，退出都与入口配对，便于识别嵌套调用。
                    trace.add("-" + name);
                }
            });

            // 显式传递目标类加载器，以便单文件启动器加载动态生成的代理类。
            Orders proxy = (Orders) factory.getProxy(Shop.class.getClassLoader());
            if (subclass ? !AopUtils.isCglibProxy(proxy) : !AopUtils.isJdkDynamicProxy(proxy)) {
                // 如果实际代理类型不符合设定，本轮输出不足以证明两种代理都被测到。
                throw new AssertionError("未使用预期的代理类型 " + proxy.getClass());
            }
            // 第一次扣库由目标对象内部发起，第二次由调用方直接经代理发起。
            proxy.place();
            proxy.reserve();
            if (shop.deductions != 2 || !trace.equals(List.of("+place", "-place", "+reserve", "-reserve"))) {
                // 同时验证实际执行与拦截顺序，防止把“没拦到”误判成“没扣库”。
                throw new AssertionError("扣库次数 " + shop.deductions + "，拦截记录 " + trace);
            }
            // 只在本轮通过后输出摘要，便于逐项对照两种代理。
            System.out.println((subclass ? "CGLIB" : "JDK") + " deductions=" + shop.deductions + " trace=" + trace);
        }
    }
}
