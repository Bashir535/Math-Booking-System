package com.example.bookingsystem.ai;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.*;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

class AiModelTests {
    AiSettings settings() {
        return new AiSettings(
                true,
                "gemini-3.5-flash-lite",
                "gemini-3.5-flash-lite",
                "gemini-embedding-001",
                100,
                6,
                false,
                300000,
                24);
    }

    @Test
    void paidModelsAndUnboundedLimitsAreRejected() {
        assertThatThrownBy(
                        () ->
                                new AiSettings(
                                        true,
                                        "gemini-4-carbon",
                                        "gemini-3.5-flash-lite",
                                        "gemini-embedding-001",
                                        100,
                                        6,
                                        false,
                                        300000,
                                        24))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                new AiSettings(
                                        true,
                                        "gemini-3.5-flash-lite",
                                        "gemini-3.5-flash-lite",
                                        "gemini-embedding-001",
                                        10000,
                                        6,
                                        false,
                                        300000,
                                        24))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void chatClientExecutesMultipleToolStepsWithTrustedContext() {
        ChatModel model = mock(ChatModel.class);
        when(model.getDefaultOptions()).thenReturn(ChatOptions.builder().build());
        when(model.call(any(Prompt.class)))
                .thenReturn(
                        call("lookup"), call("prepare"), text("Please confirm using the button."));
        AiBudget budget = mock(AiBudget.class);
        var gateway = new GeminiAiModels(settings(), budget, ChatClient.create(model), null);
        var tools = new DemoTools();
        var result =
                gateway.chat(
                        "Use tools safely.",
                        List.of(new UserMessage("Find a session and book it.")),
                        tools,
                        new ToolContext(Map.of("actor", "trusted actor")));
        assertThat(result.text()).contains("confirm");
        assertThat(result.toolContext()).contains("lookup", "prepare", "CONFIRMATION_REQUIRED");
        assertThat(tools.invocations).containsExactly("lookup", "prepare");
        var prompts = org.mockito.ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(3)).call(prompts.capture());
        assertThat(
                        ((org.springframework.ai.google.genai.GoogleGenAiChatOptions)
                                        prompts.getValue().getOptions())
                                .getIncludeThoughts())
                .isFalse();
        verify(budget, times(3)).reserve();
    }

    @Test
    void toolLoopHasHardLimit() {
        ChatModel model = mock(ChatModel.class);
        when(model.getDefaultOptions()).thenReturn(ChatOptions.builder().build());
        when(model.call(any(Prompt.class))).thenReturn(call("lookup"));
        AiBudget budget = mock(AiBudget.class);
        var gateway = new GeminiAiModels(settings(), budget, ChatClient.create(model), null);
        var tools = new DemoTools();
        assertThatThrownBy(
                        () ->
                                gateway.chat(
                                        "Use tools.",
                                        List.of(new UserMessage("Keep going")),
                                        tools,
                                        new ToolContext(Map.of("actor", "trusted actor"))))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("too many steps");
        assertThat(tools.invocations).hasSize(3);
        verify(budget, times(4)).reserve();
    }

    @Test
    void missingKeyDisablesAiWithoutNetworkCalls() {
        AiBudget budget = mock(AiBudget.class);
        var gateway = new GeminiAiModels(settings(), budget, "");
        assertThat(gateway.available()).isFalse();
        assertThatThrownBy(() -> gateway.reminder("Appointment facts"))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(budget);
    }

    ChatResponse call(String name) {
        return new ChatResponse(
                List.of(
                        new Generation(
                                AssistantMessage.builder()
                                        .content("")
                                        .toolCalls(
                                                List.of(
                                                        new AssistantMessage.ToolCall(
                                                                UUID.randomUUID().toString(),
                                                                "function",
                                                                name,
                                                                "{}")))
                                        .build())));
    }

    ChatResponse text(String value) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(value))));
    }

    public static class DemoTools {
        final List<String> invocations = new ArrayList<>();

        @Tool(description = "Look up a session")
        public String lookup(ToolContext context) {
            assertThat(context.getContext().get("actor")).isEqualTo("trusted actor");
            invocations.add("lookup");
            return "slot 1 is available";
        }

        @Tool(description = "Prepare the booking")
        public String prepare(ToolContext context) {
            invocations.add("prepare");
            return "CONFIRMATION_REQUIRED";
        }
    }
}
