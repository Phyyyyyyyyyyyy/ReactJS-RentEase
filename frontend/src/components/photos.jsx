import { useState } from 'react';
import { useFlash } from '../context/FlashContext';
import { api } from '../lib/api';
import Icon from './Icon';
import { BusyButton } from './ui';

/** The most photos a property can have (the server checks this too). */
export const MAX_PHOTOS = 10;
const MAX_BYTES = 5 * 1024 * 1024;
/** Photos are scaled down to this many pixels on the long side before uploading. */
const MAX_SIDE = 1920;

/**
 * A property's cover photo filling its box, or a plain placeholder when it has none.
 * `children` are laid over it (badges); give the box its size with `className`.
 */
export function PropertyCover({ src, className = '', children }) {
  return (
    <div className={`relative overflow-hidden bg-slate-100 ${className}`}>
      {src ? (
        <img src={src} alt="" loading="lazy" className="absolute inset-0 size-full object-cover" />
      ) : (
        <div className="absolute inset-0 grid place-items-center text-slate-400">
          <span className="grid justify-items-center gap-1 text-xs font-medium">
            <Icon name="image" size={26} />
            No photos yet
          </span>
        </div>
      )}
      {children}
    </div>
  );
}

/** A small pill laid over a photo. Dark and see-through, so it reads on any photo and in both themes. */
export function PhotoBadge({ className = '', children }) {
  return <span className={`rounded-full bg-black/55 px-2.5 py-1 text-xs font-semibold text-white backdrop-blur ${className}`}>{children}</span>;
}

/** Tenants: one large photo and a strip of thumbnails to switch it. */
export function PhotoGallery({ photos, name }) {
  const [index, setIndex] = useState(0);
  if (!photos.length) return null;
  const current = photos[Math.min(index, photos.length - 1)];
  return (
    <section className="grid gap-3">
      <a href={current.url} target="_blank" rel="noopener noreferrer" title="Open the full photo"
        className="block overflow-hidden rounded-2xl border border-line bg-slate-100">
        <img src={current.url} alt={`${name}, photo ${index + 1} of ${photos.length}`}
          className="block aspect-[16/9] max-h-[440px] w-full object-cover" />
      </a>
      {photos.length > 1 && (
        <div className="flex gap-2 overflow-x-auto pb-1">
          {photos.map((photo, i) => (
            <button key={photo.id} type="button" onClick={() => setIndex(i)} aria-label={`Show photo ${i + 1}`}
              aria-current={i === index || undefined}
              className={`shrink-0 cursor-pointer overflow-hidden rounded-lg border-2 bg-transparent p-0 ${i === index ? 'border-brand' : 'border-transparent opacity-75 hover:opacity-100'}`}>
              <img src={photo.url} alt="" loading="lazy" className="block h-14 w-20 object-cover" />
            </button>
          ))}
        </div>
      )}
    </section>
  );
}

/**
 * Scale a phone photo down before uploading: smaller files upload faster on mobile data
 * and stay under the 5 MB limit. Anything the browser can't decode is sent as it is
 * (the server then checks it).
 */
async function shrink(file) {
  if (!file.type.startsWith('image/') || file.type === 'image/gif') return file;
  try {
    const bitmap = await createImageBitmap(file, { imageOrientation: 'from-image' });
    const scale = Math.min(1, MAX_SIDE / Math.max(bitmap.width, bitmap.height));
    if (scale === 1 && file.size <= 1.5 * 1024 * 1024) {
      bitmap.close();
      return file;
    }
    const canvas = document.createElement('canvas');
    canvas.width = Math.round(bitmap.width * scale);
    canvas.height = Math.round(bitmap.height * scale);
    const context = canvas.getContext('2d');
    context.fillStyle = '#ffffff'; // transparent PNG areas become white, not black
    context.fillRect(0, 0, canvas.width, canvas.height);
    context.drawImage(bitmap, 0, 0, canvas.width, canvas.height);
    bitmap.close();
    const blob = await new Promise((resolve) => canvas.toBlob(resolve, 'image/jpeg', 0.85));
    if (!blob) return file;
    return new File([blob], `${file.name.replace(/\.[^.]+$/, '') || 'photo'}.jpg`, { type: 'image/jpeg' });
  } catch {
    return file;
  }
}

/**
 * Owners: the property's photos with "Make cover" and "Remove", and an "Add photos" picker
 * (several at once; they upload one after another). Managers see the photos only.
 */
