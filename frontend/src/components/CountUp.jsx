import { useEffect, useRef, useState } from 'react';

const reduceMotion = () => typeof window !== 'undefined' && window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;

/**
 * A number that counts up to its value (and glides to a new value when it changes),
 * e.g. money totals after a payment is confirmed. `format` turns the number into text.
 */
export default function CountUp({ value, format = (n) => String(Math.round(n)), duration = 650 }) {
  const target = Number(value) || 0;
  const [shown, setShown] = useState(reduceMotion() ? target : 0);
  const from = useRef(shown);

  useEffect(() => {
    if (reduceMotion()) {
      setShown(target);
      return undefined;
    }
    const start = performance.now();
    const begin = from.current;
    let frame;
    const step = (now) => {
      const t = Math.min(1, (now - start) / duration);
      const eased = 1 - (1 - t) ** 3; // ease-out
      // On the last frame use the target itself: begin + (target - begin) can be off by a
      // rounding error (4500.700000000001), which would then show as a rounded ₱4,501.
      const next = t >= 1 ? target : begin + (target - begin) * eased;
      from.current = next;
      setShown(next);
      if (t < 1) frame = requestAnimationFrame(step);
    };
    frame = requestAnimationFrame(step);
    return () => cancelAnimationFrame(frame);
  }, [target, duration]);

  // Whole numbers while counting, the exact value at the end (keeps centavos right).
  const done = shown === target;
  return <span className="tabular-nums">{format(done ? target : Math.round(shown))}</span>;
}
