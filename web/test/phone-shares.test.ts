import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, mkdir, readdir, rm } from 'node:fs/promises';
import path from 'node:path';
import { once } from 'node:events';
import Fastify from 'fastify';
import websocket from '@fastify/websocket';
import { createApp } from '../src/app.js';
import { CHUNK_BYTES, createPhoneShares } from '../src/phone-shares.js';

test('phone relay streams exact byte ranges and isolates session progress without creating media files', { timeout: 10000 }, async () => {
  const root = await mkdtemp('/tmp/webtv-phone-test-');
  await mkdir(path.join(root, 'ui'));
  const app = await createApp({ data: path.join(root, 'data'), ui: path.join(root, 'ui') });
  await app.ready();
  const bytes = Buffer.alloc(CHUNK_BYTES * 2 + 37);
  for (let i = 0; i < bytes.length; i++) bytes[i] = i % 251;
  const meta = { name: 'Phone video.mp4', size: bytes.length, mime: 'video/mp4', sharedBy: 'Test phone' };
  const created = await app.inject({ method: 'POST', url: '/api/phone-shares', payload: meta });
  assert.equal(created.statusCode, 201);
  const { id, token } = created.json() as { id: string; token: string };
  assert.equal((await app.inject('/api/videos')).json().total, 0, 'Not visible until source connects');
  await assert.rejects(app.injectWS(`/api/phone-shares/${id}/source`, { headers: { authorization: 'Bearer wrong' } }));
  await assert.rejects(app.injectWS(`/api/phone-shares/${id}/source`, { headers: { authorization: `Bearer ${token}`, origin: 'https://evil.example' } }));
  const reads: { offset: number; length: number }[] = [];
  const uploads: Promise<void>[] = [];
  const socket = await app.injectWS(`/api/phone-shares/${id}/source`, { headers: { authorization: `Bearer ${token}` } }, {
    onOpen: ws => ws.on('message', data => {
      const message = JSON.parse(data.toString()) as { type: string; requestId: string; offset: number; length: number };
      if (message.type !== 'read') return;
      reads.push(message);
      uploads.push(app.inject({ method: 'POST', url: `/api/phone-shares/${id}/chunks/${message.requestId}`,
        headers: { authorization: `Bearer ${token}`, 'content-type': 'application/octet-stream' },
        payload: bytes.subarray(message.offset, message.offset + message.length),
      }).then(response => { assert.equal(response.statusCode, 204); }));
    }),
  });
  try {
    const listing = (await app.inject('/api/videos')).json();
    assert.equal(listing.items[0].source, 'phone');
    assert.equal(listing.items[0].sharedBy, 'Test phone');
    assert.ok(!JSON.stringify(listing).includes(token), 'Source capability must stay private');
    const url = `/api/videos/${id}/stream`;
    const head = await app.inject({ method: 'HEAD', url });
    assert.equal(head.statusCode, 200); assert.equal(head.headers['content-length'], String(bytes.length));
    assert.equal(reads.length, 0, 'HEAD must not read the phone');
    const whole = await app.inject(url);
    assert.equal(whole.statusCode, 200); assert.deepEqual(whole.rawPayload, bytes);
    assert.equal(reads.length, 3);
    assert.ok(reads.every(read => read.length <= CHUNK_BYTES));
    const partial = await app.inject({ url, headers: { range: `bytes=${CHUNK_BYTES - 3}-${CHUNK_BYTES + 11}` } });
    assert.equal(partial.statusCode, 206);
    assert.deepEqual(partial.rawPayload, bytes.subarray(CHUNK_BYTES - 3, CHUNK_BYTES + 12));
    assert.equal((await app.inject({ url, headers: { range: 'bytes=-7' } })).rawPayload.toString('hex'), bytes.subarray(-7).toString('hex'));
    assert.equal((await app.inject({ url, headers: { range: `bytes=${bytes.length}-` } })).statusCode, 416);
    assert.equal((await app.inject({ method: 'PUT', url: `/api/progress/${id}`, payload: { position: 15, completed: false } })).statusCode, 200);
    assert.equal((await app.inject('/api/continue-watching')).json()[0].position, 15);
    assert.equal((await app.inject({ method: 'DELETE', url: `/api/phone-shares/${id}` })).statusCode, 403);
    assert.equal((await app.inject({ method: 'POST', url: `/api/phone-shares/${id}/chunks/unknown`, headers: { authorization: `Bearer ${token}`, 'content-type': 'application/octet-stream' }, payload: Buffer.from('x') })).statusCode, 410);
    assert.equal((await app.inject({ method: 'DELETE', url: `/api/phone-shares/${id}`, headers: { authorization: `Bearer ${token}` } })).statusCode, 204);
    assert.equal((await app.inject('/api/videos')).json().total, 0);
    assert.equal((await app.inject(url)).statusCode, 404);
    await Promise.all(uploads);
    assert.deepEqual((await readdir(path.join(root, 'data'))).filter(file => !file.startsWith('library.sqlite') && file !== 'thumbnails'), []);
    assert.deepEqual(await readdir(path.join(root, 'data', 'thumbnails')), []);
  } finally { socket.terminate(); await app.close(); await rm(root, { recursive: true, force: true }); }
});

