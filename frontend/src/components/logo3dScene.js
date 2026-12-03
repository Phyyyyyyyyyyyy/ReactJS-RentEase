/*
 * The 3D "Keyhouse" logo as a three.js scene: a teal rounded tile, a white house outline and
 * an amber keyhole door. Built from the flat logo's SVG coordinates (64x64 viewBox), mapped
 * to (x - 32, 32 - y) so the tile is centred on the origin.
 *
 * Used by Logo3D.jsx (the turning logo on the sign-in and register pages) and by the one-off
 * page that rendered public/brand/rentease-logo-3d.png and rentease-app-icon-3d.png, so the
 * still images are this exact scene. Only reached through a lazy import(), so other pages
 * never load three.js.
 */
import {
  AmbientLight, BoxGeometry, CylinderGeometry, DirectionalLight, ExtrudeGeometry, Group,
  Mesh, MeshStandardMaterial, PerspectiveCamera, Scene, Shape, Vector2,
} from 'three';

const svg = (x, y) => new Vector2(x - 32, 32 - y);

/** The two white strokes of the flat logo: the roof (M14 33 L32 17 L50 33) and the walls (M19 30 V49 H45 V30). */
const HOUSE_LINES = [
  [[14, 33], [32, 17], [50, 33]],
  [[19, 30], [19, 49], [45, 49], [45, 30]],
];
const STROKE = 5; // stroke width in the SVG
const HOUSE_DEPTH = 6; // how far the house stands out of the tile
const KEY_DEPTH = 7;

function roundedSquare(size, r) {
  const h = size / 2;
  const s = new Shape();
  s.moveTo(-h + r, -h);
  s.lineTo(h - r, -h);
  s.absarc(h - r, -h + r, r, -Math.PI / 2, 0, false);
  s.lineTo(h, h - r);
  s.absarc(h - r, h - r, r, 0, Math.PI / 2, false);
  s.lineTo(-h + r, h);
  s.absarc(-h + r, h - r, r, Math.PI / 2, Math.PI, false);
  s.lineTo(-h, -h + r);
  s.absarc(-h + r, -h + r, r, Math.PI, Math.PI * 1.5, false);
  return s;
}

/** A cylinder standing out of the tile (its axis along z). */
function disc(radius, depth, segments = 40) {
  return new CylinderGeometry(radius, radius, depth, segments).rotateX(Math.PI / 2);
}

/**
 * Builds the logo. Returns `logo` (the group to rotate), `scene`, `camera` (fov 30 at z 200)
 * and `dispose()`, which frees every geometry and material.
 */
export function createLogoScene(aspect = 1) {
  const geometries = [];
  const keep = (g) => { geometries.push(g); return g; };

  const teal = new MeshStandardMaterial({ color: 0x0f4c5c, roughness: 0.42, metalness: 0.12 });
  const white = new MeshStandardMaterial({ color: 0xffffff, roughness: 0.32 });
  const amber = new MeshStandardMaterial({
    color: 0xf2a541, roughness: 0.28, metalness: 0.25, emissive: 0x5a3300, emissiveIntensity: 0.22,
  });

  const logo = new Group();

  // Tile: 64x64, corner radius 14, with a soft bevel. Its front face ends at z = 0.
  const tile = keep(new ExtrudeGeometry(roundedSquare(64, 14), {
    depth: 8, bevelEnabled: true, bevelThickness: 2, bevelSize: 2, bevelSegments: 5, curveSegments: 32,
  }).translate(0, 0, -10));
  logo.add(new Mesh(tile, teal));

  // House: each straight stroke is a box; a cylinder at every point gives the round caps and joins.
  const cap = keep(disc(STROKE / 2, HOUSE_DEPTH, 32));
  for (const line of HOUSE_LINES) {
    const pts = line.map(([x, y]) => svg(x, y));
    pts.forEach((p, i) => {
      const dot = new Mesh(cap, white);
      dot.position.set(p.x, p.y, HOUSE_DEPTH / 2);
      logo.add(dot);
      const next = pts[i + 1];
      if (!next) return;
      const d = next.clone().sub(p);
      const bar = new Mesh(keep(new BoxGeometry(d.length(), STROKE, HOUSE_DEPTH)), white);
      bar.position.set((p.x + next.x) / 2, (p.y + next.y) / 2, HOUSE_DEPTH / 2);
      bar.rotation.z = Math.atan2(d.y, d.x);
      logo.add(bar);
    });
  }

  // Keyhole door: a circle (cx 32, cy 36, r 4.5) over a trapezoid (M29.5 38 L28 46 H36 L34.5 38 Z).
  const knob = new Mesh(keep(disc(4.5, KEY_DEPTH, 48)), amber);
  const c = svg(32, 36);
  knob.position.set(c.x, c.y, KEY_DEPTH / 2);
  logo.add(knob);
  const slot = new Shape([svg(29.5, 38), svg(28, 46), svg(36, 46), svg(34.5, 38)]);
  logo.add(new Mesh(keep(new ExtrudeGeometry(slot, { depth: KEY_DEPTH, bevelEnabled: false })), amber));

  // Light intensities are the approved values (ambient .5, key .95, warm .55, mint rim .25) in
  // three's classic light units. Current three.js uses physical units, which are π times
  // dimmer for the same number, so each one is multiplied by π to keep the approved look.
  const scene = new Scene();
  scene.add(logo);
  scene.add(new AmbientLight(0xffffff, 0.5 * Math.PI));
  const key = new DirectionalLight(0xffffff, 0.95 * Math.PI);
  key.position.set(-70, 90, 120);
  const warm = new DirectionalLight(0xffe2b0, 0.55 * Math.PI);
  warm.position.set(90, -50, 60);
  const rim = new DirectionalLight(0x9fe1cb, 0.25 * Math.PI);
  rim.position.set(0, -80, -60);
  scene.add(key, warm, rim);

  const camera = new PerspectiveCamera(30, aspect, 1, 1000);
  camera.position.set(0, 0, 200);

  const dispose = () => {
    geometries.forEach((g) => g.dispose());
    [teal, white, amber].forEach((m) => m.dispose());
  };
  return { scene, camera, logo, dispose };
}

/**
 * The moment of the sway that public/brand/rentease-logo-3d.png shows (a three-quarter turn).
 * The live logo starts its clock here, so swapping the still for the 3D canvas doesn't jump.
 */
export const STILL_TIME = 1.45;

/** The resting sway at time t (seconds): a slow turn left and right with a gentle nod. */
export function swayAt(t) {
  return { x: -0.2 + 0.08 * Math.sin(0.45 * t), y: 0.55 * Math.sin(0.6 * t) };
}
