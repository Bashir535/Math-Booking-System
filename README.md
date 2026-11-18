# Booking System

Milestone 4: A math tutoring appointment system using React, Java 21, Spring Boot, PostgreSQL, SQL, and Spring AI, with a Gemini tutoring assistant, policy retrieval, and automatic appointment reminders.

## Included in this milestone

- Controller → Service → Repository layers and JSON DTOs.
- React frontend, login, role checks, and student and tutor booking workflows.
- Mock booking and cancellation notifications sent through an HTTP Gateway.
- Notifications queued with the appointment change and sent after the transaction commits.
- Notification timeouts, retries, duplicate protection, and recovery after failure.
- info, warn, and error logs for bookings, notifications, and database failures.
- Database health checks and booking and notification metrics.
- Docker setup for the frontend, backend, and PostgreSQL.
- GitHub Actions workflow that tests and builds the project on pushes and pull requests.
- Conversational assistant that searches sessions, lists appointments, and proposes bookings and cancellations.
- Explicit confirmation before the assistant changes an appointment, with existing role and ownership checks.
- FAQ and policy retrieval using Gemini embeddings and SimpleVectorStore, with visible sources.
- Personalized reminders generated automatically or triggered manually by the tutor.
- Private conversation history saved in PostgreSQL.
- 54 unit and integration tests, including simultaneous assistant booking attempts.

## Run locally

Requirements: Running Docker Desktop. Docker builds React and Java 21 inside containers, so local Java and Node installations are not needed to run the app. Local backend tests require JDK 21; the Maven wrapper is included.

From the main project directory, copy `.env.example` to `.env` if it does not exist. Set `DB_PASSWORD`, `NOTIFICATION_API_KEY`, and `GEMINI_API_KEY`. Use a Gemini Developer API key from Google AI Studio with the project on the free tier and billing disabled. Keep the existing database password if you already have a database volume. Never commit `.env`.

For the first login setup, or to reset forgotten sample passwords, choose a password of at least 12 characters. Run these commands in macOS zsh before starting the app:

```sh
read -s 'BOOKING_DEMO_PASSWORD?Choose a sample account password: '
export BOOKING_DEMO_PASSWORD
```

Start the app and database:

```sh
docker compose up -d --build --wait
```

Open **http://127.0.0.1:8090**. React and Spring Boot run together in the app container. No separate frontend terminal is needed. Stop any separate Spring Boot process using port 8090. If the port is occupied, set `APP_PORT=18090` in `.env` and open **http://127.0.0.1:18090** instead.

The sample accounts are `alex.student`, `maya.chen`, and `daniel.reyes`. Alex is a student, Maya and Daniel are tutors. All three use the password you chose. Existing passwords are preserved when `BOOKING_DEMO_PASSWORD` is not set.

After the first password setup, remove the initializer from the app container:

```sh
unset BOOKING_DEMO_PASSWORD
docker compose up -d --force-recreate --wait app
```

On later starts, use `docker compose up -d --build --wait` without setting the password again.

After signing in, open **Tutoring assistant** and ask it to find an available session. Review the proposal and click **Confirm booking** before an appointment is created. You can also ask about cancellation policies and expand **Policy sources**. Refreshing preserves your conversation; **New conversation** clears it.

For reminders, book a session starting within the next 24 hours. Sign in as its tutor, open **Reminders**, and click **Run reminders**. The automatic agent starts checking one minute after startup and then every five minutes. Delivery uses the mock notification service, and each appointment receives at most one reminder. If it was already processed automatically, the manual run skips it.

| Endpoint | Response |
|---|---|
| `GET /api/home` | Tutors and tutoring subjects |
| `GET /api/slots` | Filtered available sessions |
| `GET /api/auth/session` | Current account and CSRF token |
| `POST /api/auth/login` | Signs in and establishes the authenticated session |
| `POST /api/auth/logout` | Ends the session |
| `GET /api/customer/appointments` | The student's appointments |
| `POST /api/customer/appointments` | Books an appointment and queues a confirmation |
| `DELETE /api/customer/appointments/{id}` | Cancels the student's own future appointment and queues a confirmation |
| `GET /api/provider/appointments` | Appointments booked with the tutor |
| `POST /api/provider/slots` | Adds tutor availability |
| `DELETE /api/provider/slots/{id}` | Removes the tutor's unbooked availability |
| `GET /api/assistant/conversation` | Current account's saved conversation and pending action |
| `POST /api/assistant/chat` | Sends a message to the tutoring assistant |
| `POST /api/assistant/actions/{id}/confirm` | Confirms a pending booking or cancellation |
| `DELETE /api/assistant/actions/{id}` | Dismisses a pending action |
| `DELETE /api/assistant/conversation` | Clears the account's conversation |
| `GET /api/provider/reminders` | The tutor's reminder status and messages |
| `POST /api/provider/reminders/run` | Generates eligible reminders for the tutor's appointments |
| `POST /internal/notifications` | Records a mock notification, requires `X-Notification-Key` |
| `GET /health` | Database connectivity: HTTP 200 when UP, 503 when DOWN |
| `GET /metrics` | Created and cancelled booking totals, pending and delivered notifications |

The React frontend handles login and API requests. Protected endpoints check the account's role, and API write requests require a CSRF token from `GET /api/auth/session`. The internal notification endpoint uses its separate shared key.

View health, metrics, and logs:

```sh
curl http://127.0.0.1:8090/health
curl http://127.0.0.1:8090/metrics
docker compose logs --tail=50 app
```

