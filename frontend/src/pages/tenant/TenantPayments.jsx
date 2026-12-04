import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { usePageTitle } from '../../components/AppLayout';
import Icon from '../../components/Icon';
import { balanceTone, MonthsTable, PaymentStatus, ReceiptLink } from '../../components/payments';
import { BusyButton, EmptyState, Field, FormErrors, LoadError, PageHeader, PageSkeleton } from '../../components/ui';
import { LeaseSummary } from '../../components/lease';
import { useAction } from '../../hooks/useAction';
import { useApi } from '../../hooks/useApi';
import { useForm } from '../../hooks/useForm';
import { api } from '../../lib/api';
import { useFlash } from '../../context/FlashContext';
import { formatDate, peso, plural, positive } from '../../lib/format';

export default function TenantPayments() {
  usePageTitle('Rent & Payments', 'Rent & payments');
  const { data, error, reload } = useApi('/payments/');
  const { data: wallet, error: walletError, reload: reloadWallet } = useApi('/wallet/');
  const { run, busyKey, justDone } = useAction();

  const payRent = (ledger, amount) => run(`rent-${ledger.tenancy.id}`, `/wallet/rent/${ledger.tenancy.id}/pay/`, {
    body: { amount }, confirm: `Pay ${peso(amount)} from your wallet?`,
    onDone: () => { reload(); reloadWallet(); },
  });
  const payUtility = (bill) => run(`utility-${bill.id}`, `/wallet/utilities/${bill.id}/pay/`, {
    confirm: `Pay the ${bill.category} bill of ${peso(bill.amount)} from your wallet?`,
    onDone: () => { reload(); reloadWallet(); },
  });

  return (
    <div className="grid gap-6">
      <PageHeader title="Rent & payments"
        text="Pay rent and utility bills instantly from your RentEase sandbox wallet. Payments are recorded with a receipt and notify your owner." />

      {error && <LoadError error={error} />}
      {!data && !error && <PageSkeleton />}
      {data && (
        <>
          <div className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-line bg-white p-4">
            <div><span className="text-xs font-bold uppercase tracking-wider text-slate-500">Wallet balance</span>
              <strong className="ml-3 text-xl text-slate-900">{wallet ? peso(wallet.balance) : walletError ? 'Unavailable' : 'Loading…'}</strong>
              {!walletError && <span className="ml-2 text-xs font-semibold text-accent-700">Sandbox</span>}
              {walletError && <p className="m-0 mt-1 text-xs text-red-700">{walletError.message} The API may need a restart after updating. <button type="button" onClick={reloadWallet} className="cursor-pointer border-0 bg-transparent p-0 font-bold text-brand underline">Retry</button></p>}
            </div>
            <Link to="/wallet" className="secondary-button">Cash in / manage wallet</Link>
          </div>
          {data.ledgers.map((ledger) => <LedgerCard key={ledger.tenancy.id} ledger={ledger} wallet={wallet}
            onPay={(amount) => payRent(ledger, amount)} busy={busyKey === `rent-${ledger.tenancy.id}`} />)}
          {data.ledgers.length === 0 && (data.utilities?.length || 0) === 0 && (
            <EmptyState icon="wallet" title="No rent to pay yet"
              text="Once an owner approves your application, your monthly rent and payment options appear here.">
              <Link to="/browse" className="mt-4 text-sm font-bold text-brand no-underline">Browse properties →</Link>
            </EmptyState>
          )}

          {data.utilities?.length > 0 && <section className="rounded-2xl border border-line bg-white p-5 sm:p-6">
            <h2 className="m-0 text-base font-bold text-slate-900">Utility bills</h2>
            <ul className="m-0 mt-3 grid list-none gap-0 p-0">
              {data.utilities.map((bill) => <li key={bill.id} className="flex flex-wrap items-center justify-between gap-3 border-b border-line py-3 last:border-0">
                <div><strong className="block text-sm text-slate-900">{bill.category} · {peso(bill.amount)}</strong>
                  <span className="text-xs text-slate-500">{bill.where} · Due {formatDate(bill.due_date, 'M j, Y')}{bill.description && ` · ${bill.description}`}</span></div>
                {bill.status === 'paid' ? <span className="rounded-full bg-emerald-50 px-2 py-1 text-xs font-bold text-emerald-700">Paid</span>
                  : <div className="flex items-center gap-3"><BusyButton type="button" disabled={!wallet || Number(wallet.balance) < Number(bill.amount)}
                    busy={busyKey === `utility-${bill.id}`} busyText="Paying…" onClick={() => payUtility(bill)}
                    className="primary-button">Pay {peso(bill.amount)}</BusyButton>
                    {wallet && Number(wallet.balance) < Number(bill.amount) && <Link to="/wallet" className="text-xs font-semibold text-brand">Top up</Link>}</div>}
              </li>)}
            </ul>
          </section>}

          {data.ledgers.some((ledger) => ledger.active) && <TenantChargeForm ledgers={data.ledgers.filter((ledger) => ledger.active)} wallet={wallet}
            onDone={() => { reload(); reloadWallet(); }} />}

          {data.history.length > 0 && (
            <section className="rounded-2xl border border-line bg-white p-5 sm:p-6">
              <h2 className="m-0 text-base font-bold text-slate-900">Payment history</h2>
              <ul className="m-0 mt-3 grid list-none gap-0 p-0">
                {data.history.map((p) => (
                  <li key={p.id} className={`flex flex-wrap items-center gap-x-4 gap-y-1 border-b border-line py-3 last:border-0${justDone(p.id) ? ' row-done' : ''}`}>
                    <div className="min-w-0 flex-1">
                      <div className="flex flex-wrap items-center gap-2">
                        <strong className="text-sm text-slate-900">{peso(p.amount)}</strong>
                        <span className="text-xs text-slate-500">{p.method_display}{p.reference_number && ` · Ref ${p.reference_number}`}</span>
                        <PaymentStatus payment={p} />
                      </div>
                      <p className="m-0 mt-0.5 text-xs text-slate-400">
                        {formatDate(p.paid_on, 'M j, Y')} · {p.tenancy.unit.property.name} {p.tenancy.unit.name}
                        {p.recorded_by_owner && ' · recorded by owner'}{p.note && ` · “${p.note}”`}<ReceiptLink payment={p} />
                      </p>
                      {p.status === 'rejected' && p.owner_note && <p className="m-0 mt-1 text-xs font-semibold text-red-600">Owner: {p.owner_note}</p>}
                    </div>
                  </li>
                ))}
              </ul>
            </section>
          )}
        </>
      )}
    </div>
  );
}

