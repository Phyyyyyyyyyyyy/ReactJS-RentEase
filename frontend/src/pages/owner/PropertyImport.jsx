import { useRef, useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { usePageTitle } from '../../components/AppLayout';
import Icon from '../../components/Icon';
import { AiDisclaimer, BackLink, BusyButton, Field, FormErrors } from '../../components/ui';
import { useFlash } from '../../context/FlashContext';
import { api, toFormData } from '../../lib/api';
import { PROPERTY_TYPES } from '../../lib/constants';

let nextKey = 1;
const newUnit = (values = {}) => ({
  key: nextKey++, name: '', bedrooms: '0', bathrooms: '1', floor_area: '0', monthly_rent: '', ...values,
  saved: false, errors: {},
});

/**
 * /owner/properties/import: the owner uploads a flyer, listing PDF, spreadsheet or notes, the AI fills
 * in the property and its units, and the owner checks everything before saving. Saving
 * uses the normal property and unit endpoints, so every value is validated as usual.
 */
export default function PropertyImport() {
  usePageTitle('My Properties', 'Create property from a file');
  const [draft, setDraft] = useState(null);
  return draft
    ? <Review draft={draft} onRestart={() => setDraft(null)} />
    : <Upload onDraft={setDraft} />;
}

function Upload({ onDraft }) {
  const { notify } = useFlash();
  const [file, setFile] = useState(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  const onSubmit = async (e) => {
    e.preventDefault();
    if (busy) return;
    if (!file) { setError('Choose a file.'); return; }
    setBusy(true);
    setError('');
    try {
      const data = await api('/assistant/property-draft/', { method: 'POST', body: toFormData({ file }) });
      notify('info', data.message);
      onDraft(data.draft);
    } catch (err) {
      setError(err.data?.errors?.file?.[0] || err.message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="page-stack narrow-page">
      <BackLink to="/owner/properties">My properties</BackLink>
      <div className="page-heading">
        <div>
          <span className="eyebrow">My properties · AI</span>
          <h1>Create a property from a file</h1>
          <p>Upload a photo of a flyer or listing, a PDF, or an Excel, CSV or text file with your units and rents.
            The assistant fills in the form, and you check it before anything is saved.</p>
        </div>
      </div>
      <section className="panel">
        <form className="form-stack p-6" onSubmit={onSubmit} noValidate>
          <AiDisclaimer>
            The assistant can misread or miss details, especially in blurry photos or messy spreadsheets.
            You'll review everything before it's saved.
          </AiDisclaimer>
          <Field label="Listing file" help="JPG, PNG, WebP, PDF, Excel (.xlsx), TXT or CSV, up to 5 MB." error={error ? [error] : undefined}>
            <input type="file" accept="image/jpeg,image/png,image/webp,application/pdf,.xlsx,.xls,.txt,.csv,.md"
              onChange={(e) => { setFile(e.target.files[0] || null); setError(''); }} />
          </Field>
          <div className="form-actions">
            <Link className="secondary-button" to="/owner/properties/new">Fill in by hand instead</Link>
            <BusyButton className="primary-button" busy={busy} busyText="Reading file…">Read with AI</BusyButton>
          </div>
        </form>
      </section>
    </div>
  );
}

function Review({ draft, onRestart }) {
  const { flash, notify } = useFlash();
  const navigate = useNavigate();
  const [property, setProperty] = useState(draft.property);
  const [propertyErrors, setPropertyErrors] = useState({});
  const [savedProperty, setSavedProperty] = useState(null);
  const [units, setUnits] = useState(() => draft.units.map((u) => newUnit(u)));
  const [busy, setBusy] = useState(false);
  const inFlight = useRef(false);

  const bindProperty = (name) => ({
    name,
    value: property[name] ?? '',
    disabled: Boolean(savedProperty),
    onChange: (e) => setProperty((p) => ({ ...p, [name]: e.target.value })),
  });
  const setUnit = (key, name, value) => setUnits((list) => list.map((u) => (u.key === key ? { ...u, [name]: value } : u)));
  const removeUnit = (key) => setUnits((list) => list.filter((u) => u.key !== key));

  const onSave = async (e) => {
    e.preventDefault();
    if (inFlight.current) return;
    inFlight.current = true;
    setBusy(true);
    try {
      // 1. The property (once; after that only the units that still need saving are sent).
      let saved = savedProperty;
      if (!saved) {
        try {
          saved = (await api('/owner/properties/', { method: 'POST', body: property })).property;
          setSavedProperty(saved);
          setPropertyErrors({});
        } catch (err) {
          setPropertyErrors(err.data?.errors || {});
          notify('error', err.message);
          return;
        }
      }
      // 2. Each unit, as a vacant unit for rent paid monthly.
      let failed = 0;
      const results = [...units];
      for (let i = 0; i < results.length; i += 1) {
        const u = results[i];
        if (u.saved) continue;
        const body = {
          name: u.name, bedrooms: u.bedrooms, bathrooms: u.bathrooms, floor_area: u.floor_area,
          monthly_rent: u.monthly_rent, status: 'vacant', listing_type: 'rent', payment_interval_months: '1',
        };
        try {
          await api(`/owner/properties/${saved.id}/units/`, { method: 'POST', body });
          results[i] = { ...u, saved: true, errors: {} };
        } catch (err) {
          failed += 1;
          results[i] = { ...u, errors: err.data?.errors || { non_field_errors: [err.message] } };
        }
      }
      setUnits(results);
      if (failed) {
        notify('error', `${saved.name} was saved, but ${failed} unit${failed === 1 ? '' : 's'} need fixing. Correct them and save again.`);
        return;
      }
      const added = results.length;
      flash('success', `${saved.name} created${added ? ` with ${added} unit${added === 1 ? '' : 's'}` : ''}.`);
      navigate(`/owner/properties/${saved.id}`);
    } finally {
      inFlight.current = false;
      setBusy(false);
    }
  };

  const pending = units.filter((u) => !u.saved).length;

  return (
    <div className="page-stack">
      <BackLink to="/owner/properties">My properties</BackLink>
      <div className="page-heading">
        <div>
          <span className="eyebrow">My properties · AI draft</span>
          <h1>Check the details</h1>
          <p>The assistant filled this in from your file. Compare it with your file before saving.</p>
        </div>
      </div>
      <AiDisclaimer>
        AI can misread names, numbers and rents, or leave units out. Check every field, especially each unit's
        <strong> monthly rent</strong>, against your file before you click Create. Tenants will see and pay these amounts.
      </AiDisclaimer>

      <form className="grid gap-6" onSubmit={onSave} noValidate>
        <section className="panel">
          <div className="form-stack p-6">
            <div className="flex items-center justify-between gap-3">
              <h2 className="m-0 text-base font-bold">Property</h2>
              {savedProperty && <span className="ai-saved-pill"><Icon name="check" size={14} />Saved</span>}
            </div>
            <FormErrors errors={propertyErrors} />
            <div className="form-grid two">
              <Field label="Name" error={propertyErrors.name}><input {...bindProperty('name')} maxLength={150} /></Field>
              <Field label="Type" error={propertyErrors.property_type}>
                <select {...bindProperty('property_type')}>
                  <option value="">---------</option>
                  {PROPERTY_TYPES.map(([value, label]) => <option key={value} value={value}>{label}</option>)}
                </select>
              </Field>
            </div>
            <div className="form-grid two">
              <Field label="Address" error={propertyErrors.address}><input {...bindProperty('address')} maxLength={255} /></Field>
              <Field label="City" error={propertyErrors.city}><input {...bindProperty('city')} maxLength={100} /></Field>
            </div>
            <Field label="Description" optional error={propertyErrors.description}>
              <textarea {...bindProperty('description')} rows={3} />
            </Field>
            <Field label="Amenities" optional help="Separate amenities with commas." error={propertyErrors.amenities}>
              <input {...bindProperty('amenities')} maxLength={255} />
            </Field>
          </div>
        </section>

        <section className="panel">
          <div className="form-stack p-6">
            <div className="flex flex-wrap items-center justify-between gap-3">
              <div>
                <h2 className="m-0 text-base font-bold">Units ({units.length})</h2>
                <p className="m-0 mt-1 text-xs text-slate-500">Added as vacant units for rent, paid monthly. You can change rent-to-own and payment terms later.</p>
              </div>
              <button type="button" className="secondary-button compact cursor-pointer" onClick={() => setUnits((l) => [...l, newUnit()])}>
                + Add a unit
              </button>
            </div>
            {units.length === 0 && <p className="m-0 text-sm text-slate-500">No units found in the file. Add them here or later.</p>}
            <div className="ai-unit-list">
              {units.map((u) => (
                <div key={u.key} className={`ai-unit-row${u.saved ? ' is-saved' : ''}`}>
                  <Field label="Name" error={u.errors.name}>
                    <input value={u.name} disabled={u.saved} maxLength={100} onChange={(e) => setUnit(u.key, 'name', e.target.value)} />
                  </Field>
                  <Field label="Bedrooms" error={u.errors.bedrooms}>
                    <input type="number" min="0" value={u.bedrooms} disabled={u.saved} onChange={(e) => setUnit(u.key, 'bedrooms', e.target.value)} />
                  </Field>
                  <Field label="Bathrooms" error={u.errors.bathrooms}>
                    <input type="number" min="0" value={u.bathrooms} disabled={u.saved} onChange={(e) => setUnit(u.key, 'bathrooms', e.target.value)} />
                  </Field>
                  <Field label="Floor area (m²)" error={u.errors.floor_area}>
                    <input type="number" min="0" value={u.floor_area} disabled={u.saved} onChange={(e) => setUnit(u.key, 'floor_area', e.target.value)} />
                  </Field>
                  <Field label="Monthly rent (₱)" error={u.errors.monthly_rent}>
                    <input type="number" min="1" step="0.01" value={u.monthly_rent} disabled={u.saved} placeholder="Required"
                      onChange={(e) => setUnit(u.key, 'monthly_rent', e.target.value)} />
                  </Field>
                  <div className="ai-unit-actions">
                    {u.saved
                      ? <span className="ai-saved-pill"><Icon name="check" size={14} />Saved</span>
                      : <button type="button" className="icon-button cursor-pointer" aria-label={`Remove ${u.name || 'unit'}`}
                          title="Remove" onClick={() => removeUnit(u.key)}><Icon name="close" size={16} /></button>}
                  </div>
                  {u.errors.non_field_errors && <p className="field-error ai-unit-error">{u.errors.non_field_errors.join(' ')}</p>}
                </div>
              ))}
            </div>
          </div>
        </section>

        <div className="form-actions">
          {savedProperty
            ? <Link className="secondary-button" to={`/owner/properties/${savedProperty.id}`}>Skip the rest</Link>
            : <button type="button" className="secondary-button cursor-pointer" onClick={onRestart}>Use another file</button>}
          <BusyButton className="primary-button" busy={busy} busyText="Saving…">
            {savedProperty ? `Save ${pending} remaining unit${pending === 1 ? '' : 's'}` : `Create property${units.length ? ` and ${units.length} unit${units.length === 1 ? '' : 's'}` : ''}`}
          </BusyButton>
        </div>
      </form>
    </div>
  );
}
