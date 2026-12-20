package com.example.demo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

@RestController
public class AgentController {

    private final String apiKey;
    private final ObjectMapper objectMapper;
    private final PolicyRagService policyRagService;
    private final HttpClient httpClient = HttpClient.newHttpClient();

    private final Map<String, SessionMemory> memoryStore = new ConcurrentHashMap<>();
    private final Map<String, String> orderDb = new ConcurrentHashMap<>(Map.of(
            "1001", "机械键盘 | 已发货 | 顺丰单号 SF123456789",
            "1002", "人体工学椅 | 未发货 | 仓库打包中"
    ));

    private static class SessionMemory {
        final List<Object> messages = new ArrayList<>();
    }

    private static class ToolSlot {
        final StringBuilder id = new StringBuilder();
        final StringBuilder name = new StringBuilder();
        final StringBuilder arguments = new StringBuilder();
    }

    public AgentController(
            @Value("${deepseek.api-key}") String apiKey,
            ObjectMapper objectMapper,
            PolicyRagService policyRagService) {
        this.apiKey = apiKey;
        this.objectMapper = objectMapper;
        this.policyRagService = policyRagService;
    }

    @GetMapping(value = "/agent/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamAgent(
            @RequestParam(defaultValue = "u1") String sessionId,
            @RequestParam String msg) {

        SseEmitter emitter = new SseEmitter(120_000L);

        CompletableFuture.runAsync(() -> {
            try {
                runStreamLoop(sessionId, msg, emitter);
            } catch (Exception e) {
                try {
                    emitter.send(SseEmitter.event().name("token").data(Map.of("text", "\n[出错了: " + e.getMessage() + "]")));
                    emitter.send(SseEmitter.event().name("done").data("error"));
                } catch (Exception ignored) {
                }
                emitter.completeWithError(e);
            }
        });

        return emitter;
    }

    private void runStreamLoop(String sessionId, String msg, SseEmitter emitter) throws Exception {
        SessionMemory session = memoryStore.computeIfAbsent(sessionId, k -> {
            SessionMemory sm = new SessionMemory();
            sm.messages.add(Map.of("role", "system", "content",
                    "你是电商售后助手。查订单调 queryOrder，取消订单调 cancelOrder，涉及退换货政策、运费、退款时效等规则必须调 searchPolicy 检索知识库，严禁编造。"));
            return sm;
        });

        List<Object> messages = session.messages;
        messages.add(Map.of("role", "user", "content", msg));
        List<Object> tools = buildTools();

        for (int step = 1; step <= 5; step++) {
            Map<String, Object> body = Map.of(
                    "model", "deepseek-chat",
                    "messages", messages,
                    "tools", tools,
                    "stream", true
            );

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.deepseek.com/chat/completions"))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();

            var response = httpClient.send(request, HttpResponse.BodyHandlers.ofLines());

            StringBuilder fullContent = new StringBuilder();
            Map<Integer, ToolSlot> toolAcc = new TreeMap<>();

            try (Stream<String> lines = response.body()) {
                for (String line : (Iterable<String>) lines::iterator) {
                    if (!line.startsWith("data: ")) continue;
                    String data = line.substring(6).trim();
                    if ("[DONE]".equals(data)) break;

                    JsonNode delta = objectMapper.readTree(data).path("choices").path(0).path("delta");

                    JsonNode contentNode = delta.path("content");
                    if (!contentNode.isMissingNode() && !contentNode.isNull()) {
                        String text = contentNode.asText();
                        if (!text.isEmpty()) {
                            fullContent.append(text);
                            emitter.send(SseEmitter.event().name("token").data(Map.of("text", text)));
                        }
                    }

                    JsonNode tcNodes = delta.path("tool_calls");
                    if (tcNodes.isArray()) {
                        for (JsonNode tc : tcNodes) {
                            int idx = tc.path("index").asInt(0);
                            ToolSlot slot = toolAcc.computeIfAbsent(idx, k -> new ToolSlot());
                            if (tc.hasNonNull("id")) slot.id.append(tc.get("id").asText());
                            JsonNode fn = tc.path("function");
                            if (fn.hasNonNull("name")) slot.name.append(fn.get("name").asText());
                            if (fn.hasNonNull("arguments")) slot.arguments.append(fn.get("arguments").asText());
                        }
                    }
                }
            }

            if (toolAcc.isEmpty()) {
                messages.add(Map.of("role", "assistant", "content", fullContent.toString()));
                emitter.send(SseEmitter.event().name("done").data("ok"));
                emitter.complete();
                return;
            }

            List<Object> assistantToolCalls = new ArrayList<>();
            for (ToolSlot slot : toolAcc.values()) {
                assistantToolCalls.add(Map.of(
                        "id", slot.id.toString(),
                        "type", "function",
                        "function", Map.of(
                                "name", slot.name.toString(),
                                "arguments", slot.arguments.toString()
                        )
                ));
            }
            messages.add(Map.of("role", "assistant", "content", "", "tool_calls", assistantToolCalls));

            for (ToolSlot slot : toolAcc.values()) {
                String toolId = slot.id.toString();
                String funcName = slot.name.toString();
                String argsStr = slot.arguments.toString();
                JsonNode args = objectMapper.readTree(argsStr);

                emitter.send(SseEmitter.event().name("status").data("🔧 正在调用工具: " + funcName + " " + argsStr));

                String toolResult = switch (funcName) {
                    case "queryOrder" -> queryOrder(args.path("orderId").asText());
                    case "cancelOrder" -> cancelOrder(args.path("orderId").asText());
                    case "searchPolicy" -> policyRagService.search(args.path("query").asText(), 2);
                    default -> "未知工具: " + funcName;
                };

                messages.add(Map.of("role", "tool", "tool_call_id", toolId, "content", toolResult));
            }
        }

        emitter.send(SseEmitter.event().name("done").data("ok"));
        emitter.complete();
    }

