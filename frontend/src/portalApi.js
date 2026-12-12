const base = '/api/portal';

export async function request(path, options) {
  const response = await fetch(base + path, options);
  if (!response.ok) {
    const problem = await response.json().catch(() => ({}));
    const error = new Error(problem.detail || (response.status === 401
      ? 'Sign-in failed. Check your credentials and merchant approval status.'
      : `Request failed (HTTP ${response.status}).`));
    error.status = response.status;
    throw error;
  }
  return response.status === 204 || response.status === 202 ? null : response.json();
}

export async function post(path, data, formEncoded = false) {
  const csrf = await request('/csrf');
  return request(path, {
    method: 'POST',
    headers: {
      [csrf.headerName]: csrf.token,
      'Content-Type': formEncoded ? 'application/x-www-form-urlencoded' : 'application/json',
    },
    body: formEncoded ? new URLSearchParams(data) : JSON.stringify(data),
  });
}
