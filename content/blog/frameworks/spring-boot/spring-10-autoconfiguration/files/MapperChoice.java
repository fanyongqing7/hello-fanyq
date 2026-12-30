import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.context.annotation.ImportCandidates;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

/** 对照两个全新容器，观察用户提供 ObjectMapper 后 Boot 具体撤掉了哪一个默认定义。 */
public class MapperChoice {
    /** 限定到一个候选项，保留它的类级和方法级条件，避免其他自动配置影响结论。 */
    @ImportAutoConfiguration(JacksonAutoConfiguration.class)
    static class JsonOnly {}

    /** 每轮只改变是否注册用户定义，校验条件报告、实际选中的 Bean 及相邻的构建器。 */
    static void compare(boolean custom) {
        // 独立刷新并关闭两个容器，第一轮的单例和报告都不能影响第二轮。
        try (var context = new AnnotationConfigApplicationContext()) {
            // JDK 17 单文件启动器用独立类加载器编译源码，导入选择器需要用它按类名找到 JsonOnly。
            context.setClassLoader(MapperChoice.class.getClassLoader());
            // 模拟业务方声明具体返回类型的工厂方法，让条件在创建对象前就能识别它。
            if (custom) {
                // 交给容器按需构造普通 ObjectMapper，不经过 Boot 默认的构建器。
                context.registerBean("ordersMapper", ObjectMapper.class, () -> new ObjectMapper());
            }
            // 仅导入 Jackson，刷新后再读取已经完成条件判断的定义。
            context.register(JsonOnly.class);
            context.refresh();

            // 用源码中的嵌套类与工厂方法定位报告。类条件命中不能代替方法条件。
            var outcomes = ConditionEvaluationReport.get(context.getBeanFactory())
                    .getConditionAndOutcomesBySource()
                    .get(JacksonAutoConfiguration.class.getName()
                            + "$JacksonObjectMapperConfiguration#jacksonObjectMapper");
            var names = context.getBeanNamesForType(ObjectMapper.class);
            boolean builder = context.getBean(Jackson2ObjectMapperBuilder.class) != null;
            String expected = custom ? "ordersMapper" : "jacksonObjectMapper";
            // 必须同时满足候选唯一、名称正确、方法条件随用户定义反转、构建器仍可用。
            if (names.length != 1 || !expected.equals(names[0]) || outcomes == null
                    || outcomes.isFullMatch() == custom || !builder) {
                // 带出容器中的实际名称，方便检查改动是否导致重复注册或报告键发生变化。
                throw new AssertionError("custom=" + custom + ", beans=" + String.join(",", names)
                        + ", condition=" + outcomes + ", builder=" + builder);
            }
            // 打印用于口述的三项证据，避免依赖日志格式或对象地址。
            System.out.println(names[0] + " | default=" + outcomes.isFullMatch() + " | builder=" + builder);
        }
    }

    /** 先查真实的 imports 清单，再隔离这个候选做对照。缺少清单时显式失败。 */
    public static void main(String[] args) {
        // 单独验证 Boot 自带资源，防止把显式导入的成功误当成按清单发现的证据。
        var candidates = ImportCandidates.load(AutoConfiguration.class, AutoConfiguration.class.getClassLoader());
        if (!candidates.getCandidates().contains(JacksonAutoConfiguration.class.getName())) {
            // 候选不存在时应先查依赖和打包产物，不继续测试后面的条件。
            throw new AssertionError("JacksonAutoConfiguration missing from imports");
        }
        // 先跑基线，再只添加同类型、不同名的用户 Bean。
        compare(false);
        compare(true);
    }
}
