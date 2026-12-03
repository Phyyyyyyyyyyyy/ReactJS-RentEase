import { useEffect, useRef, useState } from 'react';
import { WebGLRenderer } from 'three';
import { asset } from '../lib/constants';
import { createLogoScene, STILL_TIME, swayAt } from './logo3dScene';

/**
 * The 3D Keyhouse logo, slowly swaying. Drag it to turn it yourself; let go and it drifts
 * back into its sway. Loaded with a lazy import() by AuthLayout (sign-in and register only),
 * which shows the still PNG of the same scene instead when the device asks for reduced
 * motion or has no WebGL.
 */
export default function Logo3D() {
  const wrap = useRef(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    const box = wrap.current;
    let renderer;
    try {
      renderer = new WebGLRenderer({ antialias: true, alpha: true });
    } catch {
      setFailed(true);
      return undefined;
    }
    const { scene, camera, logo, dispose } = createLogoScene();
    renderer.setClearColor(0x000000, 0);
    renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2));
    box.appendChild(renderer.domElement);

    const resize = () => {
      const { width, height } = box.getBoundingClientRect();
      if (!width || !height) return;
      renderer.setSize(width, height, false);
      camera.aspect = width / height;
      camera.updateProjectionMatrix();
    };
    resize();
    const sizes = new ResizeObserver(resize);
    sizes.observe(box);

    // Only draw while the logo is on screen.
    let visible = true;
    const seen = new IntersectionObserver(([entry]) => { visible = entry.isIntersecting; });
    seen.observe(box);

    // Dragging takes over the rotation; after release it eases back to the sway.
    const rot = { ...swayAt(STILL_TIME) };
    let drag = null; // { x, y, rx, ry } where the pointer went down
    let follow = 1; // 1 = following the sway, 0 = just released (eases up to 1)
    const canvas = renderer.domElement;
    const onDown = (e) => {
      drag = { x: e.clientX, y: e.clientY, rx: rot.x, ry: rot.y };
      canvas.setPointerCapture(e.pointerId);
    };
    const onMove = (e) => {
      if (!drag) return;
      rot.y = drag.ry + (e.clientX - drag.x) * 0.012;
      rot.x = Math.max(-1.1, Math.min(0.9, drag.rx + (e.clientY - drag.y) * 0.012));
    };
    const onUp = () => {
      if (!drag) return;
      drag = null;
      follow = 0;
    };
    canvas.addEventListener('pointerdown', onDown);
    canvas.addEventListener('pointermove', onMove);
    canvas.addEventListener('pointerup', onUp);
    canvas.addEventListener('pointercancel', onUp);

    const start = performance.now() - STILL_TIME * 1000; // continue from the still image's pose
    let frame;
    const tick = (now) => {
      frame = requestAnimationFrame(tick);
      if (!visible) return;
      if (!drag) {
        const sway = swayAt((now - start) / 1000);
        follow = Math.min(1, follow + 0.012);
        const k = 0.04 + 0.96 * follow ** 3; // slow at first, then locked onto the sway
        rot.x += (sway.x - rot.x) * k;
        rot.y += (sway.y - rot.y) * k;
      }
      logo.rotation.set(rot.x, rot.y, 0);
      renderer.render(scene, camera);
    };
    frame = requestAnimationFrame(tick);

    return () => {
      cancelAnimationFrame(frame);
      sizes.disconnect();
      seen.disconnect();
      canvas.removeEventListener('pointerdown', onDown);
      canvas.removeEventListener('pointermove', onMove);
      canvas.removeEventListener('pointerup', onUp);
      canvas.removeEventListener('pointercancel', onUp);
      dispose();
      renderer.dispose();
      canvas.remove();
    };
  }, []);

  // The still render of this same scene, if WebGL couldn't start after all.
  if (failed) return <img src={asset('brand/rentease-logo-3d.png')} alt="" width="1024" height="1024" draggable="false" />;
  return <div ref={wrap} className="logo-3d" />;
}
