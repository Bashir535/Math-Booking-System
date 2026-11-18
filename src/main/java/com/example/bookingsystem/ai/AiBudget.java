package com.example.bookingsystem.ai;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.*;

@Service
public class AiBudget {
    private final JdbcTemplate jdbc;
    private final AiSettings settings;

    public AiBudget(JdbcTemplate jdbc, AiSettings settings) {
        this.jdbc = jdbc;
        this.settings = settings;
    }

    @Transactional
    public void reserve() {
        if (Boolean.TRUE.equals(
                jdbc.queryForObject(
                        "SELECT EXISTS(SELECT 1 FROM ai_request_usage WHERE bucket='cooldown' AND"
                            + " blocked_until>CURRENT_TIMESTAMP)",
                        Boolean.class))) {
            throw unavailable(
                    "The assistant is resting after a provider limit. Please try again later.");
        }
        var now = ZonedDateTime.now(ZoneId.of("America/Los_Angeles"));
        take("day:" + now.toLocalDate(), settings.maxCallsPerDay());
        take("minute:" + now.toEpochSecond() / 60, settings.maxCallsPerMinute());
        jdbc.update(
                "DELETE FROM ai_request_usage WHERE bucket LIKE 'minute:%' AND bucket<>?",
                "minute:" + now.toEpochSecond() / 60);
    }

    private void take(String bucket, int limit) {
        jdbc.update(
                "INSERT INTO ai_request_usage(bucket) VALUES (?) ON CONFLICT DO NOTHING", bucket);
        if (jdbc.update(
                        "UPDATE ai_request_usage SET used=used+1 WHERE bucket=? AND used<?",
                        bucket,
                        limit)
                == 0) {
            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "The assistant has reached its request limit. Please try later or use the"
                        + " regular booking screens.");
        }
    }

    public void cooldown(boolean daily) {
        jdbc.update(
                """
                INSERT INTO ai_request_usage(bucket,blocked_until) VALUES('cooldown',?)
                ON CONFLICT(bucket) DO UPDATE SET blocked_until=EXCLUDED.blocked_until
                """,
                daily
                        ? ZonedDateTime.now(ZoneId.of("America/Los_Angeles"))
                                .toLocalDate()
                                .plusDays(1)
                                .atStartOfDay(ZoneId.of("America/Los_Angeles"))
                                .toOffsetDateTime()
                        : OffsetDateTime.now().plusMinutes(5));
    }

    public static ResponseStatusException unavailable(String message) {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, message);
    }
}
