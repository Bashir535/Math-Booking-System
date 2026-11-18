package com.example.bookingsystem;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.example.bookingsystem.ai.*;
import com.example.bookingsystem.dto.AccountDto;
import com.example.bookingsystem.notification.*;
import com.example.bookingsystem.service.BookingService;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.*;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.*;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;

@SpringBootTest(
        properties = {"notification.worker.enabled=false", "booking.ai.reminders-enabled=false"})
@AutoConfigureMockMvc
@Testcontainers
class AiWorkflowTests {
    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", postgres::getJdbcUrl);
        r.add("spring.datasource.username", postgres::getUsername);
        r.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired BookingTools tools;
    @Autowired AssistantActions actions;
    @Autowired AssistantService assistant;
    @Autowired ConversationRepository conversations;
    @Autowired BookingService bookings;
    @Autowired ReminderAgent reminders;
    @Autowired ReminderRepository reminderRepository;
    @Autowired NotificationDispatcher dispatcher;
    @Autowired AiBudget budget;
    @Autowired KnowledgeService knowledge;
    @MockitoBean AiModels models;
    @MockitoBean NotificationGateway gateway;
    AccountDto student, other, tutor, otherTutor;
    long slot, subject;

    @BeforeEach
    void setup() {
        jdbc.update("DELETE FROM ai_messages");
        jdbc.update("DELETE FROM ai_pending_actions");
        jdbc.update("DELETE FROM ai_conversations");
        jdbc.update("DELETE FROM ai_request_usage");
        jdbc.update("DELETE FROM appointments");
        jdbc.update("UPDATE availability_slots SET removed=false");
        jdbc.update(
                "INSERT INTO users(username,password_hash,full_name,role)"
                    + " VALUES('ai.other','unused','Other Student','CUSTOMER') ON CONFLICT DO"
                    + " NOTHING");
        student = account("alex.student");
        other = account("ai.other");
        tutor = account("maya.chen");
        otherTutor = account("daniel.reyes");
        slot =
                jdbc.queryForObject(
                        "SELECT sl.id FROM availability_slots sl JOIN providers p ON"
                            + " p.id=sl.provider_id WHERE p.user_id=? ORDER BY sl.starts_at LIMIT"
                            + " 1",
                        Long.class,
                        tutor.id());
        subject =
                jdbc.queryForObject(
                        "SELECT service_id FROM availability_slots WHERE id=?", Long.class, slot);
        when(models.available()).thenReturn(true);
        when(models.embeddings()).thenReturn(new KeywordEmbeddings());
        when(models.reminder(anyString()))
                .thenAnswer(
                        i -> {
                            assertThat(
                                            TransactionSynchronizationManager
                                                    .isActualTransactionActive())
                                    .isFalse();
                            return "Hi Alex, remember your Algebra session with Maya. Bring your"
                                       + " questions.";
                        });
        when(gateway.send(any())).thenReturn(true);
    }

    AccountDto account(String name) {
        return jdbc.queryForObject(
                "SELECT id,username,full_name,role,(SELECT id FROM providers p WHERE"
                    + " p.user_id=u.id) AS provider_id FROM users u WHERE username=?",
                (r, n) ->
                        new AccountDto(
                                r.getLong(1),
                                r.getString(2),
                                r.getString(3),
                                r.getString(4),
                                r.getObject(5, Long.class)),
                name);
    }

    ToolContext context(AccountDto actor) {
        return new ToolContext(
                Map.of(
                        "actor",
                        actor,
                        "conversation",
                        conversations.conversation(actor.id()),
                        "sources",
                        new ArrayList<ConversationRepository.Source>()));
    }

    ToolContext approved(AccountDto actor, UUID id) {
        return new ToolContext(
                Map.of(
                        "actor",
                        actor,
                        "conversation",
                        conversations.conversation(actor.id()),
                        "confirmation",
                        id));
    }

    MockHttpSession session(AccountDto actor) {
        var s = new MockHttpSession();
        s.setAttribute("user", actor);
        s.setAttribute("csrf", "test-csrf");
        return s;
    }

    int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    void due(long id) {
        jdbc.update(
                "UPDATE availability_slots SET starts_at=CURRENT_TIMESTAMP+INTERVAL '2"
                    + " hours',ends_at=CURRENT_TIMESTAMP+INTERVAL '3 hours' WHERE id=?",
                id);
    }

