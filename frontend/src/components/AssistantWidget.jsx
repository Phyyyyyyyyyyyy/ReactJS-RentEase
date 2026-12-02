import { useEffect, useRef, useState } from 'react';
import { useAuth } from '../context/AuthContext';
import { api } from '../lib/api';
import Icon from './Icon';
import { Spinner } from './ui';

/** Starter questions for each role, shown before the first message. */
const SUGGESTIONS = {
  tenant: ['How do I apply for a unit?', 'How do I pay my rent online?', 'Where are my receipts?'],
  owner: ['How do I add a property?', 'How do I approve an application?', 'Where do I see my income?'],
  manager: ['Which properties can I manage?', 'How do I confirm a payment?', 'How do I approve an application?'],
  admin: ['How do I create a user?', 'How do referral codes work?', 'How do I deactivate an account?'],
};

/** Show **bold** from the model's reply as bold text (as React elements, never as HTML). */
function formatReply(text) {
  return text.split(/\*\*(.+?)\*\*/g).map((part, i) => (i % 2 ? <strong key={i}>{part}</strong> : part));
}

/**
 * Floating help chat. The server decides what the assistant knows from the signed-in
 * user's role; this component only sends the conversation and shows the replies.
 */
export default function AssistantWidget() {
  const { user } = useAuth();
  const [enabled, setEnabled] = useState(false);
  const [open, setOpen] = useState(false);
  const [messages, setMessages] = useState([]);
  const [text, setText] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const listRef = useRef(null);
  const inputRef = useRef(null);

  // Show the button only if the server has the assistant set up.
  useEffect(() => {
    let active = true;
    api('/assistant/').then((data) => active && setEnabled(Boolean(data?.enabled))).catch(() => {});
    return () => { active = false; };
  }, []);

  // A different user signed in: start a fresh conversation.
  useEffect(() => { setMessages([]); setError(''); }, [user?.id]);

  useEffect(() => {
    listRef.current?.scrollTo({ top: listRef.current.scrollHeight, behavior: 'smooth' });
  }, [messages, busy]);

  useEffect(() => {
    if (open) inputRef.current?.focus();
    const onKey = (e) => e.key === 'Escape' && setOpen(false);
    if (open) window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [open]);

  if (!enabled || !user) return null;

  async function ask(question) {
    const content = question.trim();
    if (!content || busy) return;
    const next = [...messages, { role: 'user', content }];
    setMessages(next);
    setText('');
    setError('');
    setBusy(true);
    try {
      const data = await api('/assistant/', { method: 'POST', body: { messages: next } });
      setMessages([...next, { role: 'assistant', content: data.reply }]);
    } catch (err) {
      setMessages(messages); // take the question back out so it can be sent again
      setText(content);
      setError(err.message);
    } finally {
      setBusy(false);
    }
  }

  const onSubmit = (e) => { e.preventDefault(); ask(text); };
  const onKeyDown = (e) => {
    if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); ask(text); }
  };

  return (
    <>
      <button type="button" className={`assistant-fab${open ? ' assistant-fab-open' : ''}`}
        aria-label={open ? 'Close help assistant' : 'Open help assistant'} aria-expanded={open}
        onClick={() => setOpen((o) => !o)}>
        <Icon name={open ? 'close' : 'chat'} size={22} />
      </button>

      {open && (
        <section className="assistant-panel" role="dialog" aria-label="RentEase help assistant">
          <header className="assistant-head">
            <div>
              <strong>RentEase Assistant</strong>
              <span>Help for {user.role_display || user.role} accounts</span>
            </div>
            <button type="button" className="icon-button" aria-label="Close" onClick={() => setOpen(false)}>
              <Icon name="close" size={16} />
            </button>
          </header>

          <div className="assistant-messages" ref={listRef} aria-live="polite">
            {messages.length === 0 && (
              <div className="assistant-intro">
                <p>Hi {user.first_name || user.full_name}! Ask me how to do something in RentEase.</p>
                <div className="assistant-suggestions">
                  {(SUGGESTIONS[user.role] || []).map((s) => (
                    <button key={s} type="button" onClick={() => ask(s)}>{s}</button>
                  ))}
                </div>
              </div>
            )}
            {messages.map((m, i) => (
              <div key={i} className={`assistant-bubble ${m.role === 'user' ? 'from-user' : 'from-bot'}`}>
                {m.role === 'assistant' ? formatReply(m.content) : m.content}
              </div>
            ))}
            {busy && <div className="assistant-bubble from-bot assistant-typing"><Spinner /><span>Thinking…</span></div>}
          </div>

          {error && <div className="assistant-error" role="alert">{error}</div>}

          <form className="assistant-form" onSubmit={onSubmit}>
            <textarea ref={inputRef} rows={1} value={text} maxLength={1000} placeholder="Ask a question…"
              aria-label="Your question" onChange={(e) => setText(e.target.value)} onKeyDown={onKeyDown} />
            <button type="submit" className="primary-button" disabled={busy || !text.trim()} aria-label="Send">
              <Icon name="send" size={16} />
            </button>
          </form>
          <p className="assistant-note">AI answers can be wrong. It explains how to use the app and can’t change anything.</p>
        </section>
      )}
    </>
  );
}
