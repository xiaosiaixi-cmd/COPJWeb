package com.example.demo;

import jakarta.annotation.PostConstruct;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Repository
public class MySqlChatMemoryRepository implements ChatMemoryRepository {

    private final JdbcTemplate jdbcTemplate;

    public MySqlChatMemoryRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @PostConstruct
    public void initMemoryTable() {
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS chat_memory (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    conversation_id VARCHAR(64) NOT NULL,
                    role VARCHAR(16) NOT NULL,
                    content TEXT NOT NULL,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                    INDEX idx_conversation_id (conversation_id)
                )
                """);
    }

    @Override
    public List<String> findConversationIds() {
        return jdbcTemplate.queryForList(
                "SELECT DISTINCT conversation_id FROM chat_memory",
                String.class
        );
    }

    @Override
    public List<Message> findByConversationId(String conversationId) {
        return jdbcTemplate.query(
                "SELECT role, content FROM chat_memory WHERE conversation_id = ? ORDER BY id ASC",
                (rs, rowNum) -> {
                    String role = rs.getString("role");
                    String content = rs.getString("content");
                    if ("ASSISTANT".equalsIgnoreCase(role)) {
                        return new AssistantMessage(content);
                    }
                    if ("SYSTEM".equalsIgnoreCase(role)) {
                        return new SystemMessage(content);
                    }
                    return new UserMessage(content);
                },
                conversationId
        );
    }

    @Override
    @Transactional
    public void saveAll(String conversationId, List<Message> messages) {
        jdbcTemplate.update("DELETE FROM chat_memory WHERE conversation_id = ?", conversationId);
        if (messages == null || messages.isEmpty()) {
            return;
        }
        for (Message msg : messages) {
            if (msg == null || msg.getText() == null || msg.getText().isBlank()) {
                continue;
            }
            jdbcTemplate.update(
                    "INSERT INTO chat_memory (conversation_id, role, content) VALUES (?, ?, ?)",
                    conversationId,
                    msg.getMessageType().name(),
                    msg.getText()
            );
        }
    }

    @Override
    public void deleteByConversationId(String conversationId) {
        jdbcTemplate.update("DELETE FROM chat_memory WHERE conversation_id = ?", conversationId);
    }
}