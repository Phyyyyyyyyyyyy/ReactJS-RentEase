import { useEffect, useState } from 'react';
import { api } from '../lib/api';

let request = null; // asked once per page load, shared by every component

/** True when the server has the AI features set up (GEMINI_API_KEY), so their buttons can show. */
export function useAssistantEnabled() {
  const [enabled, setEnabled] = useState(false);
  useEffect(() => {
    let active = true;
    request ??= api('/assistant/').then((data) => Boolean(data?.enabled)).catch(() => {
      request = null; // try again next time (e.g. the server was restarting)
      return false;
    });
    request.then((value) => active && setEnabled(value));
    return () => { active = false; };
  }, []);
  return enabled;
}
