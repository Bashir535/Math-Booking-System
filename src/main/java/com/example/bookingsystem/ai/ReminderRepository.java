package com.example.bookingsystem.ai;

import com.example.bookingsystem.notification.NotificationRepository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.*;

@Repository
public class ReminderRepository {
    public record Job(
            long appointmentId,
            String student,
            String subject,
            String tutor,
            OffsetDateTime startsAt,
            UUID token) {}

    private final JdbcTemplate jdbc;
    private final NotificationRepository notifications;

    public ReminderRepository(JdbcTemplate jdbc, NotificationRepository notifications) {
        this.jdbc = jdbc;
        this.notifications = notifications;
    }

    @Transactional
    public Optional<Job> claim(Long tutorUser, int hours) {
        var jobs =
                jdbc.query(
                        """
                        SELECT a.id,u.full_name,s.name,p.display_name,sl.starts_at
                        FROM appointments a JOIN users u ON u.id=a.customer_id JOIN services s ON s.id=a.service_id
                        JOIN availability_slots sl ON sl.id=a.slot_id JOIN providers p ON p.id=sl.provider_id
                        LEFT JOIN ai_reminder_jobs j ON j.appointment_id=a.id
                        WHERE a.status='BOOKED' AND sl.starts_at>CURRENT_TIMESTAMP
                        AND sl.starts_at<=CURRENT_TIMESTAMP + make_interval(hours => ?)
                        AND (?::bigint IS NULL OR p.user_id=?) AND (j.appointment_id IS NULL OR (j.completed_at IS NULL AND j.next_attempt_at<=CURRENT_TIMESTAMP))
                        AND NOT EXISTS(SELECT 1 FROM notification_outbox o WHERE o.appointment_id=a.id AND o.type='REMINDER')
                        ORDER BY sl.starts_at,a.id FOR UPDATE OF a SKIP LOCKED LIMIT 1
                        """,
                        (r, n) ->
                                new Job(
                                        r.getLong(1),
                                        r.getString(2),
                                        r.getString(3),
                                        r.getString(4),
                                        r.getObject(5, OffsetDateTime.class),
                                        UUID.randomUUID()),
                        hours,
                        tutorUser,
                        tutorUser);
        if (jobs.isEmpty()) return Optional.empty();
        var job = jobs.getFirst();
        jdbc.update(
                """
                INSERT INTO ai_reminder_jobs(appointment_id,claim_token,next_attempt_at) VALUES(?,?,CURRENT_TIMESTAMP+INTERVAL '3 minutes')
                ON CONFLICT(appointment_id) DO UPDATE SET claim_token=EXCLUDED.claim_token,
                    next_attempt_at=EXCLUDED.next_attempt_at,attempts=ai_reminder_jobs.attempts+1
                """,
                job.appointmentId(),
                job.token());
        return Optional.of(job);
    }

    @Transactional
    public boolean complete(Job job, String message) {
        var rows =
                jdbc.query(
                        """
                        SELECT a.id FROM appointments a JOIN availability_slots sl ON sl.id=a.slot_id
                        JOIN ai_reminder_jobs j ON j.appointment_id=a.id
                        WHERE a.id=? AND a.status='BOOKED' AND sl.starts_at>CURRENT_TIMESTAMP
                        AND j.claim_token=? AND j.completed_at IS NULL FOR UPDATE OF a
                        """,
                        (r, n) -> r.getLong(1),
                        job.appointmentId(),
                        job.token());
        if (rows.isEmpty()) return false;
        int queued = notifications.enqueueReminder(job.appointmentId(), message);
        jdbc.update(
                "UPDATE ai_reminder_jobs SET completed_at=CURRENT_TIMESTAMP WHERE appointment_id=?"
                    + " AND claim_token=?",
                job.appointmentId(),
                job.token());
        return queued == 1;
    }

    public void failed(Job job) {
        jdbc.update(
                "UPDATE ai_reminder_jobs SET next_attempt_at=CURRENT_TIMESTAMP+INTERVAL '15"
                    + " minutes' WHERE appointment_id=? AND claim_token=? AND completed_at IS NULL",
                job.appointmentId(),
                job.token());
    }

    public List<Map<String, Object>> receipts(long tutorUser) {
        return jdbc.queryForList(
                """
                SELECT o.appointment_id,o.type,o.message,o.created_at,o.delivered_at FROM notification_outbox o
                JOIN appointments a ON a.id=o.appointment_id JOIN availability_slots sl ON sl.id=a.slot_id
                JOIN providers p ON p.id=sl.provider_id WHERE p.user_id=? AND o.type='REMINDER'
                ORDER BY o.created_at DESC LIMIT 20
                """,
                tutorUser);
    }
}
