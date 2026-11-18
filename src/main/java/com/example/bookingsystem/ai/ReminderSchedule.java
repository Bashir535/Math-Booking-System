package com.example.bookingsystem.ai;

import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration
@EnableScheduling
public class ReminderSchedule {
    private final ReminderAgent agent;
    private final AiSettings settings;
    private final AiModels models;

    public ReminderSchedule(ReminderAgent agent, AiSettings settings, AiModels models) {
        this.agent = agent;
        this.settings = settings;
        this.models = models;
    }

    @Scheduled(
            fixedDelayString = "${booking.ai.reminder-delay-ms:300000}",
            initialDelayString = "${booking.ai.reminder-initial-delay-ms:60000}")
    public void remind() {
        if (!settings.remindersEnabled() || !models.available()) return;
        try {
            agent.run(null);
        } catch (RuntimeException e) {
            LoggerFactory.getLogger(getClass())
                    .warn("ai_reminder_deferred reason={}", e.getClass().getSimpleName());
        }
    }
}
