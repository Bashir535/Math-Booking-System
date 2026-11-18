package com.example.bookingsystem.ai;

import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class ReminderAgent {
    public record Result(int queued, String message) {}

    private final ReminderRepository repository;
    private final AiModels models;
    private final AiSettings settings;

    public ReminderAgent(ReminderRepository repository, AiModels models, AiSettings settings) {
        this.repository = repository;
        this.models = models;
        this.settings = settings;
    }

    public Result run(Long tutorUser) {
        if (!models.available())
            throw AiBudget.unavailable("Reminders need the assistant to be configured first.");
        int queued = 0;
        for (int i = 0; i < 3; i++) {
            var next = repository.claim(tutorUser, settings.reminderWindowHours());
            if (next.isEmpty()) break;
            var job = next.get();
            try {
                String message =
                        models.reminder(
                                "Student: "
                                        + job.student()
                                        + "\nSubject: "
                                        + job.subject()
                                        + "\nTutor: "
                                        + job.tutor()
                                        + "\nSession time: "
                                        + AssistantActions.time(job.startsAt()));
                if (message == null || message.isBlank() || message.length() > 900)
                    throw AiBudget.unavailable("No usable reminder was generated.");
                if (repository.complete(job, GeminiAiModels.clean(message))) {
                    queued++;
                    LoggerFactory.getLogger(getClass())
                            .info("ai_reminder_queued appointmentId={}", job.appointmentId());
                }
            } catch (RuntimeException e) {
                repository.failed(job);
                if (queued == 0) throw e;
                return new Result(
                        queued,
                        "Some reminders were queued. The remaining work will be retried later.");
            }
        }
        return new Result(
                queued,
                queued == 0
                        ? "No new reminders are due within the next "
                                + settings.reminderWindowHours()
                                + " hours."
                        : queued
                                + " reminder"
                                + (queued == 1 ? " was" : "s were")
                                + " queued for mock delivery.");
    }
}
