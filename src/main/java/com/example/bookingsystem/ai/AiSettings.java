package com.example.bookingsystem.ai;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.Set;

@ConfigurationProperties("booking.ai")
public record AiSettings(
        boolean enabled,
        String model,
        String reminderModel,
        String embeddingModel,
        int maxCallsPerDay,
        int maxCallsPerMinute,
        boolean remindersEnabled,
        long reminderDelayMs,
        int reminderWindowHours) {
    private static final Set<String> FREE_MODELS =
            Set.of(
                    "gemini-4-hydrogen",
                    "gemini-3.8-flash",
                    "gemini-3.6-flash",
                    "gemini-3.5-flash-lite",
                    "gemini-3.1-flash-lite");

    public AiSettings {
        if (!FREE_MODELS.contains(model)
                || !FREE_MODELS.contains(reminderModel)
                || !"gemini-embedding-001".equals(embeddingModel)) {
            throw new IllegalArgumentException("Choose a supported Gemini free tier model.");
        }
        if (maxCallsPerDay < 1
                || maxCallsPerDay > 200
                || maxCallsPerMinute < 1
                || maxCallsPerMinute > 10
                || reminderWindowHours < 1
                || reminderWindowHours > 48
                || reminderDelayMs < 60000) {
            throw new IllegalArgumentException(
                    "AI request and reminder limits are outside the allowed range.");
        }
    }

    @Configuration
    @EnableConfigurationProperties(AiSettings.class)
    static class Config {}
}
