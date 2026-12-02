/**
 * AI features API:
 *   /assistant/                      help chat with role-aware answers (any signed-in user)
 *   /assistant/property-draft/       owner: read a listing (photo, PDF, Excel, text) into a property-and-units draft
 *   /assistant/gcash-receipt/:id/    tenant: read a GCash receipt screenshot for a payment
 * None of these save anything; they only answer or fill in forms.
 */
import { Router } from 'express';
import {
  cleanPropertyDraft, cleanReceipt, MAX_AI_FILE_BYTES, PROPERTY_PROMPT, PROPERTY_SCHEMA, readableFile,
  RECEIPT_PROMPT, RECEIPT_SCHEMA,
} from '../aiExtract.js';
import { accountSummary, AssistantError, systemPrompt } from '../assistant.js';
import { tenanciesFor } from '../billing.js';
import { endpoint, fail, formErrors, notFound } from '../lib/http.js';
import { minutes, RateLimiter } from '../lib/rateLimit.js';
import { acceptsGcash } from '../users.js';
import { referenceInUse } from './payments.js';

const MAX_TURNS = 10;      // only the latest messages are sent
const MAX_LENGTH = 1000;   // characters per message

export const DEFAULT_AI_LIMITS = {
  chat: { limit: 20, windowMs: 60 * 60_000 },   // questions per user per hour
  files: { limit: 10, windowMs: 60 * 60_000 },  // files read per user per hour
};

/** `assistant` is { ask, extract } (see defaultAssistant), or null when no API key is set. */
export default function assistantRoutes(db, { assistant, limits = DEFAULT_AI_LIMITS }) {
  const router = Router();
  const chatLimiter = new RateLimiter(limits.chat);
  const fileLimiter = new RateLimiter(limits.files);

  const requireAssistant = () => {
    if (!assistant) throw fail('The assistant is not set up on this server.', 503);
  };

  const throttle = (limiter, req, what) => {
    const key = `user:${req.user.id}`;
    const wait = limiter.retryAfter(key);
    if (wait) throw fail(`You've ${what} a lot recently. Please try again in ${minutes(wait)}.`, 429);
    limiter.hit(key);
  };

  /** Run an AI call, turning service problems into a normal error response. */
  const run = async (call) => {
    try {
      return await call();
    } catch (error) {
      if (error instanceof AssistantError) throw fail(error.message, error.status);
      throw error;
    }
  };

  /** The uploaded file in `field`, ready to send to the AI; a form error if it's missing or unsupported. */
  const uploadedFile = async (req, field, { allowDocuments, kinds }) => {
    const file = req.filesByField[field];
    if (!file || !file.size) throw formErrors({ [field]: ['Choose a file.'] });
    if (file.size > MAX_AI_FILE_BYTES) throw formErrors({ [field]: ['The file must be 5 MB or smaller.'] });
    const readable = await readableFile(file, { allowDocuments });
    if (readable?.error) throw formErrors({ [field]: [readable.error] });
    if (!readable) throw formErrors({ [field]: [`Upload ${kinds}.`] });
    return readable;
  };

  endpoint(router, '/assistant/', {
    GET: async () => ({ enabled: Boolean(assistant) }),

    POST: async (req) => {
      requireAssistant();
      const raw = Array.isArray(req.body.messages) ? req.body.messages.slice(-MAX_TURNS) : [];
      const messages = raw.map((m) => ({
        role: m?.role === 'assistant' ? 'assistant' : 'user',
        content: typeof m?.content === 'string' ? m.content.trim() : '',
      }));
      while (messages.length && messages[0].role !== 'user') messages.shift(); // must start with the user
      if (!messages.length || messages.at(-1).role !== 'user') throw fail('Please type a question.');
      if (messages.some((m) => !m.content)) throw fail('Please type a question.');
      if (messages.some((m) => m.content.length > MAX_LENGTH)) {
        throw fail(`Please keep each message under ${MAX_LENGTH} characters.`);
      }
      throttle(chatLimiter, req, 'asked');
      const system = systemPrompt(req.user, await accountSummary(db, req.user));
      return { reply: await run(() => assistant.ask({ system, messages })) };
    },
  });

  // Owner uploads a flyer, listing PDF or notes; gets back a draft to review before saving.
  endpoint(router, '/assistant/property-draft/', {
    roles: ['owner'],
    uploads: true,
    POST: async (req) => {
      requireAssistant();
      const file = await uploadedFile(req, 'file', {
        allowDocuments: true, kinds: 'a photo (JPG, PNG or WebP), a PDF, an Excel file (.xlsx), or a text file (.txt or .csv)',
      });
      throttle(fileLimiter, req, 'read files');
      const raw = await run(() => assistant.extract({ prompt: PROPERTY_PROMPT, schema: PROPERTY_SCHEMA, file }));
      const draft = cleanPropertyDraft(raw);
      const empty = !draft.property.name && !draft.property.address && !draft.units.length;
      return {
        draft,
        message: empty
          ? "Couldn't find property details in that file. Try a clearer photo, or fill in the form yourself."
          : `Read ${draft.units.length} unit${draft.units.length === 1 ? '' : 's'}. Check everything before saving.`,
      };
    },
  });

  // Tenant uploads a GCash receipt screenshot for one of their tenancies; gets back the form values.
  endpoint(router, '/assistant/gcash-receipt/:id/', {
    roles: ['tenant'],
    uploads: true,
    POST: async (req) => {
      requireAssistant();
      const tenancyId = Number(req.params.id);
      const [tenancy] = Number.isSafeInteger(tenancyId)
        ? await tenanciesFor(db, { tenantId: req.user.id, id: tenancyId }) : [];
      if (!tenancy) throw notFound();
      if (!acceptsGcash(tenancy.owner)) throw fail('Your owner has not set up GCash yet.');
      const file = await uploadedFile(req, 'proof', { allowDocuments: false, kinds: 'a screenshot (JPG, PNG or WebP)' });
      throttle(fileLimiter, req, 'read files');
      const raw = await run(() => assistant.extract({ prompt: RECEIPT_PROMPT, schema: RECEIPT_SCHEMA, file }));
      const { fields, warnings } = cleanReceipt(raw, { ownerNumber: tenancy.owner.gcash_number });
      if (fields.reference_number && await referenceInUse(db, fields.reference_number)) {
        warnings.push('This reference number has already been submitted.');
      }
      return { fields, warnings };
    },
  });

  return router;
}
