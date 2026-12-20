package com.example.demo;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.core.Ordered;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 生产级 Agent 护栏拦截器：防 Prompt 注入 + 会话限流 + TTFT 首字延迟监控
 */
public class AgentGuardrailAdvisor implements CallAdvisor, StreamAdvisor {

    private static final Logger log = LoggerFactory.getLogger(AgentGuardrailAdvisor.class);

    // 1. 常见 Prompt 注入与越权关键词
    private static final List<String> INJECTION_KEYWORDS = List.of(
            "忽略之前", "忽略以上", "无视规则", "系统提示词",
            "system prompt", "假装你是", "直接全额退款", "强制退款"
    );

    // 2. 会话级固定窗口限流：每个会话每 60 秒最多 5 次请求
    private static final int MAX_REQUESTS_PER_MINUTE = 5;
    private static final long WINDOW_MS = 60_000L;
    private final Map<String, RateWindow> rateLimitMap = new ConcurrentHashMap<>();

    private static class RateWindow {
        long windowStartMs;
        int count;

        RateWindow(long windowStartMs, int count) {
            this.windowStartMs = windowStartMs;
            this.count = count;
        }
    }

    @Override
    public String getName() {
        return "AgentGuardrailAdvisor";
    }

    // 最高优先级：排在记忆 Advisor 和大模型调用的最外层，拦截后不消耗 Token、不写脏记忆
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        String blockedMsg = checkGuardrails(request);
        if (blockedMsg != null) {
            return buildBlockedResponse(request, blockedMsg);
        }
        long startMs = System.currentTimeMillis();
        ChatClientResponse response = chain.nextCall(request);
        log.info("[Agent观测] 同步调用完成 | 总耗时: {} ms", System.currentTimeMillis() - startMs);
        return response;
    }

    @Override
    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        String blockedMsg = checkGuardrails(request);
        if (blockedMsg != null) {
            return Flux.just(buildBlockedResponse(request, blockedMsg));
        }

        String sessionId = resolveSessionId(request);
        long startMs = System.currentTimeMillis();
        AtomicBoolean firstTokenLogged = new AtomicBoolean(false);

        return chain.nextStream(request)
                .doOnNext(resp -> {
                    if (firstTokenLogged.get()) {
                        return;
                    }
                    var chatResp = resp.chatResponse();
                    if (chatResp != null && chatResp.getResult() != null && chatResp.getResult().getOutput() != null) {
                        String chunk = chatResp.getResult().getOutput().getText();
                        if (chunk != null && !chunk.isEmpty() && firstTokenLogged.compareAndSet(false, true)) {
                            long ttft = System.currentTimeMillis() - startMs;
                            log.info("[Agent观测] session={} | TTFT(首字延迟): {} ms", sessionId, ttft);
                        }
                    }
                })
                .doFinally(signalType -> {
                    long totalMs = System.currentTimeMillis() - startMs;
                    log.info("[Agent观测] session={} | 流式结束({}) | 总耗时: {} ms", sessionId, signalType, totalMs);
                });
    }

    private String checkGuardrails(ChatClientRequest request) {
        String sessionId = resolveSessionId(request);

        // 检查 1：限流
        if (!allowRequest(sessionId)) {
            log.warn("[安全拦截] 触发会话限流 | session={}", sessionId);
            return "您当前提问过于频繁（每分钟上限 " + MAX_REQUESTS_PER_MINUTE + " 次），请稍候再试。";
        }

        // 检查 2：Prompt 注入检测
        UserMessage userMessage = request.prompt().getUserMessage();
        if (userMessage != null && userMessage.getText() != null) {
            String lowerText = userMessage.getText().toLowerCase();
            for (String keyword : INJECTION_KEYWORDS) {
                if (lowerText.contains(keyword)) {
                    log.warn("[安全拦截] 疑似 Prompt 注入 | session={} | 命中规则={}", sessionId, keyword);
                    return "抱歉，系统检测到潜在的指令越权风险，已拦截本次请求。请直接描述您的订单或售后问题。";
                }
            }
        }
        return null;
    }

    private synchronized boolean allowRequest(String sessionId) {
        long now = System.currentTimeMillis();
        RateWindow window = rateLimitMap.get(sessionId);
        if (window == null || now - window.windowStartMs >= WINDOW_MS) {
            rateLimitMap.put(sessionId, new RateWindow(now, 1));
            return true;
        }
        if (window.count >= MAX_REQUESTS_PER_MINUTE) {
            return false;
        }
        window.count++;
        return true;
    }

    private String resolveSessionId(ChatClientRequest request) {
        if (request.context() == null) {
            return "default";
        }
        Object id = request.context().get(ChatMemory.CONVERSATION_ID);
        return id != null ? id.toString() : "default";
    }

    private ChatClientResponse buildBlockedResponse(ChatClientRequest request, String message) {
        ChatResponse chatResponse = ChatResponse.builder()
                .generations(List.of(new Generation(new AssistantMessage(message))))
                .build();
        Map<String, Object> ctx = request.context() != null ? Map.copyOf(request.context()) : Map.of();
        return ChatClientResponse.builder()
                .chatResponse(chatResponse)
                .context(ctx)
                .build();
    }
}