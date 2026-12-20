package com.example.demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@RestController
public class AgentController {

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final PolicyRagService policyRagService;

    private final Map<String, List<Object>> memoryStore = new ConcurrentHashMap<>();

    private final Map<String, String> orderDb = new ConcurrentHashMap<>(Map.of(
            "1001", "机械键盘 | 已发货 | 顺丰单号 SF123456789",
            "1002", "人体工学椅 | 未发货 | 仓库打包中"
    ));

    public AgentController(
            @Value("${deepseek.api-key}") String apiKey,
            ObjectMapper objectMapper,
            PolicyRagService policyRagService) {
        this.objectMapper = objectMapper;
        this.policyRagService = policyRagService;
        this.restClient = RestClient.builder()
                .baseUrl("https://api.deepseek.com")
                .defaultHeader("Authorization", "Bearer " + apiKey)
                .build();
    }

    @GetMapping("/agent")
    public String runAgent(
            @RequestParam(defaultValue = "u1") String sessionId,
            @RequestParam String msg) throws Exception {

        List<Object> messages = memoryStore.computeIfAbsent(sessionId, k -> {
            List<Object> init = new ArrayList<>();
            init.add(Map.of("role", "system", "content",
                    "你是电商售后助手。查订单调 queryOrder，取消订单调 cancelOrder，涉及退换货政策、运费、退款时效等规则问题必须调 searchPolicy 检索知识库，严禁凭空编造。"));
            return init;
        });

        messages.add(Map.of("role", "user", "content", msg));

        var tools = List.of(
                Map.of(
                        "type", "function",
                        "function", Map.of(
                                "name", "queryOrder",
                                "description", "根据订单号查询订单商品、发货状态和物流信息",
                                "parameters", Map.of(
                                        "type", "object",
                                        "properties", Map.of(
                                                "orderId", Map.of("type", "string", "description", "订单编号，如 1001")
                                        ),
                                        "required", List.of("orderId")
                                )
                        )
                ),
                Map.of(
                        "type", "function",
                        "function", Map.of(
                                "name", "cancelOrder",
                                "description", "取消指定订单，仅未发货的订单可以取消",
                                "parameters", Map.of(
                                        "type", "object",
                                        "properties", Map.of(
                                                "orderId", Map.of("type", "string", "description", "要取消的订单编号，如 1002")
                                        ),
                                        "required", List.of("orderId")
                                )
                        )
                ),
                Map.of(
                        "type", "function",
                        "function", Map.of(
                                "name", "searchPolicy",
                                "description", "检索平台售后规则知识库（退换货政策、拆封规定、运费承担、退款到账时效等）",
                                "parameters", Map.of(
                                        "type", "object",
                                        "properties", Map.of(
                                                "query", Map.of("type", "string", "description", "检索关键词，例如：机械键盘 拆封 退货")
                                        ),
                                        "required", List.of("query")
                                )
                        )
                )
        );

        for (int step = 1; step <= 5; step++) {
            Map<String, Object> body = Map.of(
                    "model", "deepseek-chat",
                    "messages", messages,
                    "tools", tools
            );

            JsonNode response = restClient.post()
                    .uri("/chat/completions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class);

            JsonNode assistantMsg = response.path("choices").get(0).path("message");
            JsonNode toolCalls = assistantMsg.path("tool_calls");

            if (toolCalls.isMissingNode() || !toolCalls.isArray() || toolCalls.isEmpty()) {
                String answer = assistantMsg.path("content").asText();
                messages.add(Map.of("role", "assistant", "content", answer));
                System.out.println("✅ [会话 " + sessionId + " | 第 " + step + " 轮] 最终回复完成");
                return answer;
            }

            messages.add(assistantMsg);

            for (JsonNode toolCall : toolCalls) {
                String toolCallId = toolCall.path("id").asText();
                String funcName = toolCall.path("function").path("name").asText();
                JsonNode args = objectMapper.readTree(toolCall.path("function").path("arguments").asText());

                System.out.println("🔧 [会话 " + sessionId + " | 第 " + step + " 轮] 调用工具: " + funcName + " 参数: " + args);

                String toolResult = switch (funcName) {
                    case "queryOrder" -> queryOrder(args.path("orderId").asText());
                    case "cancelOrder" -> cancelOrder(args.path("orderId").asText());
                    case "searchPolicy" -> policyRagService.search(args.path("query").asText(), 2);
                    default -> "未知工具: " + funcName;
                };

                System.out.println("📦 [本地执行结果] " + toolResult);

                messages.add(Map.of(
                        "role", "tool",
                        "tool_call_id", toolCallId,
                        "content", toolResult
                ));
            }
        }

        return "任务过于复杂，超出最大执行步数。";
    }

    @GetMapping("/agent/reset")
    public String reset(@RequestParam(defaultValue = "u1") String sessionId) {
        memoryStore.remove(sessionId);
        return "会话 " + sessionId + " 记忆已清空";
    }

    private String queryOrder(String orderId) {
        return orderDb.getOrDefault(orderId, "未查到订单 " + orderId);
    }

    private String cancelOrder(String orderId) {
        String info = orderDb.get(orderId);
        if (info == null) {
            return "取消失败：订单 " + orderId + " 不存在。";
        }
        if (info.contains("已发货")) {
            return "取消失败：订单 " + orderId + " 已经发货，无法直接取消。";
        }
        if (info.contains("已取消")) {
            return "订单 " + orderId + " 已经是取消状态，无需重复操作。";
        }
        orderDb.put(orderId, info.replace("未发货 | 仓库打包中", "已取消 | 退款处理中"));
        return "取消成功：订单 " + orderId + " 状态已更新为【已取消】，退款将原路返回。";
    }
}