import { useEffect, useState } from 'react';
import { asset } from '../lib/constants';

/** Photos behind the sign-in / register brand panel (Unsplash), in public/auth. */
const IMAGES = [1, 2, 3, 4, 5, 6].map((n) => asset(`auth/house${n}.webp`));
const SLIDE_MS = 6000;

/**
 * Slow cross-fading photos under the brand panel's copy. The CSS blurs them and lays a deep
 * teal wash on top so the text stays readable. Each photo is fetched just before its turn
 * rather than all at once, and with reduced motion on, the first photo simply stays put.
 */
export default function AuthSlideshow() {
  const [{ index, loaded }, setShow] = useState({ index: 0, loaded: 2 });

  useEffect(() => {
    if (window.matchMedia?.('(prefers-reduced-motion: reduce)').matches) return undefined;
    const timer = setInterval(() => setShow(({ index: current, loaded: count }) => {
      const next = (current + 1) % IMAGES.length;
      return { index: next, loaded: Math.max(count, Math.min(next + 2, IMAGES.length)) };
    }), SLIDE_MS);
    return () => clearInterval(timer);
  }, []);

  return (
    <div className="auth-slideshow" aria-hidden="true">
      {IMAGES.map((src, i) => (
        <div
          key={src}
          className={`slide${i === index ? ' active' : ''}`}
          style={i < loaded ? { backgroundImage: `url("${src}")` } : undefined}
        />
      ))}
      <div className="slide-overlay" />
    </div>
  );
}
