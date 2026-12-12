import { useEffect, useState } from 'react';
import { post, request } from './portalApi.js';
import { formatAmount, minorAmount } from './money.js';

export function LiveUpi({ admin }) {
  const [data, setData] = useState(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const path = admin ? '/admin/live/reviews' : '/live';

  useEffect(() => {
    const abort = new AbortController();
    request(path, { signal: abort.signal }).then(setData).catch(failure => {
      if (!abort.signal.aborted && failure.status !== 404) setError(failure.message);
    });
    return () => abort.abort();
  }, [path]);

  async function submit(event, action) {
    event.preventDefault();
    const form = event.currentTarget;
    const fields = new FormData(form);
    const decision = event.nativeEvent.submitter?.value;
    setBusy(true);
    setError('');
    try {
      await action(fields, decision);
      form.reset();
      setData(await request(path));
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  if (!data) return error ? <p className="error" role="alert">{error}</p> : null;

  return <section className="billing">
    <h2>{admin ? 'UPI payment review' : 'Live UPI'}</h2>
    {error && <p className="error" role="alert">{error}</p>}
    {admin ? <>
      {!data.length && <p>No UPI payments awaiting review.</p>}
      {data.map(order => <article key={order.id} className="order">
        <strong>{order.email} · {formatAmount(order.amountMinor)}</strong>
        <dl>
          <dt>Client reference</dt><dd>{order.clientReference}</dd>
          <dt>Payee UPI ID</dt><dd>{order.vpa}</dd>
          <dt>Submitted UTR</dt><dd>{order.utr}</dd>
        </dl>
        <form onSubmit={event => submit(event, (fields, decision) => post(`${path}/${order.id}`, {
          utr: order.utr, decision, evidence: fields.get('evidence'),
          verifiedAmountMinor: decision === 'approve' ? minorAmount(fields.get('amount')) : null,
        }))}>
          <label>Bank evidence reference or rejection reason<input name="evidence" maxLength={500} required /></label>
          <label>Verified amount (INR) for approval<input name="amount" type="number" min="1" step="0.01" /></label>
          <div className="billing-actions">
            <button className="primary" value="approve" disabled={busy}>Approve payment</button>
            <button value="reject" disabled={busy}>Reject payment</button>
          </div>
        </form>
      </article>)}
    </> : <>
      <h3>Add a UPI account</h3>
      <form onSubmit={event => submit(event, fields => post('/live/accounts', {
        payeeName: fields.get('name'), vpa: fields.get('vpa'),
      }))}>
        <div className="fields">
          <label>Payee name<input name="name" maxLength={80} required /></label>
          <label>UPI ID<input name="vpa" maxLength={111} required /></label>
        </div>
        <button className="primary" disabled={busy}>Add UPI account</button>
      </form>
      {data.accounts.length > 0 && <>
        <h3>Create a payment order</h3>
        <form onSubmit={event => submit(event, fields => post('/live/orders', {
          accountId: fields.get('account'), clientReference: fields.get('reference'),
          amountMinor: minorAmount(fields.get('amount')),
        }))}>
          <label>UPI account<select name="account">
            {data.accounts.map(account => <option key={account.id} value={account.id}>{account.payeeName} · {account.vpa}</option>)}
          </select></label>
          <div className="fields">
            <label>Client reference<input name="reference" maxLength={64} required /></label>
            <label>Amount (INR)<input name="amount" type="number" min="1" max="100000" step="0.01" required /></label>
          </div>
          <button className="primary" disabled={busy}>Create payment order</button>
        </form>
      </>}
      <h3>Payment orders</h3>
      {!data.orders.length && <p>No live UPI orders yet.</p>}
      {data.orders.map(order => <article key={order.id} className="order">
        <p><strong>{order.clientReference}</strong> · {formatAmount(order.amountMinor)} · {order.status.toLowerCase()}</p>
        <a className="checkout-link" href={order.checkoutUrl}>Open payment checkout →</a>
      </article>)}
    </>}
  </section>;
}

export function LiveCheckout({ id }) {
  const [order, setOrder] = useState(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const path = '/api/live/pay/' + id;

  async function refresh(signal) {
    const response = await fetch(path, { signal, cache: 'no-store' });
    if (!response.ok) throw new Error('Payment checkout is unavailable.');
    setOrder(await response.json());
  }

  useEffect(() => {
    const abort = new AbortController();
    refresh(abort.signal).catch(failure => {
      if (!abort.signal.aborted) setError(failure.message);
    });
    return () => abort.abort();
  }, [path]);

  useEffect(() => {
    if (order?.status !== 'PENDING') return;
    const timeout = window.setTimeout(() => {
      setOrder(current => current?.status === 'PENDING'
        ? { ...current, status: 'EXPIRED', upiIntent: null }
        : current);
    }, Math.max(0, Date.parse(order.expiresAt) - Date.now()));
    return () => window.clearTimeout(timeout);
  }, [order]);

  async function submit(event) {
    event.preventDefault();
    setBusy(true);
    setError('');
    const utr = new FormData(event.currentTarget).get('utr');
    try {
      const response = await fetch(path + '/utr', {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ utr }),
      });
      if (!response.ok) {
        const problem = await response.json().catch(() => ({}));
        throw new Error(problem.detail || 'The payment reference could not be submitted.');
      }
      await refresh();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  return <>
    <h1>UPI checkout</h1>
    {error && <p className="error" role="alert">{error}</p>}
    {!order && !error && <p role="status">Loading checkout…</p>}
    {order && <>
      <div className="order"><strong>{formatAmount(order.amountMinor)}</strong><p>Payee {order.payeeName}</p></div>
      {order.upiIntent && <>
        <p><a href={order.upiIntent} className="checkout-link">Open UPI app</a></p>
        <form onSubmit={submit}>
          <label>12-digit UTR from your UPI app<input name="utr" inputMode="numeric" pattern="[0-9]{12}" required /></label>
          <button className="primary" disabled={busy}>Submit payment reference</button>
        </form>
      </>}
      {order.status === 'REVIEW' && <p role="status">Payment reference submitted. Awaiting bank verification.</p>}
      {order.status === 'PAID' && <p role="status">Payment verified.</p>}
      {order.status === 'EXPIRED' && <p role="status">Checkout expired.</p>}
      {order.status === 'REVIEW' && <button type="button" onClick={() => refresh().catch(failure => setError(failure.message))}>Refresh status</button>}
    </>}
  </>;
}
