import { Link } from 'react-router';
import Icon from './Icon';

/** "Good morning, Juan": the time of day in Manila, where RentEase's users are. */
export function greeting(user) {
  const hour = Number(new Intl.DateTimeFormat('en-US', { timeZone: 'Asia/Manila', hour: 'numeric', hourCycle: 'h23' }).format(new Date()));
  const part = hour < 12 ? 'Good morning' : hour < 18 ? 'Good afternoon' : 'Good evening';
  return `${part}, ${user.first_name || user.username}`;
}

/** "a", "a and b", "a, b and c". */
export function joinAnd(parts) {
  if (parts.length < 2) return parts.join('');
  return `${parts.slice(0, -1).join(', ')} and ${parts[parts.length - 1]}`;
}

/**
 * A number on a dashboard. `attention` turns the card amber for something the signed-in
 * user has to act on; `tone` colors the value (e.g. red for overdue money).
 */
export function StatCard({ label, value, note, attention, tone = '' }) {
  return (
    <div className={`stat-card${attention ? ' stat-attention' : ''}`}>
      <span>{label}</span>
      <strong className={tone}>{value}</strong>
      {note && <small>{note}</small>}
    </div>
  );
}

/** A titled section of a dashboard, with an optional link on the right ("See all"). */
export function Panel({ title, to, linkText, children, className = '' }) {
  return (
    <section className={`panel min-w-0 ${className}`}>
      <div className="panel-heading">
        <h2>{title}</h2>
        {to && <Link to={to} className="text-sm font-semibold text-brand no-underline hover:underline">{linkText}</Link>}
      </div>
      {children}
    </section>
  );
}

/** One line in a dashboard list: a picture (avatar or icon), two lines of text, and what's on the right. */
export function ListRow({ to, media, title, detail, aside }) {
  const body = (
    <>
      <span className="shrink-0">{media}</span>
      <span className="min-w-0 flex-1">
        <strong className="block truncate text-sm font-semibold text-slate-900">{title}</strong>
        <span className="block truncate text-[13px] text-slate-500">{detail}</span>
      </span>
      {aside && <span className="shrink-0 text-right">{aside}</span>}
    </>
  );
  const classes = 'flex items-center gap-3 rounded-xl px-3 py-2.5 no-underline';
  return to
    ? <Link to={to} className={`${classes} hover:bg-slate-50`}>{body}</Link>
    : <div className={classes}>{body}</div>;
}

/** The square icon used as a row's picture when there's no person to show. */
export function RowIcon({ name }) {
  return <span className="grid size-[31px] place-items-center rounded-[9px] bg-brand-50 text-brand"><Icon name={name} size={17} /></span>;
}

/** A property's cover photo as a row's picture, or the building icon when it has none. */
export function RowPhoto({ src }) {
  return src ? <img src={src} alt="" className="block size-[31px] rounded-[9px] object-cover" /> : <RowIcon name="building" />;
}

/** What a list shows when it is empty. */
export function EmptyLine({ children }) {
  return <p className="m-0 px-3 py-6 text-center text-sm text-slate-500">{children}</p>;
}
