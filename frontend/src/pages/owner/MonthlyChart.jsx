import { useEffect, useRef, useState } from 'react';
import { LoadError } from '../../components/ui';
import { useApi } from '../../hooks/useApi';
import { peso } from '../../lib/format';

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
const SERIES = [
  ['income', 'Rent received'],
  ['expenses', 'Expenses'],
];

/** "2026-03" -> { short: "Mar", long: "March 2026", year: "2026" } */
function monthName(key) {
  const [y, m] = key.split('-').map(Number);
  const long = new Date(Date.UTC(y, m - 1, 1)).toLocaleString('en-US', { month: 'long', timeZone: 'UTC' });
  return { short: MONTHS[m - 1], long: `${long} ${y}`, year: String(y), first: m === 1 };
}

/** A round axis top and step (1, 2, 2.5 or 5 × 10^n) so 4 gridlines fit the biggest bar. */
function niceScale(max) {
  if (max <= 0) return { top: 1000, step: 250 };
  const raw = max / 4;
  const pow = 10 ** Math.floor(Math.log10(raw));
  const step = [1, 2, 2.5, 5, 10].find((f) => f * pow >= raw) * pow;
  return { top: step * Math.ceil(max / step), step };
}

/** ₱12k, ₱1.5M: short labels for the axis. */
function compactPeso(n) {
  if (n >= 1e6) return `₱${+(n / 1e6).toFixed(1)}M`;
  if (n >= 1e3) return `₱${+(n / 1e3).toFixed(1)}k`;
  return `₱${n}`;
}

/**
 * Rent received vs. expenses for each of the last 6 or 12 months, as paired bars.
 * `changes` goes up whenever the page adds or deletes an expense, which fetches the months again.
 */
export default function MonthlyChart({ changes = 0 }) {
  const [count, setCount] = useState(12);
  const [showTable, setShowTable] = useState(false);
  const { data, error, reload } = useApi(`/owner/reports/monthly/?months=${count}`);
  const seenChanges = useRef(changes); // the first load already has the latest numbers
  useEffect(() => {
    if (changes === seenChanges.current) return;
    seenChanges.current = changes;
    reload();
  }, [changes, reload]);

  return (
    <section className="panel">
      <div className="panel-heading flex-wrap gap-3">
        <div><span className="eyebrow">Month by month</span><h2>Rent received vs. expenses</h2></div>
        <div className="flex gap-2" role="group" aria-label="How many months">
          {[6, 12].map((n) => (
            <button key={n} type="button" onClick={() => setCount(n)} aria-pressed={count === n}
              className={`cursor-pointer rounded-full border px-3.5 py-1.5 text-xs font-semibold ${count === n ? 'border-brand bg-brand text-white' : 'border-slate-200 bg-white text-slate-600 hover:border-brand-300'}`}>
              {n} months
            </button>
          ))}
        </div>
      </div>
      <div className="p-5">
        {error && <LoadError error={error} />}
        {!data && !error && <div className="month-chart-skeleton" aria-hidden="true" />}
        {data && <Chart months={data.months} today={data.today} showTable={showTable} />}
        {data && (
          <button type="button" className="mt-3 cursor-pointer border-0 bg-transparent p-0 text-xs font-semibold text-brand hover:underline" onClick={() => setShowTable((v) => !v)}>
            {showTable ? 'Hide table' : 'View as table'}
          </button>
        )}
      </div>
    </section>
  );
}

function Chart({ months, today, showTable }) {
  const [active, setActive] = useState(null);
  const values = months.map((m) => ({ ...m, income: Number(m.income), expenses: Number(m.expenses), net: Number(m.net) }));
  const max = Math.max(...values.flatMap((m) => [m.income, m.expenses]));
  const { top, step } = niceScale(max);
  const ticks = Array.from({ length: Math.round(top / step) + 1 }, (_, i) => i * step);
  const current = today.slice(0, 7);
  const empty = max === 0;

  return (
    <div className="month-chart">
      <div className="month-chart-legend" aria-hidden="true">
        {SERIES.map(([key, label]) => (
          <span key={key}><i className={`swatch swatch-${key}`} />{label}</span>
        ))}
      </div>

      <div className="month-chart-plot" onMouseLeave={() => setActive(null)}>
        <div className="month-chart-axis" aria-hidden="true">
          {ticks.map((t) => <span key={t} style={{ bottom: `${(t / top) * 100}%` }}>{compactPeso(t)}</span>)}
        </div>
        <div className="month-chart-area">
          {ticks.map((t) => <div key={t} className={`gridline${t === 0 ? ' baseline' : ''}`} style={{ bottom: `${(t / top) * 100}%` }} aria-hidden="true" />)}
          {empty && <p className="month-chart-empty">No rent or expenses recorded in these months yet.</p>}
          <div className="month-chart-columns">
            {values.map((m, i) => {
              const name = monthName(m.month);
              const soFar = m.month === current;
              const label = `${name.long}${soFar ? ' (so far)' : ''}: rent received ${peso(m.income)}, expenses ${peso(m.expenses)}, net ${peso(m.net)}`;
              const align = i < values.length / 2 ? 'right' : 'left'; // which side of the month the tooltip goes
              return (
                <div key={m.month} className={`month-col${active === i ? ' is-active' : ''}`} tabIndex={0} aria-label={label}
                  onMouseEnter={() => setActive(i)} onFocus={() => setActive(i)} onBlur={() => setActive(null)}>
                  <div className="bars">
                    {SERIES.map(([key]) => (
                      <span key={key} className={`bar bar-${key}`} style={{ height: m[key] > 0 ? `max(2px, ${(m[key] / top) * 100}%)` : 0 }} />
                    ))}
                  </div>
                  {active === i && (
                    <div className={`month-tip tip-${align}`} role="presentation">
                      <strong>{name.long}{soFar && <em> · so far</em>}</strong>
                      {SERIES.map(([key, text]) => (
                        <span key={key}><i className={`swatch swatch-${key}`} />{text}<b>{peso(m[key])}</b></span>
                      ))}
                      <span className="tip-net">Net<b className={m.net < 0 ? 'neg' : ''}>{peso(m.net)}</b></span>
                    </div>
                  )}
                </div>
              );
            })}
          </div>
        </div>
      </div>
      <div className="month-chart-labels" aria-hidden="true">
        {values.map((m, i) => {
          const name = monthName(m.month);
          return (
            <span key={m.month} className={active === i ? 'is-active' : ''}>
              {name.short}{(name.first || i === 0) && <small>{name.year}</small>}
            </span>
          );
        })}
      </div>

      {showTable && (
        <div className="table-wrap mt-4">
          <table className="compact-table">
            <thead><tr><th>Month</th><th>Rent received</th><th>Expenses</th><th>Net</th></tr></thead>
            <tbody>
              {[...values].reverse().map((m) => (
                <tr key={m.month}>
                  <td>{monthName(m.month).long}{m.month === current && <span className="text-slate-400"> (so far)</span>}</td>
                  <td>{peso(m.income)}</td>
                  <td>{peso(m.expenses)}</td>
                  <td className={m.net < 0 ? 'font-bold text-red-700' : 'font-bold'}>{peso(m.net)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}