function LedgerCard({ ledger, wallet, onPay, busy }) {
  const t = ledger.tenancy;
  const owner = t.owner;
  const balance = positive(ledger.balance);
  const overdue = positive(ledger.overdue);
  const monthlyRent = Number(t.lease?.monthly_rent ?? t.unit.monthly_rent);
  const [amount, setAmount] = useState(String(Number(ledger.balance) > 0 ? ledger.balance : monthlyRent));
  useEffect(() => setAmount(String(Number(ledger.balance) > 0 ? ledger.balance : monthlyRent)), [ledger.balance, monthlyRent]);
  const paymentAmount = Number(amount);
  const enoughFunds = wallet && paymentAmount > 0 && Number(wallet.balance) >= paymentAmount;

  return (
    <section className="grid gap-5 rounded-2xl border border-line bg-white p-5 sm:p-6">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div className="min-w-0">
          <div className="flex flex-wrap items-center gap-2">
            <h2 className="m-0 text-lg font-bold text-slate-900">{t.unit.property.name} · {t.unit.name}</h2>
            {!ledger.active && <span className="rounded-full bg-slate-100 px-2 py-0.5 text-xs font-bold text-slate-600">Tenancy ended</span>}
          </div>
          <p className="m-0 mt-0.5 text-sm text-slate-500">
            {peso(t.lease?.monthly_rent ?? t.unit.monthly_rent)}/month · Owner: {owner.full_name}{owner.phone && ` · ${owner.phone}`}
          </p>
          <div className="mt-1.5"><LeaseSummary lease={t.lease} /></div>
          <Link to={`/payments/statement/${t.id}`} className="mt-1.5 inline-flex items-center gap-1.5 text-xs font-bold text-brand no-underline hover:underline">
            <Icon name="receipt" size={14} />Statement of account
          </Link>
        </div>
      </div>

      {ledger.active && <div className="grid gap-2 rounded-xl bg-slate-50 p-4">
        <div className="flex flex-wrap items-end gap-3">
          <Field label="Rent payment amount (₱)">
            <input type="number" min="1" step="0.01" value={amount} onChange={(event) => setAmount(event.target.value)} className="max-w-48" />
          </Field>
          <button type="button" onClick={() => setAmount(String(Number(ledger.balance)))}
            className="secondary-button">Pay balance due</button>
          <button type="button" onClick={() => setAmount(String(Number(ledger.balance) + monthlyRent))}
            className="secondary-button">Advance one month</button>
          <BusyButton type="button" disabled={!enoughFunds} busy={busy} busyText="Paying…" onClick={() => onPay(paymentAmount)}
            className="primary-button">Pay {peso(paymentAmount || 0)}</BusyButton>
        </div>
        <p className="m-0 text-xs text-slate-500">Rent is applied to the oldest unpaid month first. Any amount above your current balance becomes advance credit for future rent.</p>
        {wallet && paymentAmount > Number(wallet.balance) && <Link to="/wallet" className="text-xs font-semibold text-brand">Top up your wallet to cover this amount.</Link>}
        {!wallet && <span className="text-xs text-slate-500">Wallet balance must load before payment.</span>}
      </div>}

      <div className="grid gap-3 sm:grid-cols-3">
        <div className={`rounded-xl ${balanceTone(ledger)} p-4`}>
          <span className="text-xs font-bold uppercase tracking-wider text-slate-500">Balance due</span>
          <strong className={`mt-1 block text-2xl font-bold ${overdue ? 'text-red-700' : balance ? 'text-accent-700' : 'text-emerald-700'}`}>{peso(ledger.balance)}</strong>
          <small className="text-xs text-slate-500">
            {overdue ? `${peso(ledger.overdue)} overdue` : balance ? `due ${formatDate(ledger.current?.due_date, 'F j')}` : "You're all paid up"}
          </small>
        </div>
        <div className="rounded-xl bg-slate-50 p-4">
          <span className="text-xs font-bold uppercase tracking-wider text-slate-500">This month</span>
          {ledger.current ? (
            <>
              <strong className="mt-1 block text-2xl font-bold text-slate-900">{ledger.current.label}</strong>
              <small className="text-xs text-slate-500">{formatDate(ledger.current.period, 'F')} rent · due {formatDate(ledger.current.due_date, 'M j')}</small>
            </>
          ) : ledger.active ? (
            <>
              <strong className="mt-1 block text-2xl font-bold text-slate-900">Not started</strong>
              <small className="text-xs text-slate-500">Rent starts {formatDate(t.tenancy_start, 'F j, Y')}</small>
            </>
          ) : (
            <><strong className="mt-1 block text-2xl font-bold text-slate-900">—</strong><small className="text-xs text-slate-500">No longer billed</small></>
          )}
        </div>
        <div className="rounded-xl bg-slate-50 p-4">
            {ledger.pending_count > 0 ? (
            <>
              <span className="text-xs font-bold uppercase tracking-wider text-slate-500">Awaiting confirmation</span>
              <strong className="mt-1 block text-2xl font-bold text-accent-700">{peso(ledger.pending_total)}</strong>
              <small className="text-xs text-slate-500">{ledger.pending_count} older payment{plural(ledger.pending_count)} await review</small>
            </>
          ) : (
            <>
              <span className="text-xs font-bold uppercase tracking-wider text-slate-500">Advance credit</span>
              <strong className="mt-1 block text-2xl font-bold text-slate-900">{peso(ledger.credit)}</strong>
              <small className="text-xs text-slate-500">
                {ledger.months_covered ? `covers about ${ledger.months_covered} more month${plural(ledger.months_covered)}`
                  : positive(ledger.credit) ? 'less than a month, goes toward your next bill' : 'paid ahead of time'}
              </small>
            </>
          )}
        </div>
      </div>

      <MonthsTable ledger={ledger} />
    </section>
  );
}

