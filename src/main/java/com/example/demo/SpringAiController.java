package com.example.demo;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.SimpleLoggerAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SpringAiController {

    private final ChatClient chatClient;
    private final OrderTools orderTools;

    public SpringAiController(ChatClient.Builder builder, OrderTools orderTools) {
        this.orderTools = orderTools;

        // 滑动窗口记忆：每个会话自动只保留最近 10 条消息，防止上下文超长烧钱
        ChatMemory chatMemory = MessageWindowChatMemory.builder()
                .maxMessages(10)
                .build();

        // 注册两条 Advisor 拦截器：1.自动加载/保存记忆  2.自动打印请求与回复日志
        this.chatClient = builder
                .defaultSystem("你是电商售后助手，全程使用中文。涉及订单和售后规则必须调用工具，严禁编造。")
                .defaultAdvisors(
                        MessageChatMemoryAdvisor.builder(chatMemory).build(),
                        new SimpleLoggerAdvisor()
                )
                .build();
    }

    @GetMapping("/spring-ai/chat")
    public String chat(
            @RequestParam(defaultValue = "s1") String sessionId,
            @RequestParam String msg) {

        return chatClient.prompt()
                .user(msg)
                .tools(orderTools)
                .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, sessionId))
                .call()
                .content();
    }
}git add .
        git commit -m "feat: 接入Spring AI滑动窗口记忆与日志Advisor"
        git push