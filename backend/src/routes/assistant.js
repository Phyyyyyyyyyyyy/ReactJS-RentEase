/** Help assistant API: role-aware answers about how to use RentEase. Any signed-in user. */
import { Router } from 'express';
import { accountSummary, AssistantError, systemPrompt } from '../assistant.js';
import { endpoint, fail } from '../lib/http.js';
import { minutes, RateLimiter } from '../lib/rateLimit.js';

const MAX_TURNS = 10;      // only the latest messages are sent
const MAX_LENGTH = 1000;   // characters per message

/** `ask` is the function that calls Gemini, or null when no API key is set. */
export default function assistantRoutes(db, { ask, limit = { limit: 20, windowMs: 60 * 60_000 } }) {
  const router = Router();
  const limiter = new RateLimiter(limit);

  endpoint(router, '/assistant/', {
    GET: async () => ({ enabled: Boolean(ask) }),

    POST: async (req) => {
      if (!ask) throw fail('The assistant is not set up on this server.', 503);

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

      const key = `user:${req.user.id}`;
      const wait = limiter.retryAfter(key);
      if (wait) throw fail(`You've asked a lot of questions. Please try again in ${minutes(wait)}.`, 429);
      limiter.hit(key);

      const system = systemPrompt(req.user, await accountSummary(db, req.user));
      try {
        return { reply: await ask({ system, messages }) };
      } catch (error) {
        if (error instanceof AssistantError) throw fail(error.message, error.status);
        throw error;
      }
    },
  });

  return router;
}
