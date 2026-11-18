package com.example.bookingsystem.ai;

import static org.springframework.http.HttpStatus.*;

import com.example.bookingsystem.dto.AccountDto;
import com.example.bookingsystem.service.BookingService;
import com.example.bookingsystem.service.SlotService;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
public class AssistantActions {
    public record Pending(
            UUID id,
            String type,
            long targetId,
            long serviceId,
            String summary,
            OffsetDateTime expiresAt) {}

    public record Result(String status, String message, Long appointmentId, Pending pending) {}

    private final JdbcTemplate jdbc;
    private final BookingService bookings;
    private final SlotService slots;

    public AssistantActions(JdbcTemplate jdbc, BookingService bookings, SlotService slots) {
        this.jdbc = jdbc;
        this.bookings = bookings;
        this.slots = slots;
    }

    public void customer(AccountDto actor) {
        if (actor == null) throw new ResponseStatusException(UNAUTHORIZED, "Please sign in.");
        if (!"CUSTOMER".equals(actor.role())
                || !Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                "SELECT EXISTS(SELECT 1 FROM users WHERE id=? AND role='CUSTOMER')",
                                Boolean.class,
                                actor.id()))) {
            throw new ResponseStatusException(
                    FORBIDDEN, "Only student accounts can book or cancel appointments.");
        }
    }

    @Transactional
    public Result proposeBook(AccountDto actor, UUID conversation, long slotId) {
        customer(actor);
        var slot = slots.available(slotId);
        String summary =
                slot.serviceName()
                        + " with "
                        + slot.providerName()
                        + " on "
                        + time(slot.startsAt())
                        + ", $"
                        + slot.price()
                        + " for 60 minutes.";
        return proposal(actor, conversation, "BOOK", slotId, slot.serviceId(), summary);
    }

    @Transactional
    public Result proposeCancel(AccountDto actor, UUID conversation, long appointmentId) {
        customer(actor);
        var appointment =
                bookings.appointments(actor.id(), false).stream()
                        .filter(a -> a.id() == appointmentId)
                        .findFirst()
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                                NOT_FOUND, "Your appointment was not found."));
        if (!"BOOKED".equals(appointment.status())
                || !appointment.startsAt().isAfter(OffsetDateTime.now())) {
            throw new ResponseStatusException(
                    CONFLICT, "Only future booked appointments can be cancelled.");
        }
        return proposal(
                actor,
                conversation,
                "CANCEL",
                appointmentId,
                0,
                "Cancel appointment "
                        + appointmentId
                        + ": "
                        + appointment.serviceName()
                        + " with "
                        + appointment.providerName()
                        + " on "
                        + time(appointment.startsAt())
                        + ".");
    }

    private Result proposal(
            AccountDto actor,
            UUID conversation,
            String type,
            long target,
            long service,
            String summary) {
        owns(actor, conversation);
        jdbc.update(
                "UPDATE ai_pending_actions SET consumed_at=CURRENT_TIMESTAMP WHERE"
                    + " conversation_id=? AND consumed_at IS NULL",
                conversation);
        UUID id = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO"
                    + " ai_pending_actions(id,conversation_id,user_id,type,target_id,service_id,summary)"
                    + " VALUES(?,?,?,?,?,?,?)",
                id,
                conversation,
                actor.id(),
                type,
                target,
                service,
                summary);
        return new Result(
                "CONFIRMATION_REQUIRED",
                "Review this summary and use the confirmation button. Nothing has changed yet.",
                null,
                pending(actor, conversation).orElseThrow());
    }

    public Optional<Pending> pending(AccountDto actor, UUID conversation) {
        owns(actor, conversation);
        return jdbc
                .query(
                        """
                        SELECT id,type,target_id,service_id,summary,expires_at FROM ai_pending_actions
                        WHERE conversation_id=? AND user_id=? AND consumed_at IS NULL AND expires_at>CURRENT_TIMESTAMP
                        """,
                        (r, n) ->
                                new Pending(
                                        r.getObject(1, UUID.class),
                                        r.getString(2),
                                        r.getLong(3),
                                        r.getLong(4),
                                        r.getString(5),
                                        r.getObject(6, OffsetDateTime.class)),
                        conversation,
                        actor.id())
                .stream()
                .findFirst();
    }

    @Transactional
    public Result confirmBook(AccountDto actor, UUID conversation, UUID confirmation, long target) {
        Pending action = confirmed(actor, conversation, confirmation, "BOOK", target);
        long id = bookings.book(actor.id(), action.targetId(), action.serviceId());
        consume(action.id());
        return new Result(
                "BOOKED",
                "Appointment " + id + " confirmed. You can view it in My appointments.",
                id,
                null);
    }

    @Transactional
    public Result confirmCancel(
            AccountDto actor, UUID conversation, UUID confirmation, long target) {
        Pending action = confirmed(actor, conversation, confirmation, "CANCEL", target);
        bookings.cancel(actor.id(), action.targetId());
        consume(action.id());
        return new Result(
                "CANCELLED",
                "Appointment " + action.targetId() + " cancelled. Your history has been preserved.",
                action.targetId(),
                null);
    }

    private Pending confirmed(
            AccountDto actor, UUID conversation, UUID id, String type, long target) {
        customer(actor);
        owns(actor, conversation);
        var rows =
                jdbc.query(
                        """
                        SELECT id,type,target_id,service_id,summary,expires_at FROM ai_pending_actions
                        WHERE id=? AND user_id=? AND conversation_id=? AND consumed_at IS NULL AND expires_at>CURRENT_TIMESTAMP FOR UPDATE
                        """,
                        (r, n) ->
                                new Pending(
                                        r.getObject(1, UUID.class),
                                        r.getString(2),
                                        r.getLong(3),
                                        r.getLong(4),
                                        r.getString(5),
                                        r.getObject(6, OffsetDateTime.class)),
                        id,
                        actor.id(),
                        conversation);
        if (rows.isEmpty())
            throw new ResponseStatusException(
                    CONFLICT,
                    "This confirmation has expired or was already used. Please request a new one.");
        Pending action = rows.getFirst();
        if (!type.equals(action.type()) || target != action.targetId())
            throw new ResponseStatusException(
                    CONFLICT, "The confirmation does not match this action.");
        return action;
    }

    public void dismiss(AccountDto actor, UUID conversation, UUID id) {
        owns(actor, conversation);
        jdbc.update(
                "UPDATE ai_pending_actions SET consumed_at=CURRENT_TIMESTAMP WHERE id=? AND"
                    + " user_id=? AND conversation_id=? AND consumed_at IS NULL",
                id,
                actor.id(),
                conversation);
    }

    private void consume(UUID id) {
        jdbc.update("UPDATE ai_pending_actions SET consumed_at=CURRENT_TIMESTAMP WHERE id=?", id);
    }

    private void owns(AccountDto actor, UUID conversation) {
        if (!Boolean.TRUE.equals(
                jdbc.queryForObject(
                        "SELECT EXISTS(SELECT 1 FROM ai_conversations WHERE id=? AND user_id=?)",
                        Boolean.class,
                        conversation,
                        actor.id())))
            throw new ResponseStatusException(
                    FORBIDDEN, "This conversation belongs to another account.");
    }

    public static String time(OffsetDateTime time) {
        return time.atZoneSameInstant(ZoneId.of("America/Los_Angeles"))
                .format(
                        DateTimeFormatter.ofPattern(
                                "EEE, MMM d, uuuu 'at' h:mm a 'Pacific Time'", Locale.US));
    }
}
