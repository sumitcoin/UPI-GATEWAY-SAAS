import { useEffect, useState } from 'react';
import { post, request } from './portalApi.js';

const money = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' });

function formatAmount(minor) {
  return money.format(minor / 100);
}

function minorAmount(value) {
  if (!/^\d{1,8}(\.\d{1,2})?$/.test(value)) {
    throw new Error('Enter an amount in INR with up to two decimal places.');
  }
  const [whole, fraction = ''] = value.split('.');
  return Number(whole) * 100 + Number(fraction.padEnd(2, '0'));
}

export default function Billing({ admin }) {
  const [data, setData] = useState(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const path = admin ? '/admin/billing/reviews' : '/billing';

  useEffect(() => {
    const abort = new AbortController();
    request(path, { signal: abort.signal }).then(setData).catch(failure => {
      if (!abort.signal.aborted) setError(failure.message);
    });
    return () => abort.abort();
  }, [path]);

  async function execute(action) {
    setBusy(true);
    setError('');
    try {
      await action();
      setData(await request(path));
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  function submit(event, action) {
    event.preventDefault();
    const form = event.currentTarget;
    const fields = new FormData(form);
    const decision = event.nativeEvent.submitter?.value;
    execute(async () => {
      await action(fields, decision);
      form.reset();
    });
  }

  return <section className="billing" aria-label="Billing">
    <h2>Billing</h2>
    {error && <p role="alert" className="error">{error}</p>}
    {!data && !error && <p role="status">Loading billing…</p>}
    {data && (admin ? <>
      <h3>Create a plan</h3>
      <form onSubmit={event => submit(event, fields => post('/admin/billing/plans', {
        name: fields.get('name'), interval: fields.get('interval'), amountMinor: minorAmount(fields.get('amount')),
      }))}>
        <label>Plan name<input name="name" maxLength={120} required /></label>
        <div className="fields">
          <label>Billing interval<select name="interval"><option value="monthly">Monthly</option><option value="yearly">Yearly</option></select></label>
          <label>Price (INR)<input name="amount" type="number" min="0.01" max="10000000" step="0.01" required /></label>
        </div>
        <button className="primary" disabled={busy}>Create plan</button>
      </form>
      <h3>Payments awaiting review</h3>
      {!data.length && <p>No payments awaiting review.</p>}
      {data.map(invoice => <article key={invoice.id} className="order">
        <p><strong>{invoice.email}</strong> · {formatAmount(invoice.amountMinor)} · {invoice.planName}</p>
        <p>Payment reference {invoice.paymentReference}</p>
        <form onSubmit={event => submit(event, (fields, decision) => post(`${path}/${invoice.id}`, {
          decision, evidence: fields.get('evidence'),
          confirmedAmountMinor: decision === 'approve' ? minorAmount(fields.get('amount')) : null,
        }))}>
          <label>Bank evidence reference or rejection reason<input name="evidence" maxLength={500} required /></label>
          <label>Verified amount (INR) for approval<input name="amount" type="number" min="0.01" step="0.01" /></label>
          <div className="billing-actions">
            <button className="primary" value="approve" disabled={busy}>Approve payment</button>
            <button value="reject" disabled={busy}>Reject payment</button>
          </div>
        </form>
      </article>)}
    </> : <>
      {!data.instructions && <p>Payment instructions are unavailable.</p>}
      {data.instructions && <p className="payment-instructions">{data.instructions}</p>}
      {data.plans.length > 0 && data.instructions && <form onSubmit={event => submit(event,
        fields => post('/billing/invoices', { planId: fields.get('plan') }))}>
        <label>Plan
          <select name="plan" required>{data.plans.map(plan => <option key={plan.id} value={plan.id}>
            {plan.name} · {formatAmount(plan.amountMinor)} · {plan.billingInterval}
          </option>)}</select>
        </label>
        <button className="primary" disabled={busy}>Request invoice</button>
      </form>}
      <h3>Invoices</h3>
      {!data.invoices.length && <p>No invoices yet.</p>}
      {data.invoices.map(invoice => <article key={invoice.id} className="order">
        <p><strong>{invoice.planName}</strong> · {formatAmount(invoice.amountMinor)} · {invoice.status.toLowerCase()}</p>
        <dl><dt>Invoice ID</dt><dd>{invoice.id}</dd>
          {invoice.paymentReference && <><dt>Payment reference</dt><dd>{invoice.paymentReference}</dd></>}
          {invoice.accessUntil && <><dt>Paid through</dt><dd>{new Date(invoice.accessUntil).toLocaleDateString()}</dd></>}
        </dl>
        {invoice.status === 'ISSUED' && <form onSubmit={event => submit(event, fields =>
          post(`/billing/invoices/${invoice.id}/reference`, { reference: fields.get('reference') }))}>
          <label>Payment reference<input name="reference" minLength={6} maxLength={80} required /></label>
          <div className="billing-actions">
            <button className="primary" disabled={busy}>Submit reference</button>
            <button type="button" disabled={busy} onClick={() => execute(() => post(`/billing/invoices/${invoice.id}/cancel`))}>Cancel invoice</button>
          </div>
        </form>}
      </article>)}
    </>)}
  </section>;
}