    @Test
    void agentOnlyPreparesUntilExplicitConfirmationAndRejectsReplay() {
        var pending = tools.book(slot, context(student));
        assertThat(pending.status()).isEqualTo("CONFIRMATION_REQUIRED");
        assertThat(count("appointments")).isZero();
        assertThat(count("notification_outbox")).isZero();
        assertThat(AopUtils.isAopProxy(bookings)).isTrue();
        var result = tools.book(slot, approved(student, pending.pending().id()));
        assertThat(result.status()).isEqualTo("BOOKED");
        assertThat(count("appointments")).isEqualTo(1);
        assertThat(count("notification_outbox")).isEqualTo(1);
        assertThatThrownBy(() -> tools.book(slot, approved(student, pending.pending().id())))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void simultaneousAgentBookToolsUseTransactionAndKeepDoubleBookingGuard() throws Exception {
        var a = tools.book(slot, context(student)).pending();
        var b = tools.book(slot, context(other)).pending();
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            java.util.function.BiFunction<AccountDto, UUID, Callable<Integer>> task =
                    (actor, id) ->
                            () -> {
                                ready.countDown();
                                assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                                try {
                                    tools.book(slot, approved(actor, id));
                                    return 201;
                                } catch (ResponseStatusException e) {
                                    return e.getStatusCode().value();
                                }
                            };
            var first = executor.submit(task.apply(student, a.id()));
            var second = executor.submit(task.apply(other, b.id()));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(201, 409);
        }
        assertThat(count("appointments")).isEqualTo(1);
        assertThat(count("notification_outbox")).isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM ai_pending_actions WHERE consumed_at IS NOT"
                                    + " NULL",
                                Integer.class))
                .isEqualTo(1);
    }

    @Test
    void confirmationCannotBeForgedChangedOrUsedByAnotherAccount() {
        var pending = tools.book(slot, context(student)).pending();
        assertThatThrownBy(() -> tools.book(slot, approved(other, pending.id())))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> tools.book(slot + 999, approved(student, pending.id())))
                .isInstanceOf(ResponseStatusException.class);
        jdbc.update(
                "UPDATE ai_pending_actions SET expires_at=CURRENT_TIMESTAMP-INTERVAL '1 second'"
                    + " WHERE id=?",
                pending.id());
        assertThatThrownBy(() -> tools.book(slot, approved(student, pending.id())))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(count("appointments")).isZero();
    }

    @Test
    void cancellationUsesOwnerServiceAndConfirmation() {
        long id = bookings.book(student.id(), slot, subject);
        assertThat(tools.cancel(id, context(other)).status()).isEqualTo("NOT_CANCELLED");
        var pending = tools.cancel(id, context(student)).pending();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT status FROM appointments WHERE id=?", String.class, id))
                .isEqualTo("BOOKED");
        assertThat(tools.cancel(id, approved(student, pending.id())).status())
                .isEqualTo("CANCELLED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM notification_outbox WHERE type='CANCELLED'",
                                Integer.class))
                .isEqualTo(1);
    }

    @Test
    void tutorCannotUseStudentWriteToolsAndCannotListOtherAccounts() {
        assertThat(tools.book(slot, context(tutor)).status()).isEqualTo("NOT_BOOKED");
        bookings.book(student.id(), slot, subject);
        assertThat(((List<?>) tools.listMyAppointments(context(other)))).isEmpty();
        assertThat(((List<?>) tools.listMyAppointments(context(tutor)))).hasSize(1);
        assertThatThrownBy(() -> tools.listMyAppointments(new ToolContext(Map.of())))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void chatAndReminderEndpointsEnforceAuthenticationRolesAndCsrf() throws Exception {
        mvc.perform(get("/api/assistant/conversation")).andExpect(status().isUnauthorized());
        mvc.perform(
                        post("/api/assistant/chat")
                                .session(session(student))
                                .contentType("application/json")
                                .content("{\"message\":\"hello\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(
                        post("/api/provider/reminders/run")
                                .session(session(student))
                                .header("X-CSRF-Token", "test-csrf"))
                .andExpect(status().isForbidden());
        mvc.perform(
                        post("/api/assistant/chat")
                                .session(session(student))
                                .header("X-CSRF-Token", "test-csrf")
                                .contentType("application/json")
                                .content("{\"message\":\"\"}"))
                .andExpect(status().isBadRequest());
        verify(models, never()).chat(anyString(), anyList(), any(), any());
    }

    @Test
    void conversationSurvivesAnotherServiceRequestAndStaysPrivate() throws Exception {
        when(models.chat(anyString(), anyList(), any(), any()))
                .thenReturn(new AiModels.Reply("How can I help?", ""));
        assistant.chat(student, "I want Algebra.");
        assertThat(assistant.view(student).messages()).hasSize(2);
        mvc.perform(get("/api/assistant/conversation").session(session(student)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages[0].content").value("I want Algebra."));
        assertThat(assistant.view(other).messages()).isEmpty();
        assistant.chat(student, "With Maya, please.");
        verify(models)
                .chat(
                        anyString(),
                        argThat(
                                (List<Message> history) ->
                                        history.size() == 3
                                                && history.getFirst()
                                                        .getText()
                                                        .contains("Algebra")),
                        any(),
                        any());
        assistant.clear(student);
        assertThat(assistant.view(student).messages()).isEmpty();
    }

    @Test
    void confirmationEndpointRequiresActualPendingActionAndRechecksAvailability() throws Exception {
        var pending = tools.book(slot, context(student)).pending();
        bookings.book(other.id(), slot, subject);
        mvc.perform(
                        post("/api/assistant/actions/" + pending.id() + "/confirm")
                                .session(session(student))
                                .header("X-CSRF-Token", "test-csrf"))
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$.messages[1].content")
                                .value(
                                        org.hamcrest.Matchers.containsString(
                                                "another available session")));
        assertThat(count("appointments")).isEqualTo(1);
        assertThat(assistant.view(student).pending()).isNull();
    }

    @Test
    void ragUsesVectorStoreAndReturnsRelevantSourcePassages() {
        var sources = knowledge.retrieve("Can I cancel my tutoring appointment?");
        assertThat(sources)
                .anySatisfy(
                        source -> {
                            assertThat(source.title())
                                    .isEqualTo("Cancellation and appointment history");
                            assertThat(source.excerpt()).contains("before the session starts");
                        });
        var context = context(student);
        tools.tutoringPolicies("What is the cancellation policy?", context);
        assertThat((List<?>) context.getContext().get("sources")).isNotEmpty();
    }

    @Test
    void reminderUsesLlmOutsideTransactionAndIsDeliveredOnlyOnce() {
        due(slot);
        long id = bookings.book(student.id(), slot, subject);
        assertThat(reminders.run(tutor.id()).queued()).isEqualTo(1);
        assertThat(reminders.run(tutor.id()).queued()).isZero();
        verify(models, times(1)).reminder(anyString());
        while (dispatcher.dispatchNext()) {}
        verify(gateway)
                .send(
                        argThat(
                                r ->
                                        r.type() == NotificationRequest.Type.REMINDER
                                                && r.message().contains("Hi Alex")));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM notification_outbox WHERE appointment_id=?"
                                    + " AND type='REMINDER' AND delivered_at IS NOT NULL",
                                Integer.class,
                                id))
                .isEqualTo(1);
    }

    @Test
    void reminderIsRestrictedToTutorAndCancelledAppointmentsAreSkipped() {
        due(slot);
        long id = bookings.book(student.id(), slot, subject);
        assertThat(reminders.run(otherTutor.id()).queued()).isZero();
        bookings.cancel(student.id(), id);
        assertThat(reminders.run(tutor.id()).queued()).isZero();
        verify(models, never()).reminder(anyString());
    }

    @Test
    void failedGenerationCanRecoverWithoutDuplicateReminder() {
        due(slot);
        bookings.book(student.id(), slot, subject);
        when(models.reminder(anyString())).thenThrow(AiBudget.unavailable("Quota reached"));
        assertThatThrownBy(() -> reminders.run(tutor.id()))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM notification_outbox WHERE type='REMINDER'",
                                Integer.class))
                .isZero();
        jdbc.update(
                "UPDATE ai_reminder_jobs SET next_attempt_at=CURRENT_TIMESTAMP-INTERVAL '1"
                    + " second'");
        doReturn("Hi Alex, your Algebra tutoring session is coming up.")
                .when(models)
                .reminder(anyString());
        assertThat(reminders.run(tutor.id()).queued()).isEqualTo(1);
        assertThat(reminders.run(tutor.id()).queued()).isZero();
    }

    @Test
    void cancellationWhileReminderIsBeingGeneratedDoesNotQueueStaleMessage() {
        due(slot);
        long id = bookings.book(student.id(), slot, subject);
        when(models.reminder(anyString()))
                .thenAnswer(
                        i -> {
                            bookings.cancel(student.id(), id);
                            return "Your reminder";
                        });
        assertThat(reminders.run(tutor.id()).queued()).isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM notification_outbox WHERE type='REMINDER'",
                                Integer.class))
                .isZero();
    }

    @Test
    void requestLimitsAndProviderCooldownBlockFurtherCalls() {
        for (int i = 0; i < 6; i++) budget.reserve();
        assertThatThrownBy(budget::reserve).isInstanceOf(ResponseStatusException.class);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT used FROM ai_request_usage WHERE bucket LIKE 'day:%'",
                                Integer.class))
                .isEqualTo(6);
        jdbc.update("DELETE FROM ai_request_usage");
        budget.cooldown(false);
        assertThatThrownBy(budget::reserve).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void conversationLeasePreventsConcurrentUpdatesAndClearDismissesPending() {
        var lease = conversations.acquire(student.id());
        assertThatThrownBy(() -> conversations.acquire(student.id()))
                .isInstanceOf(ResponseStatusException.class);
        conversations.release(lease);
        tools.book(slot, context(student));
        assistant.clear(student);
        assertThat(assistant.view(student).pending()).isNull();
    }

    static class KeywordEmbeddings implements EmbeddingModel {
        public float[] embed(Document document) {
            return embed(document.getText());
        }

        public int dimensions() {
            return 3;
        }

        public EmbeddingResponse call(EmbeddingRequest request) {
            List<Embedding> results = new ArrayList<>();
            for (int i = 0; i < request.getInstructions().size(); i++) {
                String text = request.getInstructions().get(i).toLowerCase();
                results.add(
                        new Embedding(
                                new float[] {
                                    text.contains("cancel") ? 10 : 0,
                                    text.contains("hour") ? 10 : 0,
                                    1
                                },
                                i));
            }
            return new EmbeddingResponse(results);
        }
    }
}
