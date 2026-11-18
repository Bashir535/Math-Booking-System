CREATE EXTENSION IF NOT EXISTS btree_gist;
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE IF NOT EXISTS users (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    username VARCHAR(80) NOT NULL UNIQUE,
    password_hash VARCHAR(60) NOT NULL,
    full_name VARCHAR(120) NOT NULL,
    role VARCHAR(20) NOT NULL CHECK (role IN ('CUSTOMER', 'PROVIDER')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS providers (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id BIGINT NOT NULL UNIQUE REFERENCES users(id),
    display_name VARCHAR(120) NOT NULL,
    bio TEXT NOT NULL DEFAULT ''
);

CREATE TABLE IF NOT EXISTS services (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name VARCHAR(100) NOT NULL UNIQUE,
    description TEXT NOT NULL DEFAULT '',
    duration_minutes INTEGER NOT NULL CHECK (duration_minutes > 0),
    price NUMERIC(8, 2) NOT NULL CHECK (price >= 0)
);

CREATE TABLE IF NOT EXISTS availability_slots (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    provider_id BIGINT NOT NULL REFERENCES providers(id),
    service_id BIGINT NOT NULL REFERENCES services(id),
    starts_at TIMESTAMPTZ NOT NULL,
    ends_at TIMESTAMPTZ NOT NULL,
    CHECK (ends_at > starts_at),
    UNIQUE (id, service_id),
    CONSTRAINT unique_provider_start UNIQUE (provider_id, starts_at),
    CONSTRAINT no_overlapping_provider_slots EXCLUDE USING gist (
        provider_id WITH =,
        tstzrange(starts_at, ends_at, '[)') WITH &&
    )
);

CREATE TABLE IF NOT EXISTS appointments (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    customer_id BIGINT NOT NULL REFERENCES users(id),
    slot_id BIGINT NOT NULL,
    service_id BIGINT NOT NULL REFERENCES services(id),
    status VARCHAR(20) NOT NULL DEFAULT 'BOOKED'
        CHECK (status IN ('BOOKED', 'CANCELLED', 'COMPLETED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    cancelled_at TIMESTAMPTZ,
    FOREIGN KEY (slot_id, service_id) REFERENCES availability_slots(id, service_id),
    CHECK ((status = 'CANCELLED') = (cancelled_at IS NOT NULL))
);

CREATE UNIQUE INDEX IF NOT EXISTS one_active_appointment_per_slot
    ON appointments (slot_id) WHERE status <> 'CANCELLED';

CREATE INDEX IF NOT EXISTS slots_by_service_and_date
    ON availability_slots (service_id, starts_at);

CREATE INDEX IF NOT EXISTS appointments_by_customer
    ON appointments (customer_id, created_at);

ALTER TABLE availability_slots ADD COLUMN IF NOT EXISTS removed BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE availability_slots DROP CONSTRAINT IF EXISTS unique_provider_start;
ALTER TABLE availability_slots DROP CONSTRAINT IF EXISTS no_overlapping_provider_slots;
ALTER TABLE availability_slots ADD CONSTRAINT no_overlapping_provider_slots EXCLUDE USING gist (
    provider_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&
) WHERE (NOT removed);
CREATE UNIQUE INDEX IF NOT EXISTS unique_visible_provider_start ON availability_slots(provider_id,starts_at) WHERE NOT removed;

CREATE TABLE IF NOT EXISTS notification_outbox (
    id UUID PRIMARY KEY,
    appointment_id BIGINT NOT NULL REFERENCES appointments(id) ON DELETE CASCADE,
    recipient VARCHAR(80) NOT NULL,
    type VARCHAR(20) NOT NULL CHECK(type IN ('BOOKED','CANCELLED','REMINDER')),
    message VARCHAR(1000) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    delivery_rounds INTEGER NOT NULL DEFAULT 0,
    delivered_at TIMESTAMPTZ,
    UNIQUE(appointment_id,type)
);
CREATE INDEX IF NOT EXISTS notifications_due ON notification_outbox(next_attempt_at) WHERE delivered_at IS NULL;

CREATE TABLE IF NOT EXISTS notification_receipts (
    id UUID PRIMARY KEY,
    recipient VARCHAR(80) NOT NULL,
    type VARCHAR(20) NOT NULL CHECK(type IN ('BOOKED','CANCELLED','REMINDER')),
    message VARCHAR(1000) NOT NULL,
    received_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS ai_conversations (
    id UUID PRIMARY KEY,
    user_id BIGINT NOT NULL UNIQUE REFERENCES users(id),
    busy_token UUID,
    busy_until TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS ai_messages (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    conversation_id UUID NOT NULL REFERENCES ai_conversations(id) ON DELETE CASCADE,
    role VARCHAR(12) NOT NULL CHECK (role IN ('USER', 'ASSISTANT')),
    content TEXT NOT NULL,
    tool_context TEXT NOT NULL DEFAULT '',
    sources JSONB NOT NULL DEFAULT '[]',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS ai_messages_by_conversation ON ai_messages(conversation_id,id);

CREATE TABLE IF NOT EXISTS ai_pending_actions (
    id UUID PRIMARY KEY,
    conversation_id UUID NOT NULL REFERENCES ai_conversations(id) ON DELETE CASCADE,
    user_id BIGINT NOT NULL REFERENCES users(id),
    type VARCHAR(12) NOT NULL CHECK (type IN ('BOOK', 'CANCEL')),
    target_id BIGINT NOT NULL,
    service_id BIGINT NOT NULL,
    summary TEXT NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP + INTERVAL '10 minutes',
    consumed_at TIMESTAMPTZ
);
CREATE UNIQUE INDEX IF NOT EXISTS ai_one_pending_action ON ai_pending_actions(conversation_id)
    WHERE consumed_at IS NULL;

CREATE TABLE IF NOT EXISTS ai_request_usage (
    bucket VARCHAR(40) PRIMARY KEY,
    used INTEGER NOT NULL DEFAULT 0,
    blocked_until TIMESTAMPTZ
);

CREATE TABLE IF NOT EXISTS ai_reminder_jobs (
    appointment_id BIGINT PRIMARY KEY REFERENCES appointments(id) ON DELETE CASCADE,
    claim_token UUID NOT NULL,
    next_attempt_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    attempts INTEGER NOT NULL DEFAULT 1
);
