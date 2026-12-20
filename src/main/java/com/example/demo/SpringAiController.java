package com.example.demo;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SpringAiController {

    private final ChatClient chatClient;
    private final OrderTools orderTools;

    public SpringAiController(ChatClient.Builder builder, OrderTools orderTools) {
        this.chatClient = builder.build();
        this.orderTools = orderTools;
    }

    @GetMapping("/spring-ai/chat")
    public String chat(@RequestParam String msg) {
        return chatClient.prompt()
                .system("你是电商售后助手，全程使用中文。涉及订单和售后规则必须调用工具，严禁编造。")
                .user(msg)
                .tools(orderTools)
                .call()
                .content();
    }
}