    @GetMapping("/agent/reset")
    public String reset(@RequestParam(defaultValue = "u1") String sessionId) {
        memoryStore.remove(sessionId);
        return "会话记忆已清空";
    }

    private List<Object> buildTools() {
        return List.of(
                Map.of("type", "function", "function", Map.of(
                        "name", "queryOrder",
                        "description", "根据订单号查询订单商品、发货状态和物流信息",
                        "parameters", Map.of(
                                "type", "object",
                                "properties", Map.of("orderId", Map.of("type", "string", "description", "订单编号，如 1001")),
                                "required", List.of("orderId")
                        )
                )),
                Map.of("type", "function", "function", Map.of(
                        "name", "cancelOrder",
                        "description", "取消指定订单，仅未发货的订单可以取消",
                        "parameters", Map.of(
                                "type", "object",
                                "properties", Map.of("orderId", Map.of("type", "string", "description", "要取消的订单编号，如 1002")),
                                "required", List.of("orderId")
                        )
                )),
                Map.of("type", "function", "function", Map.of(
                        "name", "searchPolicy",
                        "description", "检索平台售后规则知识库（退换货政策、拆封规定、运费承担、退款到账时效等）",
                        "parameters", Map.of(
                                "type", "object",
                                "properties", Map.of("query", Map.of("type", "string", "description", "检索关键词，如：机械键盘 拆封 退货")),
                                "required", List.of("query")
                        )
                ))
        );
    }

    private String queryOrder(String orderId) {
        return orderDb.getOrDefault(orderId, "未查到订单 " + orderId);
    }

    private String cancelOrder(String orderId) {
        String info = orderDb.get(orderId);
        if (info == null) return "取消失败：订单 " + orderId + " 不存在。";
        if (info.contains("已发货")) return "取消失败：订单 " + orderId + " 已经发货，无法直接取消。";
        if (info.contains("已取消")) return "订单 " + orderId + " 已经是取消状态，无需重复操作。";
        orderDb.put(orderId, info.replace("未发货 | 仓库打包中", "已取消 | 退款处理中"));
        return "取消成功：订单 " + orderId + " 状态已更新为【已取消】，退款将原路返回。";
    }
}