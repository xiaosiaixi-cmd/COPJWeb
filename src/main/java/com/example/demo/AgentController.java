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

@RestController
public class AgentController {

    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public AgentController(@Value("${deepseek.api-key}") String apiKey, ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.restClient = RestClient.builder()
                .baseUrl("https://api.deepseek.com")
                .defaultHeader("Authorization", "Bearer " + apiKey)
                .build();
    }

    @GetMapping("/agent")
    public String runAgent(@RequestParam(defaultValue = "帮我查一下1001号订单发货了吗") String msg) throws Exception {
        List<Object> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", "你是一个电商售后助手。涉及具体订单状态时必须调用工具查询，绝不能编造。"));
        messages.add(Map.of("role", "user", "content", msg));

        var tools = List.of(
                Map.of(
                        "type", "function",
                        "function", Map.of(
                                "name", "queryOrder",
                                "description", "根据订单号查询订单的发货状态和物流单号",
                                "parameters", Map.of(
                                        "type", "object",
                                        "properties", Map.of(
                                                "orderId", Map.of("type", "string", "description", "订单编号，例如 1001")
                                        ),
                                        "required", List.of("orderId")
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
                System.out.println("✅ [第 " + step + " 轮] Agent 得出最终回复");
                return assistantMsg.path("content").asText();
            }

            messages.add(assistantMsg);

            for (JsonNode toolCall : toolCalls) {
                String toolCallId = toolCall.path("id").asText();
                String funcName = toolCall.path("function").path("name").asText();
                String argsJson = toolCall.path("function").path("arguments").asText();

                System.out.println("🔧 [第 " + step + " 轮] Agent 决定调用工具: " + funcName + "，参数: " + argsJson);

                String toolResult = "未知工具";
                if ("queryOrder".equals(funcName)) {
                    String orderId = objectMapper.readTree(argsJson).path("orderId").asText();
                    toolResult = queryOrder(orderId);
                }

                System.out.println("📦 [本地 Java 执行结果] " + toolResult);

                messages.add(Map.of(
                        "role", "tool",
                        "tool_call_id", toolCallId,
                        "content", toolResult
                ));
            }
        }

        return "任务过于复杂，超出最大执行步数。";
    }

    private String queryOrder(String orderId) {
        return switch (orderId) {
            case "1001" -> "订单1001：机械键盘，已发货，顺丰单号 SF123456789，预计明天送达。";
            case "1002" -> "订单1002：人体工学椅，未发货，仓库正在打包中，支持随时免费取消。";
            default -> "未查到订单号 " + orderId + " 的记录，请让用户核对订单号。";
        };
    }
}