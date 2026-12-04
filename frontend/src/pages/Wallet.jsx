import { useState } from 'react';
import { Link } from 'react-router';
import { usePageTitle } from '../components/AppLayout';
import { BusyButton, Field, FormErrors, LoadError, PageHeader, PageSkeleton } from '../components/ui';
import { useApi } from '../hooks/useApi';
import { formatDate, peso } from '../lib/format';
import { useForm } from '../hooks/useForm';
import { api } from '../lib/api';
import { useAuth } from '../context/AuthContext';
import { useFlash } from '../context/FlashContext';

const LABELS = {
  sandbox_top_up: 'Sandbox top-up', rent_payment: 'Rent paid', rent_received: 'Rent received',
  utility_payment: 'Utility bill paid', utility_received: 'Utility bill received',
};

export default function Wallet() {
  usePageTitle('Digital Wallet', 'Wallet');
  const { user } = useAuth();
  const { data, error, reload } = useApi('/wallet/');
  const { notify } = useFlash();
  const topUpForm = useForm({ amount: '', gateway: 'mock_gcash' });
  const isTenant = user.role === 'tenant';
  const [cashInOpen, setCashInOpen] = useState(false);

  const topUp = (event) => {
    event.preventDefault();
    topUpForm.submit(async (values) => {
      const result = await api('/wallet/top-ups/', { method: 'POST', body: values });
      notify('success', `${result.message} Reference: ${result.reference}`);
      topUpForm.setValue('amount', '');
      reload();
      setCashInOpen(false);
    });
  };

  return (
    <div className="grid gap-6">
      <PageHeader title="" />
      {error && <LoadError error={error} />}
      {!data && !error && <PageSkeleton />}
      {data && <>
        <section className="flex flex-wrap items-center justify-between gap-4 rounded-2xl border border-line bg-white p-5 sm:p-6">
          <div><span className="text-xs font-bold uppercase tracking-wider text-slate-500">Available balance</span>
            <strong className="mt-1 block text-3xl font-bold text-slate-900">{peso(data.balance)}</strong>
            <span className="text-xs font-semibold text-accent-700"></span></div>
          {isTenant && <div className="flex flex-wrap gap-2">
            <button type="button" onClick={() => setCashInOpen((open) => !open)} className="secondary-button">
              {cashInOpen ? 'Close cash in' : 'Cash In'}
            </button>
            <Link to="/payments" className="primary-button">Pay rent or utilities</Link>
          </div>}
        </section>

        {isTenant && cashInOpen && <section className="grid gap-3 rounded-2xl border border-line bg-white p-5 sm:p-6">
          <div><h2 className="m-0 text-base font-bold text-slate-900">Cash in / top up</h2>
            <p className="m-0 mt-1 text-sm text-slate-500">Choose a mock gateway and add test funds. Each sandbox top-up is capped at ₱50,000.</p></div>
          <form className="form-stack max-w-xl" onSubmit={topUp} noValidate>
            <FormErrors errors={topUpForm.errors} />
            <div className="form-grid two">
              <Field label="Mock gateway" error={topUpForm.errors.gateway}>
                <select {...topUpForm.bind('gateway')}><option value="mock_gcash">Mock GCash</option><option value="mock_maya">Mock Maya</option></select>
              </Field>
              <Field label="Amount (₱)" error={topUpForm.errors.amount}>
                <input {...topUpForm.bind('amount')} type="number" min="1" max="50000" step="0.01" placeholder="1,000.00" />
              </Field>
            </div>
            <div className="form-actions"><BusyButton className="primary-button" busy={topUpForm.busy} busyText="Simulating top-up…">Add sandbox funds</BusyButton></div>
          </form>
        </section>}

        <section className="rounded-2xl border border-line bg-white p-5 sm:p-6">
          <h2 className="m-0 text-base font-bold text-slate-900">Wallet activity</h2>
          {data.history.length ? <ul className="m-0 mt-3 grid list-none gap-0 p-0">
            {data.history.map((item) => <li key={item.id} className="flex flex-wrap items-center justify-between gap-3 border-b border-line py-3 last:border-0">
              <div><strong className="block text-sm text-slate-900">{LABELS[item.type] || 'Wallet transaction'}</strong>
                <span className="text-xs text-slate-500">{item.note}{item.reference && ` · ${item.reference}`} · {formatDate(item.created_at, 'M j, Y g:i A')}</span></div>
              <div className="text-right"><strong className="block text-sm text-slate-900">{['sandbox_top_up', 'rent_received', 'utility_received'].includes(item.type) ? '+' : '−'}{peso(item.amount)}</strong>
                {item.payment_id && <Link to={`/payments/receipt/${item.payment_id}`} className="text-xs font-semibold text-brand">Receipt</Link>}
              </div>
            </li>)}
          </ul> : <p className="m-0 mt-2 text-sm text-slate-500">No wallet activity yet.</p>}
        </section>
      </>}
    </div>
  );
}
