import { Link } from 'react-router';
import { usePageTitle } from '../components/AppLayout';
import { EmptyLine, greeting, joinAnd, ListRow, Panel, RowIcon, RowPhoto, StatCard } from '../components/dashboard';
import Icon from '../components/Icon';
import { PaymentStatus } from '../components/payments';
import { ApplicationBadge, Avatar, LoadError, PageHeader, PageSkeleton } from '../components/ui';
import { useAuth } from '../context/AuthContext';
import { useApi } from '../hooks/useApi';
import { formatDate, peso, plural, positive } from '../lib/format';

/*
 * Each dashboard answers "what do I need to do?". The sidebar already links every
 * section, so nothing here is a plain shortcut: every row is something waiting.
 */

const BUTTON = 'inline-flex items-center gap-2 rounded-xl bg-brand px-4 py-2.5 text-sm font-bold text-white no-underline hover:bg-brand-dark';
/** Two panels side by side on wide screens, stacked below 1100px. */
const TWO_PANELS = 'grid items-start gap-[18px] min-[1100px]:grid-cols-[1.35fr_1fr]';

/** Loads /api/dashboard/ and renders `children(data)` once it arrives. */
function DashboardData({ children }) {
  const { data, error } = useApi('/dashboard/');
  if (error) return <LoadError error={error} />;
  if (!data) return <PageSkeleton />;
  return children(data);
}

/** "1 tenant", "3 tenants". */
function count(n, word) {
  return `${n} ${word}${plural(n)}`;
}

/* ---------------------------------------------------------------- Admin */

export function AdminDashboard() {
  usePageTitle('Admin Dashboard', 'Admin dashboard');
  const { user } = useAuth();
  return (
    <DashboardData>{(d) => {
      const inactive = d.total_users - d.active_users;
      return (
        <div className="page-stack">
          <PageHeader title={greeting(user)}
            text={`${count(d.total_users, 'account')}${inactive ? `, ${inactive} of them inactive` : ''}. `
              + (d.active_codes
                ? `${count(d.active_codes, 'referral code')} can be used to sign up.`
                : 'No referral code is active, so nobody can sign up.')}>
            <Link to="/admin/users/new" className={BUTTON}><Icon name="users" size={16} />Add an account</Link>
          </PageHeader>

          <section className="stats-grid">
            {d.role_counts.filter((r) => r.role !== 'admin').map((r) => (
              <StatCard key={r.role} label={`${r.label}s`} value={r.count} />
            ))}
            <StatCard label="Active referral codes" value={d.active_codes}
              note={d.active_codes ? 'a new user needs one to register' : 'create one so people can register'}
              attention={!d.active_codes} />
          </section>

          <Panel title="Newest accounts" to="/admin/users" linkText="Manage users">
            <div className="table-wrap">
              <table className="compact-table">
                <thead><tr><th>User</th><th>Role</th><th>Status</th><th>Joined</th></tr></thead>
                <tbody>
                  {d.recent_users.map((u) => (
                    <tr key={u.id}>
                      <td><div className="table-user"><Avatar user={u} className="avatar avatar-small" /><div><strong>{u.full_name}</strong><span>{u.email}</span></div></div></td>
                      <td><span className="badge badge-info">{u.role_display}</span></td>
                      <td>{u.is_active ? <span className="badge badge-success">Active</span> : <span className="badge badge-danger">Inactive</span>}</td>
                      <td>{formatDate(u.date_joined, 'M j, Y')}</td>
                    </tr>
                  ))}
                  {d.recent_users.length === 0 && <tr><td colSpan={4} className="empty-inline">No users yet.</td></tr>}
                </tbody>
              </table>
            </div>
          </Panel>
        </div>
      );
    }}</DashboardData>
  );
}

/* ------------------------------------------------------ Owner and manager */

export function ManagerDashboard() {
  return <OwnerDashboard manager />;
}

/** A labelled group inside the "Needs you" panel, with a link when there are more than shown. */
function NeedsGroup({ title, total, shown, to, children }) {
  if (!total) return null;
  return (
    <div>
      <div className="flex items-baseline justify-between gap-3 px-3 pb-1 pt-3">
        <h3 className="m-0 text-[13px] font-semibold text-slate-500">{title} · {total}</h3>
        {total > shown && <Link to={to} className="text-[13px] font-semibold text-brand no-underline hover:underline">See all</Link>}
      </div>
      {children}
    </div>
  );
}

function PropertyRow({ property: p }) {
  const share = p.units ? Math.round((p.occupied / p.units) * 100) : 0;
  return (
    <Link to={`/owner/properties/${p.id}`} className="block rounded-xl px-3 py-2.5 no-underline hover:bg-slate-50">
      <span className="flex items-baseline justify-between gap-3">
        <strong className="truncate text-sm font-semibold text-slate-900">{p.name}</strong>
        <span className="shrink-0 text-[13px] text-slate-500">
          {p.units ? `${p.occupied} of ${p.units} occupied` : 'No units yet'}
        </span>
      </span>
      <span className="mt-2 block h-1.5 overflow-hidden rounded-full bg-slate-100" aria-hidden="true">
        <span className="block h-full rounded-full bg-brand" style={{ width: `${share}%` }} />
      </span>
      {p.pending > 0 && (
        <span className="mt-2 inline-block rounded-full bg-accent-50 px-2 py-0.5 text-xs font-bold text-accent-700">
          {p.pending} to review
        </span>
      )}
    </Link>
  );
}

