import http from 'node:http';
import https from 'node:https';
import { readFileSync } from 'node:fs';
import { createApi, configureProvider } from './api.mjs';
import { openStore } from './store.mjs';
import { createLocalOcr } from './ocr.mjs';

const env = process.env;
const host = env.PILLBOX_HOST ?? '127.0.0.1';
const port = Number(env.PILLBOX_PORT ?? '8787');
const directTls = Boolean(env.PILLBOX_TLS_CERT && env.PILLBOX_TLS_KEY);
if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error('Invalid PILLBOX_PORT');
if (Boolean(env.PILLBOX_TLS_CERT) !== Boolean(env.PILLBOX_TLS_KEY)) throw new Error('Set both TLS certificate and key');
if (!directTls && (env.PILLBOX_REVERSE_PROXY !== '1' || !['127.0.0.1', '::1'].includes(host))) {
  throw new Error('Use a TLS certificate/key or enable PILLBOX_REVERSE_PROXY=1 on loopback behind an HTTPS reverse proxy');
}
const provider = configureProvider(env.PILLBOX_PROVIDER_URL, env.PILLBOX_PROVIDER_TOKEN);
const store = openStore();
const api = createApi(store, { provider, recognizeOcr: createLocalOcr() });
const options = { requestTimeout: 25_000, headersTimeout: 10_000, maxHeaderSize: 8192 };
const server = directTls
  ? https.createServer({ ...options, minVersion: 'TLSv1.2',
    cert: readFileSync(env.PILLBOX_TLS_CERT), key: readFileSync(env.PILLBOX_TLS_KEY) }, api)
  : http.createServer(options, api);
server.listen(port, host, () => console.log('Pillbox backend listening on ' + host + ':' + port + (directTls ? ' (HTTPS)' : ' (local proxy upstream)')));
for (const signal of ['SIGINT', 'SIGTERM']) {
  process.once(signal, () => server.close(() => store.close()));
}
