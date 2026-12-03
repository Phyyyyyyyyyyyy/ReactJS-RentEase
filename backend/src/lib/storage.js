/**
 * Where uploaded images (profile photos, GCash QR codes, payment screenshots) are kept.
 *
 *   diskStorage(dir)       files in a folder (backend/media). Fine locally, but on Render the
 *                          disk is wiped on every restart and deploy, so images disappear there.
 *   supabaseStorage(...)   a private Supabase Storage bucket, which keeps them. Used when
 *                          SUPABASE_URL and SUPABASE_SERVICE_KEY are set.
 *
 * Both store a file as "<folder>/<name>.<type>" and serve it at /media/<folder>/<name>.<type>
 * (see fileUrl in files.js), so the paths saved in the database work with either one.
 */
import { randomBytes } from 'node:crypto';
import { mkdir, unlink, writeFile } from 'node:fs/promises';
import path from 'node:path';
import express from 'express';
import { createClient } from '@supabase/supabase-js';
import { imageType } from './files.js';

const CONTENT_TYPES = { jpg: 'image/jpeg', png: 'image/png', gif: 'image/gif', webp: 'image/webp', bmp: 'image/bmp' };
// Only names this app creates: a lowercase folder, then letters, digits, _ and -, then an image type.
const SAFE_PATH = /^[a-z_]+\/[\w-]+\.(jpg|png|gif|webp|bmp)$/;

/** A new unique path for an uploaded image, with the extension of its real type. */
function newPath(folder, file) {
  const type = imageType(file);
  const base = path.parse(file.originalname || 'image').name.replace(/[^\w-]+/g, '_').slice(0, 60) || 'image';
  return { relative: `${folder}/${base}_${randomBytes(4).toString('hex')}.${type}`, type };
}

/** Images kept in a folder on this computer. */
export function diskStorage(dir) {
  return {
    kind: 'disk',
    async save(folder, file) {
      const { relative } = newPath(folder, file);
      await mkdir(path.join(dir, folder), { recursive: true });
      await writeFile(path.join(dir, relative), file.buffer);
      return relative;
    },
    async remove(relative) {
      if (!relative) return;
      try {
        await unlink(path.join(dir, relative));
      } catch {
        // already gone
      }
    },
    /** Express handler for /media. Missing files and blocked paths (like /media/../) are a plain 404. */
    serve() {
      const router = express.Router();
      router.use(express.static(dir, { index: false, dotfiles: 'deny', fallthrough: false }));
      router.use((error, req, res, next) => { // eslint-disable-line no-unused-vars
        res.status(404).type('text').send('Not found');
      });
      return router;
    },
  };
}

/** Images kept in a private Supabase Storage bucket (created on first use if it doesn't exist). */
export function supabaseStorage({ url, key, bucket, fetch }) {
  const client = createClient(url, key, {
    auth: { persistSession: false, autoRefreshToken: false },
    ...(fetch && { global: { fetch } }), // tests pass a fake server
  });
  const files = () => client.storage.from(bucket);
  let ready = null;

  /** Make sure the bucket exists and is private. Runs once; tried again after a failure. */
  const ensureBucket = () => {
    ready ??= (async () => {
      const { data } = await client.storage.getBucket(bucket);
      if (data) {
        if (data.public) console.warn(`Supabase Storage bucket "${bucket}" is public. Make it private in the Supabase dashboard.`);
        return;
      }
      const { error } = await client.storage.createBucket(bucket, { public: false, fileSizeLimit: '10MB' });
      if (error && !/already exists/i.test(error.message)) throw error;
    })().catch((error) => {
      ready = null;
      throw error;
    });
    return ready;
  };

  return {
    kind: 'supabase',
    async save(folder, file) {
      await ensureBucket();
      const { relative, type } = newPath(folder, file);
      const { error } = await files().upload(relative, file.buffer, { contentType: CONTENT_TYPES[type], upsert: false });
      if (error) throw new Error(`Could not upload the image to Supabase Storage: ${error.message}`);
      return relative;
    },
    async remove(relative) {
      if (!relative || !SAFE_PATH.test(relative)) return;
      const { error } = await files().remove([relative]);
      if (error) console.error(`Could not delete ${relative} from Supabase Storage: ${error.message}`);
    },
    /** Express handler for /media: fetches the image from the private bucket and sends it. */
    serve() {
      return async (req, res) => {
        const relative = decodeURIComponent(req.path.replace(/^\/+/, ''));
        if (!SAFE_PATH.test(relative)) {
          res.status(404).type('text').send('Not found');
          return;
        }
        const { data, error } = await files().download(relative);
        if (error || !data) {
          if (error && error.status !== 400 && error.status !== 404) {
            console.error(`Could not load ${relative} from Supabase Storage: ${error.message}`);
          }
          res.status(404).type('text').send('Not found');
          return;
        }
        res.set({
          'Content-Type': CONTENT_TYPES[relative.split('.').pop()],
          // Each upload gets a new random name, so a file never changes: browsers may keep it.
          'Cache-Control': 'private, max-age=604800, immutable',
        });
        res.send(Buffer.from(await data.arrayBuffer()));
      };
    },
  };
}
