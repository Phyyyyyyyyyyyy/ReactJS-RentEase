import { useEffect, useState } from 'react';
import { asset } from '../lib/constants';
import AuthSlideshow from './AuthSlideshow';
import { ThemeToggle } from './ui';

/** True when the 3D logo may run: motion is welcome and the browser can start WebGL. */
function can3D() {
  if (window.matchMedia?.('(prefers-reduced-motion: reduce)').matches) return false;
  try {
    const gl = document.createElement('canvas').getContext('webgl2') || document.createElement('canvas').getContext('webgl');
    if (!gl) return false;
    gl.getExtension('WEBGL_lose_context')?.loseContext(); // only a test: give the context back
    return true;
  } catch {
    return false;
  }
}

/**
 * The Keyhouse logo above the hero copy. It starts as the still render and, when 3D can run,
 * swaps in the turning version. three.js is fetched here with a lazy import(), so only the
 * sign-in and register pages ever download it.
 */
function LogoEmblem() {
  const [Logo3D, setLogo3D] = useState(null);
  useEffect(() => {
    if (!can3D()) return undefined;
    let live = true;
    import('./Logo3D')
      .then((module) => { if (live) setLogo3D(() => module.default); })
      .catch(() => {}); // offline or blocked: keep the still image
    return () => { live = false; };
  }, []);
  return (
    <div className="auth-emblem" aria-hidden="true">
      {Logo3D ? <Logo3D /> : <img src={asset('brand/rentease-logo-3d.png')} alt="" width="1024" height="1024" draggable="false" />}
    </div>
  );
}

/** Two-column sign-in / register page: brand panel on the left, the form card on the right. */
export default function AuthLayout({ title, visualClass = '', visual, children }) {
  useEffect(() => {
    document.title = `${title} · RentEase`;
  }, [title]);

  return (
    <div className="auth-layout">
      <section className={`auth-visual has-photos ${visualClass}`}>
        <AuthSlideshow />
        <div className="auth-visual-inner">
          <img className="auth-logo auth-logo-light" src={asset('brand/rentease-logo.svg')} alt="RentEase" width="163" height="40" />
          <img className="auth-logo auth-logo-dark" src={asset('brand/rentease-logo-white.svg')} alt="RentEase" width="163" height="40" />
          <LogoEmblem />
          {visual}
        </div>
      </section>
      <section className="auth-form-side">
        <ThemeToggle className="auth-theme-toggle" />
        {children}
      </section>
    </div>
  );
}