export function PhotoManager({ propertyId, initialPhotos, canEdit }) {
  const [photos, setPhotos] = useState(initialPhotos);
  const [progress, setProgress] = useState(null); // "Uploading 2 of 4…"
  const [busyKey, setBusyKey] = useState(null);
  const { notify } = useFlash();
  const room = MAX_PHOTOS - photos.length;

  const add = async (event) => {
    const chosen = Array.from(event.target.files || []);
    event.target.value = ''; // picking the same file again still fires onChange
    if (!chosen.length) return;
    const files = chosen.slice(0, room);
    const problems = [];
    if (chosen.length > room) problems.push(`Only ${room} more photo${room === 1 ? '' : 's'} fit (${MAX_PHOTOS} at most), so the rest were skipped.`);
    let added = 0;
    for (let i = 0; i < files.length; i += 1) {
      setProgress(`Uploading ${i + 1} of ${files.length}…`);
      const file = await shrink(files[i]);
      if (file.size > MAX_BYTES) {
        problems.push(`${files[i].name} is larger than 5 MB.`);
        continue;
      }
      try {
        const form = new FormData();
        form.append('photo', file);
        const result = await api(`/owner/properties/${propertyId}/photos/`, { method: 'POST', body: form });
        setPhotos(result.photos);
        added += 1;
      } catch (error) {
        problems.push(`${files[i].name}: ${error.data?.errors?.photo?.[0] || error.message}`);
      }
    }
    setProgress(null);
    if (added) notify('success', `${added} photo${added === 1 ? '' : 's'} added.`);
    if (problems.length) notify('error', problems.join(' '));
  };

  const act = async (key, request) => {
    setBusyKey(key);
    try {
      const result = await request();
      setPhotos(result.photos);
      notify('success', result.message);
    } catch (error) {
      notify('error', error.message);
    } finally {
      setBusyKey(null);
    }
  };
  const makeCover = (photo) => act(`cover-${photo.id}`, () => api(`/owner/photos/${photo.id}/cover/`, { method: 'POST' }));
  const remove = (photo) => {
    if (!window.confirm('Remove this photo? Tenants will no longer see it.')) return;
    act(`remove-${photo.id}`, () => api(`/owner/photos/${photo.id}/`, { method: 'DELETE' }));
  };

  return (
    <section className="rounded-2xl border border-line bg-white">
      <div className="flex flex-wrap items-center justify-between gap-3 border-b border-slate-100 px-6 py-5">
        <div>
          <h2 className="m-0 text-lg font-bold text-slate-900">Photos</h2>
          <p className="m-0 mt-1 text-[13px] text-slate-500">
            {photos.length
              ? `${photos.length} of ${MAX_PHOTOS}. The first photo is the cover tenants see when browsing.`
              : 'Tenants choose from photos first. Add the outside, the rooms, the kitchen and the bathroom.'}
          </p>
        </div>
        {canEdit && (progress ? (
          <span className="text-sm font-semibold text-slate-500" role="status">{progress}</span>
        ) : room > 0 && (
          <label className="!flex cursor-pointer items-center gap-2 rounded-xl bg-brand px-4 py-2.5 text-sm font-bold text-white hover:bg-brand-dark">
            <Icon name="image" size={16} />Add photos
            <input type="file" accept="image/*" multiple onChange={add} className="sr-only" />
          </label>
        ))}
      </div>
      {photos.length > 0 ? (
        <div className="grid grid-cols-2 gap-3 p-5 sm:grid-cols-3 xl:grid-cols-4 2xl:grid-cols-5">
          {photos.map((photo, i) => (
            <figure key={photo.id} className="m-0 overflow-hidden rounded-xl border border-slate-200">
              <PropertyCover src={photo.url} className="aspect-[4/3]">
                {i === 0 && <PhotoBadge className="absolute left-2 top-2">Cover</PhotoBadge>}
              </PropertyCover>
              {canEdit && (
                <figcaption className="flex items-center justify-between gap-2 px-2 py-1.5">
                  {i > 0 ? (
                    <BusyButton type="button" busy={busyKey === `cover-${photo.id}`} busyText="…" disabled={busyKey !== null}
                      onClick={() => makeCover(photo)}
                      className="cursor-pointer whitespace-nowrap border-0 bg-transparent p-1 text-xs font-semibold text-brand hover:underline">
                      Make cover
                    </BusyButton>
                  ) : <span />}
                  <BusyButton type="button" busy={busyKey === `remove-${photo.id}`} busyText="…" disabled={busyKey !== null}
                    onClick={() => remove(photo)}
                    className="cursor-pointer whitespace-nowrap border-0 bg-transparent p-1 text-xs font-semibold text-red-700 hover:underline">
                    Remove
                  </BusyButton>
                </figcaption>
              )}
            </figure>
          ))}
        </div>
      ) : (
        <p className="m-0 px-6 py-8 text-center text-sm text-slate-500">
          {canEdit ? 'No photos yet. Properties with photos get more applications.' : 'The owner hasn’t added photos yet.'}
        </p>
      )}
    </section>
  );
}