/** Owners and Property Managers: the properties they own or manage. */
export function OwnerDashboard({ manager = false }) {
  usePageTitle(manager ? 'Manager Dashboard' : 'Owner Dashboard', manager ? 'Manager dashboard' : 'Owner dashboard');
  const { user } = useAuth();
  return (
    <DashboardData>{(d) => {
      const todo = [];
      if (d.app_pending) todo.push(`${count(d.app_pending, 'application')} to review`);
      if (d.payments_to_confirm) todo.push(`${count(d.payments_to_confirm, 'GCash payment')} to confirm`);
      if (d.overdue_count) todo.push(`${count(d.overdue_count, 'tenant')} behind on rent`);

      let summary;
      if (!d.property_count) {
        summary = manager ? 'No properties are assigned to you yet. Owners choose their property manager.'
          : 'Add your first property and its units to start taking applications.';
      } else {
        summary = todo.length ? `You have ${joinAnd(todo)}.` : 'Nothing needs you right now.';
      }
      const month = formatDate(new Date().toISOString(), 'F');

      return (
        <div className="page-stack">
          <PageHeader title={greeting(user)} text={summary}>
            {!manager && !d.property_count && (
              <Link to="/owner/properties/new" className={BUTTON}><Icon name="building" size={16} />Add a property</Link>
            )}
          </PageHeader>

          {d.property_count > 0 && (
            <section className="stats-grid">
              <StatCard label="Occupied units" value={`${d.occupied_units} of ${d.unit_count}`}
                note={`${d.vacant_units} vacant`} />
              <StatCard label="Received this month" value={peso(d.received_this_month)}
                note={`confirmed rent in ${month}`} />
              <StatCard label="Rent outstanding" value={peso(d.outstanding)}
                note={positive(d.overdue_total) ? `${peso(d.overdue_total)} of it overdue` : 'nothing overdue'}
                attention={positive(d.overdue_total)} />
            </section>
          )}

          <div className={TWO_PANELS}>
            <Panel title="Needs you">
              <div className="grid grid-cols-1 p-2">
                <NeedsGroup title="Applications to review" total={d.app_pending} shown={d.recent_pending.length} to="/owner/applications">
                  {d.recent_pending.map((a) => (
                    <ListRow key={a.id} to="/owner/applications"
                      media={<Avatar user={a.tenant} className="avatar avatar-small" />}
                      title={a.tenant.full_name}
                      detail={`Applied for ${a.unit_name} · ${a.property_name}`}
                      aside={<span className="text-[13px] text-slate-500">{formatDate(a.created_at, 'M j')}</span>} />
                  ))}
                </NeedsGroup>
                <NeedsGroup title="Payments to confirm" total={d.payments_to_confirm} shown={d.pending_payments.length} to="/owner/payments">
                  {d.pending_payments.map((p) => (
                    <ListRow key={p.id} to="/owner/payments"
                      media={<Avatar user={p.tenancy.tenant} className="avatar avatar-small" />}
                      title={p.tenancy.tenant.full_name}
                      detail={[p.method_display, p.reference_number && `ref ${p.reference_number}`, formatDate(p.paid_on, 'M j')].filter(Boolean).join(' · ')}
                      aside={<strong className="text-sm text-slate-900">{peso(p.amount)}</strong>} />
                  ))}
                </NeedsGroup>
                <NeedsGroup title="Behind on rent" total={d.overdue_count} shown={d.overdue_rent.length} to="/owner/payments">
                  {d.overdue_rent.map((o) => (
                    <ListRow key={o.tenancy_id} to={`/owner/payments/tenancy/${o.tenancy_id}`}
                      media={<Avatar user={o.tenant} className="avatar avatar-small" />}
                      title={o.tenant.full_name}
                      detail={`${o.unit_name} · ${o.property_name}`}
                      aside={<strong className="text-sm text-red-700">{peso(o.overdue)} overdue</strong>} />
                  ))}
                </NeedsGroup>
                {todo.length === 0 && (
                  <EmptyLine>New applications, GCash payments to confirm and overdue rent will show up here.</EmptyLine>
                )}
              </div>
            </Panel>

            <Panel title="Properties" to="/owner/properties" linkText={manager ? 'See all' : 'Manage'}>
              <div className="grid grid-cols-1 p-2">
                {d.properties.slice(0, 6).map((p) => <PropertyRow key={p.id} property={p} />)}
                {d.properties.length === 0 && (
                  <EmptyLine>
                    {manager ? 'Properties assigned to you appear here.'
                      : <>No properties yet. <Link to="/owner/properties/new" className="font-semibold text-brand">Add one</Link></>}
                  </EmptyLine>
                )}
                {d.properties.length > 6 && (
                  <Link to="/owner/properties" className="px-3 py-2 text-[13px] font-semibold text-brand no-underline hover:underline">
                    {d.properties.length - 6} more
                  </Link>
                )}
              </div>
            </Panel>
          </div>
        </div>
      );
    }}</DashboardData>
  );
}

