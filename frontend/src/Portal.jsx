import { useEffect, useState } from 'react';
import Billing from './Billing.jsx';
import { LiveUpi } from './LiveUpi.jsx';
import { post, request } from './portalApi.js';

export default function Portal() {
  const [profile, setProfile] = useState(null);
  const [merchants, setMerchants] = useState([]);
  const [register, setRegister] = useState(false);
  const [busy, setBusy] = useState(true);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');

  async function loadProfile() {
    const account = await request('/me');
    setProfile(account);
    if (account.role === 'ADMIN') {
      setMerchants(await request('/admin/merchants'));
    }
  }

  useEffect(() => {
    loadProfile().catch(failure => {
      if (failure.status !== 401) setError(failure.message);
    }).finally(() => setBusy(false));
  }, []);

  async function perform(action) {
    setBusy(true);
    setError('');
    setNotice('');
    try {
      await action();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  function submit(event) {
    event.preventDefault();
    const fields = Object.fromEntries(new FormData(event.currentTarget));
    perform(async () => {
      if (register) {
        await post('/register', fields);
        setNotice('Registration received. An administrator must approve your account before you can sign in.');
        setRegister(false);
      } else {
        await post('/login', fields, true);
        await loadProfile();
      }
    });
  }

  function review(id, decision) {
    perform(async () => {
      await post(`/admin/merchants/${id}/review`, { decision });
      setMerchants(await request('/admin/merchants'));
      setNotice(decision === 'approve' ? 'Merchant approved.' : 'Merchant rejected.');
    });
  }

  return <>
    <h1>{profile ? (profile.role === 'ADMIN' ? 'Merchant approvals' : 'Merchant account') : (register ? 'Register as a merchant' : 'Sign in')}</h1>
    {notice && <p role="status">{notice}</p>}
    {error && <p role="alert" className="error">{error}</p>}
    {profile ? <>
      <p>Signed in as {profile.email}</p>
      {profile.role === 'ADMIN' ? (
        merchants.length ? <ul className="review-list">
          {merchants.map(merchant => <li key={merchant.id}>
            <span>{merchant.email}</span>
            <button className="primary" type="button" disabled={busy} onClick={() => review(merchant.id, 'approve')}>Approve</button>
            <button type="button" disabled={busy} onClick={() => review(merchant.id, 'reject')}>Reject</button>
          </li>)}
        </ul> : <p>No merchant registrations awaiting review.</p>
      ) : <p>Account status: {profile.status.toLowerCase()}</p>}
      <button type="button" disabled={busy} onClick={() => perform(async () => {
        await post('/logout');
        setProfile(null);
        setMerchants([]);
      })}>Sign out</button>
      <Billing admin={profile.role === 'ADMIN'} />
      <LiveUpi admin={profile.role === 'ADMIN'} />
    </> : <form onSubmit={submit}>
      <label>Email<input type="email" name="email" autoComplete="username" maxLength={254} required /></label>
      <label>Password<input type="password" name="password" autoComplete={register ? 'new-password' : 'current-password'}
        minLength={register ? 12 : undefined} maxLength={72} required /></label>
      <button className="primary" disabled={busy}>{register ? 'Request merchant access' : 'Sign in'}</button>
      <button type="button" disabled={busy} onClick={() => {
        setRegister(!register);
        setError('');
        setNotice('');
      }}>{register ? 'Back to sign in' : 'Register as a merchant'}</button>
    </form>}
  </>;
}