function TenantChargeForm({ ledgers, wallet, onDone }) {
  const { notify } = useFlash();
  const form = useForm({
    tenancy_id: String(ledgers[0].tenancy.id), category: 'electricity', amount: '', reason: '',
  });
  const { bind, errors } = form;
  const submit = (event) => {
    event.preventDefault();
    form.submit(async (values) => {
      const result = await api(`/wallet/tenancy/${values.tenancy_id}/charges/pay/`, {
        method: 'POST', body: { category: values.category, amount: values.amount, reason: values.reason },
      });
      notify('success', result.message);
      form.setValue('amount', '');
      form.setValue('reason', '');
      onDone();
    });
  };

  return (
    <section className="grid gap-3 rounded-2xl border border-line bg-white p-5 sm:p-6">
      <div><h2 className="m-0 text-base font-bold text-slate-900">Pay a utility or other charge</h2>
        <p className="m-0 mt-1 text-sm text-slate-500">Choose the charge type and amount. You can add a reason for your owner, then pay from your wallet.</p></div>
      <form className="form-stack max-w-3xl" onSubmit={submit} noValidate>
        <FormErrors errors={errors} />
        <div className="form-grid two">
          <Field label="Property / unit" error={errors.tenancy_id}><select {...bind('tenancy_id')}>
            {ledgers.map((ledger) => <option key={ledger.tenancy.id} value={ledger.tenancy.id}>
              {ledger.tenancy.unit.property.name} · {ledger.tenancy.unit.name}
            </option>)}
          </select></Field>
          <Field label="Payment type" error={errors.category}><select {...bind('category')}>
            <option value="electricity">Electric bill</option><option value="water">Water bill</option><option value="other">Other</option>
          </select></Field>
        </div>
        <div className="form-grid two">
          <Field label="Amount (₱)" error={errors.amount}><input {...bind('amount')} type="number" min="1" step="0.01" /></Field>
          <Field label="Reason / details" optional error={errors.reason}><input {...bind('reason')} maxLength={200} placeholder="e.g. November electricity bill" /></Field>
        </div>
        <div className="form-actions">
          <BusyButton className="primary-button" disabled={!wallet || Number(wallet.balance) < Number(form.values.amount || 0)}
            busy={form.busy} busyText="Paying…">Pay from wallet</BusyButton>
          {wallet && Number(wallet.balance) < Number(form.values.amount || 0) && <Link to="/wallet" className="self-center text-sm font-semibold text-brand">Top up wallet first</Link>}
        </div>
      </form>
    </section>
  );
}