/* --------------------------------------------------------------- Tenant */

function RentBanner({ rent: r }) {
  const tone = positive(r.overdue) ? 'border-red-200 bg-red-50' : positive(r.balance) ? 'border-accent-200 bg-accent-50' : 'border-emerald-200 bg-emerald-50';
  let headline;
  if (positive(r.balance)) {
    headline = (
      <p className="m-0 mt-0.5 text-lg font-bold text-slate-900">
        {peso(r.balance)} {positive(r.overdue) ? <span className="text-red-700">overdue</span> : `due ${formatDate(r.current?.due_date, 'F j')}`}
      </p>
    );
  } else if (r.current) {
    headline = (
      <p className="m-0 mt-0.5 text-lg font-bold text-emerald-800">
        {formatDate(r.current.period, 'F')} rent is paid{positive(r.credit) && ` · ${peso(r.credit)} credit`}
      </p>
    );
  } else {
    headline = <p className="m-0 mt-0.5 text-lg font-bold text-slate-900">Rent starts {formatDate(r.tenancy_start, 'F j')}</p>;
  }
  return (
    <section className={`flex flex-wrap items-center gap-4 rounded-2xl border ${tone} px-5 py-4`}>
      <div className="min-w-0 flex-1">
        <span className="text-sm font-semibold text-slate-600">
          {r.unit_name} · {r.property_name}
          {r.lease_end && <span className="font-normal text-slate-500"> · lease until {formatDate(r.lease_end, 'M j, Y')}</span>}
        </span>
        {headline}
        {r.pending_count > 0 && (
          <p className="m-0 text-[13px] font-semibold text-accent-700">
            {r.pending_count > 1 ? `${r.pending_count} GCash payments (${peso(r.pending_total)}) are` : `${peso(r.pending_total)} GCash payment is`} waiting for the owner to confirm
          </p>
        )}
      </div>
      <Link to="/payments" className={BUTTON}>{positive(r.balance) ? 'Pay rent' : 'View payments'}</Link>
    </section>
  );
}

function tenantSummary(d) {
  if (d.rent.length) return null; // The rent banner says it.
  const pending = d.applications.find((a) => a.status === 'pending');
  if (pending) return `Your application for ${pending.unit_name} · ${pending.property_name} is with the owner.`;
  return `${count(d.vacant_units, 'unit')} ${d.vacant_units === 1 ? 'is' : 'are'} open for applications right now.`;
}

export function TenantDashboard() {
  usePageTitle('Tenant Dashboard', 'Tenant dashboard');
  const { user } = useAuth();
  return (
    <DashboardData>{(d) => {
      const showPayments = d.rent.length > 0 || d.recent_payments.length > 0;
      return (
        <div className="page-stack">
          <PageHeader title={greeting(user)} text={tenantSummary(d)}>
            {d.rent.length === 0 && <Link to="/browse" className={BUTTON}><Icon name="search" size={16} />Browse properties</Link>}
          </PageHeader>

          {d.rent.map((r) => <RentBanner key={r.tenancy_id} rent={r} />)}

          <div className={showPayments ? TWO_PANELS : ''}>
            <Panel title="Your applications" to={d.app_total ? '/applications' : undefined} linkText="See all">
              <div className="grid grid-cols-1 p-2">
                {d.applications.map((a) => (
                  <ListRow key={a.id} to={`/browse/${a.property_id}`}
                    media={<RowPhoto src={a.cover} />}
                    title={`${a.unit_name} · ${a.property_name}`}
                    detail={`${peso(a.monthly_rent)}/month · applied ${formatDate(a.created_at, 'M j')}`}
                    aside={<ApplicationBadge status={a.status} />} />
                ))}
                {d.applications.length === 0 && (
                  <EmptyLine>
                    You haven't applied for a unit yet. <Link to="/browse" className="font-semibold text-brand">Browse properties</Link>
                  </EmptyLine>
                )}
              </div>
            </Panel>

            {showPayments && (
              <Panel title="Recent payments" to="/payments" linkText="See all">
                <div className="grid grid-cols-1 p-2">
                  {d.recent_payments.map((p) => (
                    <ListRow key={p.id} to={p.status === 'confirmed' ? `/payments/receipt/${p.id}` : '/payments'}
                      media={<RowIcon name="receipt" />}
                      title={peso(p.amount)}
                      detail={`${p.method_display} · ${formatDate(p.paid_on, 'M j, Y')}`}
                      aside={<PaymentStatus payment={p} />} />
                  ))}
                  {d.recent_payments.length === 0 && <EmptyLine>No payments yet.</EmptyLine>}
                </div>
              </Panel>
            )}
          </div>
        </div>
      );
    }}</DashboardData>
  );
}
