/**
 * RentEase help assistant: answers "how do I…" questions for the signed-in user's role.
 *
 * The role always comes from the session (req.user), never from the browser, so a
 * tenant can't ask it to act as an owner. It only explains; it never changes data.
 * Uses Google Gemini's free tier. Needs GEMINI_API_KEY in backend/.env (or the host's
 * environment settings), from a Google AI Studio project with no billing account linked.
 */
import { ApiError, GoogleGenAI } from '@google/genai';
import { config } from './config.js';
import { count, countPendingPayments } from './routes/accounts.js';
import { RUNS } from './routes/properties.js';

/** What each role can see and do. Keep in line with ROLE_MENUS (frontend) and the route checks. */
const ROLE_GUIDE = {
  tenant: `Sidebar pages: Dashboard, Browse Properties, My Applications, Rent & Payments, My Profile.
- Browse Properties: search by city or name, filter by type and rent. Only properties with a vacant unit are listed.
- Open a property ("View units") to see all its units; pick a vacant unit and send an application with a message and preferred move-in date.
- My Applications: see pending, approved and rejected applications. An approved application becomes a lease (12 months, or the contract term for rent-to-own).
- Rent & Payments: see what is due each month, pay online through GCash checkout, and download receipts.
- Pay with GCash: send money to the owner's GCash number or QR, then add the receipt screenshot and click
  "Fill in from screenshot (AI)" to fill in the amount, date and reference number. Check them, then submit; the owner confirms it.
- The bell in the top bar shows notifications (approvals, payment confirmations, reminders).
- My Profile: update name, contact details, photo and password.
Tenants cannot manage properties, approve applications, or see other tenants.`,
  owner: `Sidebar pages: Dashboard, My Properties, Applications, Rent Payments, Finances, My Profile.
- My Properties: add, edit and delete properties and their units, and assign a manager to a property.
  "Create from a file (AI)" on My Properties reads a flyer photo, PDF, Excel sheet or text/CSV list of units and fills in the
  property and units for the owner to check before saving.
  A property or unit with tenancy records (leases or payments) cannot be deleted.
  Changing a unit's rent does not change existing leases; each lease keeps its own rent.
- Applications: approve or reject tenant applications. Approving creates the lease and marks the unit occupied.
  Terminating a lease frees the unit if that tenant was its current tenant.
- Rent Payments: confirm or reject payments tenants send, and record payments received in person.
- Finances: rent received (confirmed payments), expenses (add or delete; no future dates), net income, and CSV export.
- My Profile: also holds the GCash number tenants pay to.`,
  manager: `Sidebar pages: Dashboard, Managed Properties, Applications, Rent Payments, My Profile.
- Managed Properties: the properties an owner assigned to this manager; manage their units.
- Applications: approve or reject applications for those properties. Approving creates the lease.
- Rent Payments: confirm or reject tenant payments for those properties.
Managers cannot see the owner's Finances page, and only see properties they were assigned.`,
  admin: `Sidebar pages: Dashboard, Users & Access, Referral Codes, My Profile.
- Users & Access: create users, change roles, activate or deactivate accounts.
- Referral Codes: create codes; new users sign up with a code, and the code decides their role.
Admins manage accounts; they do not manage properties or payments.`,
};

const ROLE_NAME = { tenant: 'Tenant', owner: 'Property Owner', manager: 'Property Manager', admin: 'Administrator' };

