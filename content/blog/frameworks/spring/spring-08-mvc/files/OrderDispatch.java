import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.ModelAndView;

/** 通过 MockMvc 验证同步请求在映射、参数解析和方法执行时失败，分别会留下哪些回调。 */
public final class OrderDispatch {
    /** 请求体只保留购买数量，便于区分 JSON 解析错误与合法整数超出库存两种情况。 */
    public record Purchase(int quantity) {}

    /** 库存冲突与参数非法使用不同的异常类型，避免把程序内部错误也映射成 409。 */
    public static class SoldOut extends RuntimeException {}

    /** 用请求属性记录步骤。控制器和拦截器即使被多次调用也不共享某一次请求的轨迹。 */
    @RestController
    public static class Orders {
        /** 只处理 JSON 订单。解析成功才进入方法，库存上限固定为两件，示例不写入数据库。 */
        @PostMapping(path = "/orders", consumes = "application/json", produces = "application/json")
        public Purchase place(@RequestBody Purchase order, HttpServletRequest request) {
            // 记录进入控制器的证据，与解析阶段的 400 对照。
            request.setAttribute("trace", request.getAttribute("trace") + " call");
            if (order.quantity() < 1) {
                // JSON 能解析但业务字段无效时，明确拒绝空数量和负数。
                throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
            if (order.quantity() > 2) {
                // 合法数量超过库存时交由统一异常处理器转换为业务错误码。
                throw new SoldOut();
            }
            // 正常返回的对象交给 MVC 通过消息转换器写为 JSON。
            return order;
        }
    }

    /** 只转换库存冲突，其余异常仍留给其他解析器处理。 */
    @RestControllerAdvice
    public static class Errors {
        /** 设置 HTTP 409 并返回固定错误码，避免把内部异常栈或原始请求体发给客户端。 */
        @ExceptionHandler(SoldOut.class)
        @ResponseStatus(HttpStatus.CONFLICT)
        public Map<String, String> conflict() {
            return Map.of("code", "SOLD_OUT");
        }
    }

    /** 观察同步分派中实际进入的拦截点，未匹配控制器的请求不会留下 trace 属性。 */
    public static class Trace implements HandlerInterceptor {
        /** 已经找到处理器，在解析参数之前写入起点并允许请求继续。 */
        @Override
        public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
            req.setAttribute("trace", "pre");
            return true;
        }

        /** 只有适配器正常返回才会走到这里，JSON 写出也包含在这次调用中。 */
        @Override
        public void postHandle(HttpServletRequest req, HttpServletResponse res, Object handler, ModelAndView view) {
            req.setAttribute("trace", req.getAttribute("trace") + " post");
        }

        /** 用最后的异常参数检验已处理异常是否还会在完成回调中出现。 */
        @Override
        public void afterCompletion(HttpServletRequest req, HttpServletResponse res, Object handler, Exception ex) {
            req.setAttribute("trace", req.getAttribute("trace") + " end(" + ex + ")");
        }
    }

    /** 发送一次模拟请求，同时核对状态、按请求保存的回调顺序和预期响应体，不匹配时保留现场。 */
    static void check(MockMvc mvc, String type, String accept, String body,
                      int status, String trace, String responseBody) throws Exception {
        // 同一 URL 只改变媒体类型或请求体，框架内部异常由 MockMvc 记录或向外抛出。
        MvcResult result = mvc.perform(MockMvcRequestBuilders.post("/orders")
                .contentType(type).accept(accept).content(body)).andReturn();
        var response = result.getResponse();
        Object seen = result.getRequest().getAttribute("trace");
        String actual = response.getContentAsString();
        // 成功和库存冲突两条路径有明确的 JSON 契约，其余路径只约束状态与回调。
        if (response.getStatus() != status || !java.util.Objects.equals(seen, trace)
                || (responseBody != null && !responseBody.equals(actual))) {
            throw new AssertionError("expected=" + status + " " + trace + ", actual="
                    + response.getStatus() + " " + seen + " body=" + actual, result.getResolvedException());
        }
        // 本例不输出请求数据，只显示便于比较的回调及最终响应状态。
        System.out.println(status + " " + seen);
    }

    /** 构造无需端口的 MVC 环境，依次检验成功、语法错误、业务拒绝和两种媒体类型不匹配。 */
    public static void main(String[] args) throws Exception {
        // 显式注册 Advice 与拦截器，避免把组件扫描或 Boot 自动配置带入实验。
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new Orders())
                .setControllerAdvice(new Errors()).addInterceptors(new Trace()).build();
        String json = MediaType.APPLICATION_JSON_VALUE;
        String one = "{\"quantity\":1}";
        // 路由和参数都通过，响应写出后还能观察到 postHandle。
        check(mvc, json, json, one, 200, "pre call post end(null)", one);
        // 残缺的 JSON 和空请求体均在进入方法前失败。
        check(mvc, json, json, "{", 400, "pre end(null)", null);
        check(mvc, json, json, "", 400, "pre end(null)", null);
        // 非正数量与超库存的数量都会进入方法，抛错后均跳过 postHandle。
        check(mvc, json, json, "{\"quantity\":0}", 400, "pre call end(null)", null);
        check(mvc, json, json, "{\"quantity\":3}", 409, "pre call end(null)", "{\"code\":\"SOLD_OUT\"}");
        // 显式声明的 consumes 和 produces 在映射阶段就会排除这两个请求。
        check(mvc, "text/plain", json, one, 415, null, null);
        check(mvc, json, "text/plain", one, 406, null, null);
    }
}
