import React, { useEffect, useState } from "react";

export default function Reminders({ api }) {
  const [data, setData] = useState(null);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState("");
  const [error, setError] = useState("");

  useEffect(() => {
    let current = true;
    api("/provider/reminders")
      .then((value) => {
        if (current) setData(value);
      })
      .catch((e) => {
        if (current) setError(e.message);
      });
    return () => {
      current = false;
    };
  }, [api]);

  async function run() {
    setBusy(true);
    setError("");
    setNotice("");
    try {
      const result = await api("/provider/reminders/run", { method: "POST" });
      setNotice(result.message);
      setData(await api("/provider/reminders"));
    } catch (e) {
      setError(e.message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <section className="remindersPage">
      <p className="eyebrow">TUTOR WORKSPACE</p>
      <h1>Appointment reminders</h1>
      <p>
        Send a personalized reminder for your appointments starting within the
        next {data?.windowHours || 24} hours.
      </p>
      <div className="reminderControls">
        <div>
          <strong>
            {data?.scheduled
              ? "Automatic reminders are enabled"
              : "Automatic reminders are paused"}
          </strong>
          <p>
            Each appointment receives at most one reminder. Delivery is
            simulated and sends no real email or text message.
          </p>
        </div>
        <button
          className="primary"
          disabled={busy || !data?.available}
          onClick={run}
        >
          {busy ? "Preparing reminders…" : "Run reminders"}
        </button>
      </div>
      <div aria-live="polite">
        {notice && <p className="notice">{notice}</p>}
      </div>
      {error && (
        <p className="error" role="alert">
          {error}
        </p>
      )}
      {data && !data.available && (
        <p className="notice">
          The assistant is unavailable. Please try again after it has been
          configured.
        </p>
      )}
      <h2>Recent reminders</h2>
      {!data && !error && <p>Loading reminders…</p>}
      {data && !data.reminders.length && (
        <p className="empty">
          No reminders have been queued for your appointments yet.
        </p>
      )}
      {data?.reminders.map((reminder) => (
        <article className="reminderCard" key={reminder.appointment_id}>
          <span className="pill">
            {reminder.delivered_at
              ? "Delivered to mock service"
              : "Queued for delivery"}
          </span>
          <h3>Appointment {reminder.appointment_id}</h3>
          <p>{reminder.message}</p>
        </article>
      ))}
    </section>
  );
}
