package com.example.bookingsystem.controller;

import com.example.bookingsystem.ai.*;
import com.example.bookingsystem.dto.AccountDto;

import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

@RestController
public class AssistantController {
    private final AssistantService assistant;
    private final ReminderAgent reminders;
    private final ReminderRepository reminderRepository;
    private final AiModels models;
    private final AiSettings settings;

    public AssistantController(
            AssistantService assistant,
            ReminderAgent reminders,
            ReminderRepository reminderRepository,
            AiModels models,
            AiSettings settings) {
        this.assistant = assistant;
        this.reminders = reminders;
        this.reminderRepository = reminderRepository;
        this.models = models;
        this.settings = settings;
    }

    public record Chat(@NotBlank @Size(max = 1000) String message) {}

    private AccountDto actor(HttpSession session) {
        if (!(session.getAttribute("user") instanceof AccountDto account)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Please sign in.");
        }
        return account;
    }

    @GetMapping("/api/assistant/conversation")
    public AssistantService.View conversation(HttpSession session) {
        return assistant.view(actor(session));
    }

    @PostMapping("/api/assistant/chat")
    public AssistantService.View chat(@Valid @RequestBody Chat body, HttpSession session) {
        return assistant.chat(actor(session), body.message());
    }

    @PostMapping("/api/assistant/actions/{id}/confirm")
    public AssistantService.View confirm(@PathVariable UUID id, HttpSession session) {
        return assistant.confirm(actor(session), id);
    }

    @DeleteMapping("/api/assistant/actions/{id}")
    public AssistantService.View dismiss(@PathVariable UUID id, HttpSession session) {
        return assistant.dismiss(actor(session), id);
    }

    @DeleteMapping("/api/assistant/conversation")
    public AssistantService.View clear(HttpSession session) {
        return assistant.clear(actor(session));
    }

    @PostMapping("/api/provider/reminders/run")
    public ReminderAgent.Result run(HttpSession session) {
        return reminders.run(actor(session).id());
    }

    @GetMapping("/api/provider/reminders")
    public Map<String, Object> reminders(HttpSession session) {
        return Map.of(
                "available",
                models.available(),
                "scheduled",
                settings.remindersEnabled(),
                "windowHours",
                settings.reminderWindowHours(),
                "reminders",
                reminderRepository.receipts(actor(session).id()));
    }
}
