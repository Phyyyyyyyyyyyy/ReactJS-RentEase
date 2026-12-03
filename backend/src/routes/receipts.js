/**
 * Official receipts: any confirmed payment has one -> GET /payments/<payment>/receipt/
 *
 * Tenants pay the owner's own GCash (or in person); see routes/payments.js.
 * There is no online checkout: the old sandbox one confirmed payments without
 * any money moving, so it was removed.
 */
import { Router } from 'express';
import { ledgerFor, person, tenanciesFor } from '../billing.js';
import { endpoint, notFound } from '../lib/http.js';
import { iso, money } from '../lib/format.js';
import { displayName, userBrief } from '../users.js';
import { METHOD_LABEL } from './payments.js';

export default function receiptsRoutes(db) {
  const router = Router();

  const positiveId = (value) => {
    const n = Number(value);
    if (!Number.isSafeInteger(n) || n <= 0) throw notFound();
    return n;
  };

  endpoint(router, '/payments/:id/receipt/', {
    roles: ['tenant', 'owner', 'manager'],
    GET: async (req) => {
      const p = await db.get(
        `SELECT pay.*, a.tenant_id, a.unit_id, u.name AS unit_name, p.name AS property_name, p.address, p.city,
           p.owner_id, p.manager_id,
           t.username AS t_username, t.first_name AS t_first_name, t.last_name AS t_last_name, t.email AS t_email,
           t.phone AS t_phone, t.profile_photo AS t_profile_photo,
           o.username AS o_username, o.first_name AS o_first_name, o.last_name AS o_last_name
         FROM payments pay JOIN applications a ON a.id = pay.tenancy_id JOIN units u ON u.id = a.unit_id
         JOIN properties p ON p.id = u.property_id JOIN users t ON t.id = a.tenant_id JOIN users o ON o.id = p.owner_id
         WHERE pay.id = ? AND pay.status = 'confirmed'`,
        [positiveId(req.params.id)],
      );
      // Only the tenant who paid, and the owner or manager of the property, can see a receipt.
      const me = req.user.id;
      if (!p || (me !== p.tenant_id && me !== p.owner_id && me !== p.manager_id)) throw notFound();
      const [tenancy] = await tenanciesFor(db, { id: p.tenancy_id });
      const ledger = tenancy ? await ledgerFor(db, tenancy) : null;
      return {
        receipt: {
          number: `RE-${String(p.id).padStart(6, '0')}`,
          amount: money(p.amount),
          method: p.method,
          method_display: METHOD_LABEL[p.method],
          reference_number: p.reference_number,
          paid_on: p.paid_on,
          confirmed_at: iso(p.reviewed_at || p.created_at),
          note: p.note,
          tenant: userBrief(person(p, 't', p.tenant_id), { contact: true }),
          received_by: displayName(person(p, 'o', p.owner_id)),
          property: { name: p.property_name, address: p.address, city: p.city },
          unit: p.unit_name,
          balance_now: ledger ? money(ledger.balance) : null,
          credit_now: ledger ? money(ledger.credit) : null,
        },
      };
    },
  });

  return router;
}