test('relay rejects incomplete chunks, times out reads, and preserves progress across reconnection only within the grace period', { timeout: 10000 }, async () => {
  const app = Fastify();
  await app.register(websocket);
  const relay = createPhoneShares(app, { chunkTimeout: 250, offlineExpiry: 500 });
  app.route<{ Params: { id: string } }>({ method: ['GET', 'HEAD'], url: '/stream/:id', handler: (request, reply) => relay.stream(request.params.id, request, reply) });
  await app.ready();
  const { id, token } = (await app.inject({ method: 'POST', url: '/api/phone-shares', payload: { name: 'video.mp4', size: 10, mime: 'video/mp4', sharedBy: 'Phone' } })).json();
  let socket = await app.injectWS(`/api/phone-shares/${id}/source`, { headers: { authorization: `Bearer ${token}` } });
  try {
    assert.equal((await app.inject(`/stream/${id}`)).statusCode, 504);
    const message = once(socket, 'message');
    const response = app.inject(`/stream/${id}`);
    let [raw] = await message;
    let read = JSON.parse(raw.toString());
    // Ignore a cancellation from the preceding timed-out request.
    while (read.type !== 'read') { [raw] = await once(socket, 'message'); read = JSON.parse(raw.toString()); }
    const upload = await app.inject({ method: 'POST', url: `/api/phone-shares/${id}/chunks/${read.requestId}`,
      headers: { authorization: `Bearer ${token}`, 'content-type': 'application/octet-stream' }, payload: Buffer.from('short') });
    assert.equal(upload.statusCode, 400);
    assert.equal((await response).statusCode, 502);
    relay.progress(id, 4, false);
    const source = [...app.websocketServer.clients][0]!;
    const closed = once(source, 'close'); source.terminate(); await closed;
    assert.equal(relay.list().length, 0);
    assert.equal((await app.inject(`/stream/${id}`)).statusCode, 503);
    socket = await app.injectWS(`/api/phone-shares/${id}/source`, { headers: { authorization: `Bearer ${token}` } });
    assert.equal(relay.list()[0]?.position, 4);
    const reconnected = [...app.websocketServer.clients][0]!;
    const closedAgain = once(reconnected, 'close'); reconnected.terminate(); await closedAgain;
    await new Promise(resolve => setTimeout(resolve, 600));
    assert.equal(relay.get(id), undefined);
    assert.equal((await app.inject(`/stream/${id}`)).statusCode, 404);
  } finally { socket.terminate(); await app.close(); }
});

test('cancelled viewers release their read and stream slot immediately', { timeout: 10000 }, async () => {
  const app = Fastify();
  await app.register(websocket);
  const relay = createPhoneShares(app, { chunkTimeout: 2000 });
  app.get<{ Params: { id: string } }>('/stream/:id', (request, reply) => relay.stream(request.params.id, request, reply));
  await app.ready();
  const { id, token } = (await app.inject({ method: 'POST', url: '/api/phone-shares', payload: { name: 'video.mp4', size: 10, mime: 'video/mp4', sharedBy: 'Phone' } })).json();
  const messages: { type: string; requestId: string }[] = [];
  const socket = await app.injectWS(`/api/phone-shares/${id}/source`, { headers: { authorization: `Bearer ${token}` } }, {
    onOpen: ws => ws.on('message', data => messages.push(JSON.parse(data.toString()))),
  });
  async function waitFor(type: string) {
    for (let count = 0; count < 100; count++) {
      const message = messages.find(item => item.type === type);
      if (message) { messages.splice(messages.indexOf(message), 1); return message; }
      await new Promise(resolve => setTimeout(resolve, 5));
    }
    throw new Error(`Missing ${type} message`);
  }
  try {
    // More than the maximum concurrent viewer count; none may leave an occupied slot behind.
    for (let i = 0; i < 6; i++) {
      const controller = new AbortController();
      const cancelled = assert.rejects(app.inject({ url: `/stream/${id}`, signal: controller.signal }));
      const read = await waitFor('read');
      controller.abort();
      await cancelled;
      assert.equal((await waitFor('cancel')).requestId, read.requestId);
    }
  } finally { socket.terminate(); await app.close(); }
});
