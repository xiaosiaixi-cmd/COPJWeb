package com.example.demo;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.SimpleLoggerAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;

@RestController
public class SpringAiController {

    private final ChatClient chatClient;
    private final OrderTools orderTools;
    private final ChatMemory chatMemory;

    public SpringAiController(ChatClient.Builder builder, OrderTools orderTools,MySqlChatMemoryRepository memoryRepository) {
        this.orderTools = orderTools;
        this.chatMemory = MessageWindowChatMemory.builder()
                .chatMemoryRepository(memoryRepository)
                .maxMessages(10)
                .build();

        this.chatClient = builder
                .defaultSystem("你是电商售后助手，全程使用中文，调用工具前不要输出任何过渡语。涉及订单和售后规则必须调用工具，严禁编造。")
                .defaultAdvisors(
                        new AgentGuardrailAdvisor(),
                        MessageChatMemoryAdvisor.builder(chatMemory).build(),
                        new SimpleLoggerAdvisor()
                )
                .build();
    }

    @GetMapping(value = "/spring-ai/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(
            @RequestParam(defaultValue = "s1") String sessionId,
            @RequestParam String msg) {

        SseEmitter emitter = new SseEmitter(120_000L);

        chatClient.prompt()
                .user(msg)
                .tools(orderTools)
                .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, sessionId))
                .stream()
                .content()
                .subscribe(
                        chunk -> {
                            try {
                                emitter.send(SseEmitter.event().name("token").data(Map.of("text", chunk)));
                            } catch (Exception e) {
                                emitter.completeWithError(e);
                            }
                        },
                        err -> {
                            try {
                                emitter.send(SseEmitter.event().name("token").data(Map.of("text", "\n[出错: " + err.getMessage() + "]")));
                                emitter.send(SseEmitter.event().name("done").data("error"));
                            } catch (Exception ignored) {
                            }
                            emitter.completeWithError(err);
                        },
                        () -> {
                            try {
                                emitter.send(SseEmitter.event().name("done").data("ok"));
                            } catch (Exception ignored) {
                            }
                            emitter.complete();
                        }
                );

        return emitter;
    }

    @GetMapping("/spring-ai/reset")
    public String reset(@RequestParam(defaultValue = "s1") String sessionId) {
        chatMemory.clear(sessionId);
        return "Spring AI 会话记忆已清空";
    }
}