Use your configured `APP_PORT` in these URLs if you changed it. Notifications are simulated, no real email or SMS is sent. To test an outage, set `NOTIFICATION_STUB_AVAILABLE=false` and recreate the app with `docker compose up -d --force-recreate --wait app`. Booking still succeeds while notifications remain pending. Restore the setting to `true` and recreate the app to resume delivery.

Run tests from the project directory with JDK 21 selected and Docker running:

```sh
./mvnw clean verify
```

GitHub Actions runs these tests, builds React, builds the Docker image, and saves test results on every push and pull request. 

AI tests use model mocks and real PostgreSQL containers. They do not need an API key or make Gemini requests.

Stop the app and database with `docker compose stop`. Data remains in the named Docker volume.

## Configuration

| Variable | Default / requirement |
|---|---|
| `DB_URL` | Direct Java runs: `jdbc:postgresql://localhost:5432/booking_system`; Compose sets the internal database address |
| `DB_USERNAME` | `booking` |
| `DB_PASSWORD` | Required local database password |
| `PORT` | Direct Java server port, default `8090`; the Docker app uses `8090` internally |
| `APP_PORT` | Docker app host port, default `8090` |
| `DB_PORT` | PostgreSQL host port, default `5432`; change if occupied. Direct Java runs also need a matching `DB_URL` |
| `BOOKING_DEMO_PASSWORD` | Optional password setup for the three sample accounts |
| `NOTIFICATION_API_KEY` | Shared key for the mock notification endpoint; choose a value in `.env` |
| `NOTIFICATION_STUB_AVAILABLE` | `true`; set to `false` to simulate notification failure |
| `NOTIFICATION_STUB_DELAY_MS` | `0`; set to `2000` to simulate a slow response |
| `NOTIFICATION_URL` | Direct Java runs: defaults to `/internal/notifications` on the local server; can point to another service |
| `NOTIFICATION_TIMEOUT_MS` | Direct Java runs: `1000`; allowed range is 50 to 5000 ms |
| `GEMINI_API_KEY` | Gemini Developer API key, stored only in the local environment |
| `AI_ENABLED` | `true`; set to `false` to disable AI features while keeping regular booking available |
| `GEMINI_MODEL` | `gemini-3.5-flash-lite` for the conversational assistant |
| `GEMINI_REMINDER_MODEL` | `gemini-3.5-flash-lite` for personalized reminders |
| `AI_REMINDERS_ENABLED` | `true`; set to `false` to pause automatic reminders |

Compose forwards the shared key and stub settings. Custom notification URLs and timeouts require adding those variables to the app service's environment in `docker-compose.yml`.

Compose also forwards the Gemini key and AI settings above. Recreate the app container after changing `.env`. The app allows configured free tier models only, with no paid fallback. Keep billing disabled in the Google project; application limits do not control your Google billing settings.

AI requests share a limit of six calls per minute and 100 per Pacific calendar day. One chat turn can use up to four model calls. Provider quota errors pause requests rather than switching models. Without a key, regular booking still works and AI features are unavailable. FAQ retrieval uses `gemini-embedding-001`; its vector index is loaded on the first policy request and rebuilt after an app restart.

Startup loads `schema.sql` followed by `seed.sql`. A new database contains two tutors, three subjects, one sample student, and 28 slots over the next seven days. Repeated startup preserves existing rows and adds missing sample slots without reopening removed slots.

Passwords are stored as BCrypt hashes. Booking uses a transaction and a slot row lock, with a unique index to prevent multiple active appointments for the same slot. Cancellation preserves appointment history.

The notification outbox and mock receipts are stored in PostgreSQL. The worker checks every two seconds, sends outside the database transaction, and tries up to three times per delivery round. Failed notifications become eligible again after 30 seconds. A 60 second lease allows recovery after a worker crash. Every retry uses the same notification ID to avoid duplicate receipts.

Assistant proposals expire after ten minutes and can only be confirmed once by their owner. Conversation messages and pending actions are stored in PostgreSQL. Reminder generation runs outside the database transaction and rechecks the appointment before queuing delivery. Failed generation becomes eligible again after fifteen minutes.

## Project structure

```text
.github/
  workflows/
    ci.yml
Dockerfile
.dockerignore
docker-compose.yml
frontend/
  src/
    main.jsx
    Assistant.jsx
    Reminders.jsx
    style.css
src/main/java/com/example/bookingsystem/
  ai/
    AssistantService.java
    AssistantActions.java
    BookingTools.java
    ConversationRepository.java
    GeminiAiModels.java
    KnowledgeService.java
    ReminderSchedule.java
    ReminderAgent.java
    ReminderRepository.java
    AiModels.java
    AiSettings.java
    AiBudget.java
  config/
  controller/
    AssistantController.java
    MockNotificationController.java
    SystemController.java
  service/
  repository/
  dto/
  notification/
    NotificationRequest.java
    NotificationQueue.java
    NotificationRepository.java
    NotificationGateway.java
    NotificationDispatcher.java
    NotificationWorker.java
src/main/resources/
  application.properties
  schema.sql
  seed.sql
  knowledge/
    tutoring-faq.md
src/test/java/com/example/bookingsystem/
  AiWorkflowTests.java
  ai/
    AiModelTests.java
  BookingServiceTests.java
  BookingSystemApplicationTests.java
  BookingWorkflowTests.java
  NotificationIntegrationTests.java
  SystemControllerTests.java
```
