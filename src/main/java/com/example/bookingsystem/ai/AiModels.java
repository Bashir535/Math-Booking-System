package com.example.bookingsystem.ai;

import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.embedding.EmbeddingModel;

import java.util.List;

public interface AiModels {
    record Reply(String text, String toolContext) {}

    boolean available();

    EmbeddingModel embeddings();

    Reply chat(String system, List<Message> messages, Object tools, ToolContext context);

    String reminder(String facts);
}
