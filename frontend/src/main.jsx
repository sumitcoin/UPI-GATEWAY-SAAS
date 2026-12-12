import { useEffect, useState } from 'react';
import { createRoot } from 'react-dom/client';
import Portal from './Portal.jsx';
import { LiveCheckout } from './LiveUpi.jsx';
import './styles.css';

const outcomes = [
  ['success', 'Successful payment'],
  ['failed', 'Failed payment'],
  ['pending', 'Pending payment'],
  ['expired', 'Expired order'],
  ['timeout', 'Provider timeout'],
  ['invalid_reference', 'Invalid reference'],
];

async function api(path, options) {
  const response = await fetch('/api' + path, options);
  const payload = await response.json();
  if (response.status === 504 && payload.data) {
    return { order: payload.data, notice: 'Simulated provider timeout.' };
  }
  if (!response.ok) {
    throw new Error(payload.detail || payload.message || `Request failed (HTTP ${response.status}).`);
  }
  return { order: payload.data };
}

function send(body, headers = {}) {
  return {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', ...headers },
    body: JSON.stringify(body),
  };
}

function OrderDetails({ order }) {
  const total = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' }).format(order.amount);
  return <div className="order">
    <div className="order-heading">
      <strong>{total}</strong>
      <span className={`status ${order.status}`}>{order.status}</span>
    </div>
    <dl>
      <dt>Client reference</dt><dd>{order.client_order_id}</dd>
      <dt>Gateway order ID</dt><dd>{order.order_id}</dd>
      <dt>Expires</dt><dd>{new Date(order.expires_at).toLocaleString()}</dd>
    </dl>
  </div>;
}

function Merchant() {
  const [credentials, setCredentials] = useState({ key: '', secret: '' });
  const [task, setTask] = useState('create');
  const [order, setOrder] = useState(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  async function submit(event) {
    event.preventDefault();
    setBusy(true);
    setError('');
    setOrder(null);
    const form = new FormData(event.currentTarget);
    const headers = { 'X-Api-Key': credentials.key, 'X-Api-Secret': credentials.secret };
    try {
      const result = task === 'create'
        ? await api('/v1/orders', send({ client_order_id: form.get('reference'), amount: form.get('amount') }, headers))
        : await api('/v1/orders/' + encodeURIComponent(form.get('reference')), { headers });
      setOrder(result.order);
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  function selectTask(next) {
    setTask(next);
    setError('');
    setOrder(null);
  }

  return <>
    <p className="eyebrow">Sandbox</p>
    <h1>Test orders</h1>
    <p className="intro">Create a test payment, open its checkout, and look up the outcome by order ID or client reference.</p>
    <div className="tabs" aria-label="Order action">
      <button type="button" aria-pressed={task === 'create'} disabled={busy} onClick={() => selectTask('create')}>Create order</button>
      <button type="button" aria-pressed={task === 'lookup'} disabled={busy} onClick={() => selectTask('lookup')}>Look up order</button>
    </div>
    <form onSubmit={submit}>
      <div className="fields">
        <label>Sandbox API key
          <input autoComplete="off" required value={credentials.key}
            onChange={event => setCredentials({ ...credentials, key: event.target.value })} />
        </label>
        <label>Sandbox API secret
          <input type="password" autoComplete="off" required value={credentials.secret}
            onChange={event => setCredentials({ ...credentials, secret: event.target.value })} />
        </label>
      </div>
      <div className="fields" key={task}>
        <label>{task === 'create' ? 'Client reference' : 'Order ID or client reference'}
          <input name="reference" required maxLength={64} pattern={'[A-Za-z0-9_' + '\\-' + ']+'} />
        </label>
        {task === 'create' && <label>Amount (INR)
          <input name="amount" type="number" required min="1" max="100000" step="0.01" placeholder="125.50" />
        </label>}
      </div>
      <button className="primary" disabled={busy}>{busy ? 'Working…' : task === 'create' ? 'Create test order' : 'Find order'}</button>
    </form>
    {error && <p role="alert" className="error">{error}</p>}
    {order && <section aria-label="Order result">
      <OrderDetails order={order} />
      <a className="checkout-link" href={order.payment_url}>Open sandbox checkout →</a>
    </section>}
  </>;
}

function Checkout({ id }) {
  const path = '/sandbox/pay/' + id;
  const [order, setOrder] = useState(null);
  const [outcome, setOutcome] = useState('success');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');

  useEffect(() => {
    const controller = new AbortController();
    api(path, { signal: controller.signal }).then(result => setOrder(result.order))
      .catch(failure => { if (!controller.signal.aborted) setError(failure.message); });
    return () => controller.abort();
  }, [path]);

  async function submit(event) {
    event.preventDefault();
    setBusy(true);
    setError('');
    setNotice('');
    try {
      const result = await api(path + '/simulate', send({ outcome }));
      setOrder(result.order);
      setNotice(result.notice || 'Simulation recorded.');
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  return <>
    <p className="eyebrow">Sandbox</p>
    <h1>Test checkout</h1>
    <p className="intro">Simulate a payment outcome without moving money.</p>
    {order && <OrderDetails order={order} />}
    {!order && !error && <p role="status">Loading order…</p>}
    {order?.status === 'pending' && !order.simulated_at && <form onSubmit={submit}>
      <label>Simulated outcome
        <select value={outcome} onChange={event => setOutcome(event.target.value)}>
          {outcomes.map(([value, label]) => <option key={value} value={value}>{label}</option>)}
        </select>
      </label>
      <button className="primary" disabled={busy}>{busy ? 'Simulating…' : 'Simulate payment'}</button>
    </form>}
    {notice && <p role="status">{notice}</p>}
    {error && <p className="error" role="alert">{error}</p>}
  </>;
}

const checkout = window.location.pathname.match(/^\/sandbox\/pay\/([0-9a-f-]{36})\/?$/i);
const liveCheckout = window.location.pathname.match(/^\/pay\/([0-9a-f-]{36})\/?$/i);
let page = <Merchant />;
if (checkout) page = <Checkout id={checkout[1]} />;
if (liveCheckout) page = <LiveCheckout id={liveCheckout[1]} />;
if (window.location.pathname === '/portal') page = <Portal />;
createRoot(document.getElementById('root')).render(
  <>
    <header>
      <a href="/">UPI Gateway</a>
      <a href="/portal">Merchant portal</a>
    </header>
    <main>{page}</main>
  </>,
);
