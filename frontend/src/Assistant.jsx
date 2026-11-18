import React, { useEffect, useRef, useState } from "react";

const suggestions = [
  "Find the earliest algebra session in the next seven days.",
  "Show my appointments.",
  "What is the cancellation policy?",
];

export default function Assistant({ api, onChange }) {
  const [conversation, setConversation] = useState(null);
  const [message, setMessage] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const end = useRef(null);

  useEffect(() => {
    let current = true;
    api("/assistant/conversation")
      .then((data) => {
        if (current) setConversation(data);
      })
      .catch((e) => {
        if (current) setError(e.message);
      });
    return () => {
      current = false;
    };
  }, [api]);

  useEffect(() => {
    end.current?.scrollIntoView({ behavior: "smooth", block: "nearest" });
  }, [conversation?.messages.length]);

  async function update(path, method, body) {
    if (busy) return;
    setBusy(true);
    setError("");
    try {
      const data = await api(path, {
        method,
        ...(body ? { body: JSON.stringify(body) } : {}),
      });
      setConversation(data);
      if (path === "/assistant/chat") setMessage("");
      onChange();
    } catch (e) {
      setError(e.message);
      api("/assistant/conversation")
        .then(setConversation)
        .catch(() => {});
    } finally {
      setBusy(false);
    }
  }

  function submit(event) {
    event.preventDefault();
    if (message.trim())
      update("/assistant/chat", "POST", { message: message.trim() });
  }

  const pending = conversation?.pending;
  return (
    <section className="assistantPage">
      <div className="sectionTitle">
        <div>
          <p className="eyebrow">A LITTLE HELP WITH YOUR SCHEDULE</p>
          <h1>Tutoring assistant</h1>
        </div>
        <button
          disabled={busy || !conversation?.messages.length}
          onClick={() => {
            if (
              window.confirm(
                "Clear your saved conversation and any pending confirmation?",
              )
            ) {
              update("/assistant/conversation", "DELETE");
            }
          }}
        >
          New conversation
        </button>
      </div>
      <div className="assistantLayout">
        <div className="chatPanel">
          {!conversation && !error && (
            <p role="status">Loading your conversation…</p>
          )}
          {conversation && !conversation.available && (
            <p className="notice">
              The assistant is unavailable. You can still find and book sessions
              using the regular screens.
            </p>
          )}
          <div
            className="chatHistory"
            aria-label="Conversation"
            aria-busy={busy}
          >
            {conversation && !conversation.messages.length && (
              <div className="chatWelcome">
                <span className="pill">YOUR TUTORING SCHEDULE</span>
                <h2>What can I help you find?</h2>
                <p>
                  Ask about available sessions, your appointments, or tutoring
                  policies.
                </p>
              </div>
            )}
            {conversation?.messages.map((item) => (
              <article
                className={`chatMessage ${item.role === "USER" ? "fromUser" : "fromAssistant"}`}
                key={item.id}
              >
                <strong>
                  {item.role === "USER" ? "You" : "Tutoring assistant"}
                </strong>
                <p>{item.content}</p>
                {item.sources.length > 0 && (
                  <details className="policySources">
                    <summary>Policy sources</summary>
                    {item.sources.map((source) => (
                      <div key={source.title}>
                        <h4>{source.title}</h4>
                        <p>{source.excerpt}</p>
                      </div>
                    ))}
                  </details>
                )}
              </article>
            ))}
            {busy && (
              <p className="chatWorking" role="status">
                Working on your request…
              </p>
            )}
            <div ref={end} />
          </div>
          {pending && (
            <div className="chatConfirmation" aria-label="Review your action">
              <span className="eyebrow">PLEASE REVIEW BEFORE CONFIRMING</span>
              <p>{pending.summary}</p>
              <p className="muted">
                Nothing has changed yet. This confirmation expires after ten
                minutes.
              </p>
              <div className="chatActions">
                <button
                  className="primary"
                  disabled={busy}
                  onClick={() =>
                    update(`/assistant/actions/${pending.id}/confirm`, "POST")
                  }
                >
                  {pending.type === "BOOK"
                    ? "Confirm booking"
                    : "Confirm cancellation"}
                </button>
                <button
                  disabled={busy}
                  onClick={() =>
                    update(`/assistant/actions/${pending.id}`, "DELETE")
                  }
                >
                  Dismiss
                </button>
              </div>
            </div>
          )}
          {error && (
            <p className="error" role="alert">
              {error}
            </p>
          )}
          <form className="chatForm" onSubmit={submit}>
            <label htmlFor="assistantMessage">Your message</label>
            <textarea
              id="assistantMessage"
              value={message}
              onChange={(e) => setMessage(e.target.value)}
              maxLength={1000}
              rows={3}
              required
              placeholder="Ask about a session or tutoring policy"
              disabled={busy || !conversation?.available}
            />
            <div className="chatActions">
              <span className="muted">{message.length} / 1000 characters</span>
              <button
                className="primary"
                disabled={busy || !message.trim() || !conversation?.available}
              >
                Send message
              </button>
            </div>
          </form>
        </div>
        <aside className="assistantHelp">
          <p className="eyebrow">TRY ASKING</p>
          {suggestions.map((text) => (
            <button
              key={text}
              disabled={busy || !conversation?.available}
              onClick={() => setMessage(text)}
            >
              {text}
            </button>
          ))}
          <h3>You stay in control</h3>
          <p>
            Review every booking or cancellation and use its confirmation button
            before any change is made.
          </p>
          <p>
            Your conversation is saved to your account. Only your own
            appointments can be managed here.
          </p>
          <p className="muted">
            All appointment times are shown in Pacific Time.
          </p>
        </aside>
      </div>
    </section>
  );
}
