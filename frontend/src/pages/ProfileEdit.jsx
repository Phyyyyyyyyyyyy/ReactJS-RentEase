import { useRef } from 'react';
import { Link, useNavigate } from 'react-router';
import { usePageTitle } from '../components/AppLayout';
import { BusyButton, Field, FormErrors } from '../components/ui';
import { useAuth } from '../context/AuthContext';
import { useFlash } from '../context/FlashContext';
import { useForm } from '../hooks/useForm';
import { api, toFormData } from '../lib/api';
import { ProfileCard } from './Profile';

/** Current file plus a "Clear" checkbox (sent as `<name>-clear`). */
function FileField({ label, current, name, form, help, accept = 'image/*' }) {
  const inputRef = useRef(null);
  const clearName = `${name}-clear`;

  const onFileChange = (event) => {
    const file = event.target.files[0] || null;
    form.setValue(name, file);
    // A selected replacement should take precedence over the clear checkbox.
    if (file) form.setValue(clearName, false);
  };

  const onClearChange = (event) => {
    const checked = event.target.checked;
    if (checked) {
      // Clearing the current image also removes any replacement selected above.
      if (inputRef.current) inputRef.current.value = '';
      form.setValue(name, null);
    }
    form.setValue(clearName, checked);
  };

  return (
    <Field label={label} optional help={help} error={form.errors[name]}>
      {current && (
        <span className="flex flex-wrap items-center gap-3 text-xs font-normal text-slate-500">
          <span>Currently: <a href={current} target="_blank" rel="noopener noreferrer" className="font-semibold text-brand">{current.split('/').pop()}</a></span>
          <span className="inline-flex items-center gap-1.5">
            <input type="checkbox" className="!w-auto" checked={Boolean(form.values[clearName])}
              onChange={onClearChange} />
            Clear
          </span>
        </span>
      )}
      <input {...form.bindFile(name)} ref={inputRef} onChange={onFileChange} accept={accept} />
    </Field>
  );
}

export default function ProfileEdit() {
  usePageTitle('Edit Profile', 'Edit profile');
  const { user, setUser } = useAuth();
  const { flash } = useFlash();
  const navigate = useNavigate();
  const form = useForm({ first_name: user.first_name, last_name: user.last_name, email: user.email, phone: user.phone });
  const { bind, errors } = form;

  const onSubmit = (e) => {
    e.preventDefault();
    form.submit(async (values) => {
      const data = await api('/profile/', { method: 'POST', body: toFormData(values) });
      setUser(data.user);
      flash('success', data.message);
      navigate('/profile');
    });
  };

  return (
    <div className="page-stack narrow-page">
      <div className="page-heading">
        <div><h1>Edit profile</h1><p>Update your name, contact details, and photo.</p></div>
      </div>
      <div className="profile-layout">
        <ProfileCard user={user} />
        <section className="panel">
          <div className="panel-heading"><h2>Edit account details</h2></div>
          <form className="form-stack" onSubmit={onSubmit} noValidate>
            <FormErrors errors={errors} />
            <div className="form-grid two">
              <Field label="First name" error={errors.first_name}><input {...bind('first_name')} /></Field>
              <Field label="Last name" error={errors.last_name}><input {...bind('last_name')} /></Field>
            </div>
            <Field label="Email" error={errors.email}><input {...bind('email')} type="email" /></Field>
            <Field label="Contact number" optional error={errors.phone}><input {...bind('phone')} type="tel" /></Field>
            <FileField label="Profile photo" name="profile_photo" current={user.photo} form={form} />
            <div className="form-actions">
              <Link className="secondary-button" to="/profile">Cancel</Link>
              <BusyButton className="primary-button" busy={form.busy} busyText="Saving…">Save changes</BusyButton>
            </div>
          </form>
        </section>
      </div>
    </div>
  );
}