/** Live numbers about the user's own account, from the same queries the sidebar badges use. */
export async function accountSummary(db, user) {
  const lines = [];
  const unread = await count(db, 'SELECT COUNT(*) AS n FROM notifications WHERE user_id = ? AND is_read = 0', [user.id]);
  if (user.role === 'tenant') {
    const pending = await count(db, "SELECT COUNT(*) AS n FROM applications WHERE tenant_id = ? AND status = 'pending'", [user.id]);
    const approved = await count(db, "SELECT COUNT(*) AS n FROM applications WHERE tenant_id = ? AND status = 'approved'", [user.id]);
    lines.push(`Pending applications: ${pending}`, `Approved applications (leases): ${approved}`);
  } else if (user.role === 'owner' || user.role === 'manager') {
    const properties = await count(db, `SELECT COUNT(*) AS n FROM properties p WHERE ${RUNS('p')}`, [user.id, user.id]);
    const pending = await count(db, `SELECT COUNT(*) AS n FROM applications a JOIN units u ON u.id = a.unit_id
      JOIN properties p ON p.id = u.property_id WHERE ${RUNS('p')} AND a.status = 'pending'`, [user.id, user.id]);
    lines.push(`Properties: ${properties}`, `Applications waiting for a decision: ${pending}`,
      `Payments waiting for confirmation: ${await countPendingPayments(db, user.id)}`);
  } else if (user.role === 'admin') {
    lines.push(`Users in the system: ${await count(db, 'SELECT COUNT(*) AS n FROM users')}`);
  }
  lines.push(`Unread notifications: ${unread}`);
  return lines.join('\n');
}

export function systemPrompt(user, summary) {
  return `You are the RentEase help assistant, built into a rental property management web app used in the Philippines (amounts in pesos, ₱).
You are talking to ${user.first_name || user.username}, whose role is ${ROLE_NAME[user.role] || user.role}.

What this role can do:
${ROLE_GUIDE[user.role] || 'Basic account features only.'}

Their account right now:
${summary}

How to answer:
- Help only with RentEase. Explain which page to open and the steps, using the page names above.
- Only describe features this role has. If they ask about something another role does, say which role does it.
- You cannot see records or take actions, only explain. Never claim you changed, approved or paid anything.
- You only know the numbers above; don't invent names, amounts or dates. Point them to the page that shows the details.
- Keep answers short: a sentence or two, or a few numbered steps. Plain text, no tables.`;
}

/** A problem with the AI service, shown to the user as `message`. */
export class AssistantError extends Error {
  constructor(message, status = 503) {
    super(message);
    this.status = status;
  }
}

/** Turn a Gemini API error into a message for the user. */
function serviceError(error) {
  if (!(error instanceof ApiError)) return error;
  console.error(`Assistant API error ${error.status}: ${error.message}`);
  if (error.status === 429) {
    return new AssistantError('The assistant has reached its free daily limit. Please try again later.', 429);
  }
  return new AssistantError('The assistant is unavailable right now. Please try again later.');
}

/**
 * The AI functions, backed by Gemini:
 *   ask({ system, messages })            -> reply text (the help chat)
 *   extract({ prompt, schema, file })    -> an object matching `schema`, read from the file
 *                                           (file is { mimeType, data } or { text }, see aiExtract.js)
 * Returns null when no API key is set (the AI features are then hidden).
 * Tests pass their own { ask, extract } to createApp instead.
 */
export function defaultAssistant() {
  if (!config.geminiApiKey) return null;
  const ai = new GoogleGenAI({ apiKey: config.geminiApiKey });

  const ask = async ({ system, messages }) => {
    let response;
    try {
      response = await ai.models.generateContent({
        model: config.assistantModel,
        contents: messages.map((m) => ({ role: m.role === 'assistant' ? 'model' : 'user', parts: [{ text: m.content }] })),
        config: { systemInstruction: system, maxOutputTokens: 1000 },
      });
    } catch (error) {
      throw serviceError(error);
    }
    const text = (response.text || '').trim();
    return text || "Sorry, I can't help with that. Try asking about a RentEase page or feature.";
  };

  const extract = async ({ prompt, schema, file }) => {
    const part = file.text !== undefined
      ? { text: `--- FILE CONTENTS ---
${file.text}
--- END OF FILE ---` }
      : { inlineData: { mimeType: file.mimeType, data: file.data } };
    let response;
    try {
      response = await ai.models.generateContent({
        model: config.assistantModel,
        contents: [{ role: 'user', parts: [part, { text: prompt }] }],
        config: { responseMimeType: 'application/json', responseJsonSchema: schema, maxOutputTokens: 8000 },
      });
    } catch (error) {
      throw serviceError(error);
    }
    try {
      return JSON.parse(response.text || '');
    } catch {
      throw new AssistantError("The assistant couldn't read that file. Try a clearer image or a different file.", 422);
    }
  };

  return { ask, extract };
}
