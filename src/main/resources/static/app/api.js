// Every request to the backend goes through this file.

const KEY = 'payflow.session';
let session = JSON.parse(sessionStorage.getItem(KEY) || 'null');

export const getSession = () => session;

export function setSession(value) {
  session = value;
  if (value) sessionStorage.setItem(KEY, JSON.stringify(value));
  else sessionStorage.removeItem(KEY);
}

export class ApiError extends Error {
  constructor(status, body) {
    const fields = Object.values(body?.fieldErrors ?? {});
    super(fields.length ? fields.join('. ') : body?.message ?? `Request failed (${status})`);
    this.status = status;
  }
}

/** Returns { status, body } without throwing on 4xx or 5xx. The failure lab needs the raw outcome. */
export async function raw(method, path, { body, headers = {}, token = session?.token } = {}) {
  let response;
  try {
    response = await fetch(`/api/v1${path}`, {
      method,
      headers: {
        ...(body === undefined ? {} : { 'Content-Type': 'application/json' }),
        ...(token ? { Authorization: `Bearer ${token}` } : {}),
        ...headers,
      },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  } catch {
    throw new ApiError(0, { message: 'Cannot reach the server. Check your connection and try again.' });
  }
  const text = await response.text();
  return { status: response.status, body: text ? JSON.parse(text) : null };
}

async function call(method, path, options) {
  const { status, body } = await raw(method, path, options);
  if (status === 401 && session) {
    setSession(null);
    location.hash = '';
    dispatchEvent(new Event('session-ended'));
  }
  if (status >= 400) throw new ApiError(status, body);
  return body;
}

export const get = (path) => call('GET', path);
export const post = (path, body, headers) => call('POST', path, { body, headers });
export const del = (path) => call('DELETE', path);

let sandbox;
/** True when the server offers the mock checkout and sample data. */
export const sandboxEnabled = () =>
  (sandbox ??= raw('GET', '/sandbox', { token: null }).then((r) => r.status === 200, () => false));
