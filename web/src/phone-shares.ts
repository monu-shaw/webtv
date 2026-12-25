import { randomBytes, randomUUID } from 'node:crypto';
import { Readable } from 'node:stream';
import type { FastifyInstance, FastifyReply, FastifyRequest } from 'fastify';
import type { WebSocket } from 'ws';
import { parseRange } from './paths.js';
import type { Video } from './types.js';

export const CHUNK_BYTES = 256 * 1024;
interface Metadata { name: string; size: number; mime: string; sharedBy: string; duration?: number; width?: number; height?: number }
interface Pending { length: number; resolve: (bytes: Buffer) => void; reject: (error: Error) => void }
interface Share { token: string; video: Video; mime: string; socket: WebSocket | null; expiry: NodeJS.Timeout | null; pending: Map<string, Pending>; streams: number }
class RelayError extends Error {
  constructor(message: string, readonly statusCode = 503) { super(message); }
}

/** Source capability tokens stay on the phone. File bytes never touch the database or disk. */
export function createPhoneShares(app: FastifyInstance, options: { chunkTimeout?: number; offlineExpiry?: number } = {}) {
  const shares = new Map<string, Share>();
  const chunkTimeout = options.chunkTimeout ?? 15000;
  const offlineExpiry = options.offlineExpiry ?? 45000;
  const authenticated = (share: Share | undefined, request: FastifyRequest) => share && request.headers.authorization === `Bearer ${share.token}`;

  function rejectPending(share: Share) {
    for (const pending of [...share.pending.values()]) pending.reject(new RelayError('Phone disconnected; keep sharing active on the phone'));
  }
  function remove(id: string) {
    const share = shares.get(id);
    if (!share) return;
    shares.delete(id);
    if (share.expiry) clearTimeout(share.expiry);
    rejectPending(share);
    share.socket?.terminate();
  }
  function expire(id: string, share: Share) {
    if (share.expiry) clearTimeout(share.expiry);
    share.expiry = setTimeout(() => remove(id), offlineExpiry);
    share.expiry.unref();
  }

  app.get('/api/phone-shares', async (_request, reply) => reply.header('Cache-Control', 'no-store')
    .send([...shares.values()].filter(share => share.socket?.readyState === 1).map(share => share.video)));

  app.post<{ Body: Metadata }>('/api/phone-shares', {
    schema: { body: { type: 'object', required: ['name','size','mime','sharedBy'], additionalProperties: false, properties: {
      name: { type: 'string', minLength: 1, maxLength: 512 }, size: { type: 'integer', minimum: 1, maximum: Number.MAX_SAFE_INTEGER },
      mime: { type: 'string', pattern: '^(video/[a-z0-9.+-]+|application/octet-stream)$', maxLength: 100 },
      sharedBy: { type: 'string', minLength: 1, maxLength: 80 }, duration: { type: 'number', minimum: 0, maximum: 1e9 },
      width: { type: 'integer', minimum: 1, maximum: 16384 }, height: { type: 'integer', minimum: 1, maximum: 16384 },
    } } },
  }, async (request, reply) => {
    if (shares.size >= 32) return reply.code(429).send({ error: 'Too many phone shares; stop another share first' });
    const id = `phone-${randomUUID()}`;
    const meta = request.body;
    const share: Share = {
      token: randomBytes(32).toString('hex'), mime: meta.mime, socket: null, expiry: null, pending: new Map(), streams: 0,
      video: { id, folderId: 'phone-shares', name: meta.name, relativePath: meta.name, size: meta.size, modified: Date.now(),
        duration: meta.duration ?? null, width: meta.width ?? null, height: meta.height ?? null,
        position: 0, completed: 0, watchedAt: null, source: 'phone', sharedBy: meta.sharedBy },
    };
    shares.set(id, share);
    expire(id, share);
    return reply.code(201).header('Cache-Control', 'no-store').send({ id, token: share.token, chunkBytes: CHUNK_BYTES });
  });
  app.delete<{ Params: { id: string } }>('/api/phone-shares/:id', async (request, reply) => {
    if (!authenticated(shares.get(request.params.id), request)) return reply.code(403).send({ error: 'Invalid share capability' });
    remove(request.params.id);
    return reply.code(204).send();
  });
  app.get<{ Params: { id: string } }>('/api/phone-shares/:id/source', {
    websocket: true,
    preValidation: async (request, reply) => {
      const origin = request.headers.origin;
      if (origin) {
        try { if (new URL(origin).host !== request.headers.host) return reply.code(403).send(); }
        catch { return reply.code(403).send(); }
      }
      const share = shares.get(request.params.id);
      if (!share) return reply.code(404).send({ error: 'Share expired; register again' });
      if (!authenticated(share, request)) return reply.code(403).send({ error: 'Invalid share capability' });
      if (share.socket?.readyState === 1) return reply.code(409).send({ error: 'Phone is already connected' });
    },
  }, (socket, request) => {
    const id = request.params.id;
    const share = shares.get(id);
    if (!share || share.socket?.readyState === 1) { socket.close(1008); return; }
    if (share.expiry) clearTimeout(share.expiry);
    share.expiry = null;
    share.socket = socket;
    let alive = true;
    const heartbeat = setInterval(() => {
      if (!alive) { socket.terminate(); return; }
      alive = false;
      socket.ping();
    }, 15000);
    heartbeat.unref();
    socket.on('pong', () => { alive = true; });
    socket.on('message', (data, binary) => {
      if (binary) { socket.close(1003); return; }
      try {
        const message = JSON.parse(data.toString()) as { type?: string; requestId?: string };
        if (message.type === 'stop') remove(id);
        else if (message.type === 'read-error' && typeof message.requestId === 'string') {
          share.pending.get(message.requestId)?.reject(new RelayError('Phone could not read the selected video', 502));
        }
      } catch { socket.close(1008, 'Invalid source message'); }
    });
    socket.on('error', () => { socket.terminate(); });
    socket.on('close', () => {
      clearInterval(heartbeat);
      if (share.socket !== socket) return;
      share.socket = null;
      rejectPending(share);
      if (shares.get(id) === share) expire(id, share);
    });
    socket.send(JSON.stringify({ type: 'ready', chunkBytes: CHUNK_BYTES }));
  });

  app.addContentTypeParser('application/octet-stream', { parseAs: 'buffer', bodyLimit: CHUNK_BYTES }, (_request, body, done) => done(null, body));
  app.post<{ Params: { id: string; requestId: string }; Body: Buffer }>('/api/phone-shares/:id/chunks/:requestId', { bodyLimit: CHUNK_BYTES }, async (request, reply) => {
    const share = shares.get(request.params.id);
    if (!authenticated(share, request)) return reply.code(403).send({ error: 'Invalid share capability' });
    const pending = share?.pending.get(request.params.requestId);
    if (!pending) return reply.code(410).send({ error: 'Read was cancelled or expired' });
    if (!Buffer.isBuffer(request.body) || request.body.length !== pending.length) {
      pending.reject(new RelayError('Phone returned an incomplete video chunk', 502));
      return reply.code(400).send({ error: 'Incorrect chunk length' });
    }
    pending.resolve(request.body);
    return reply.code(204).send();
  });

  function read(share: Share, offset: number, length: number, signal: AbortSignal): Promise<Buffer> {
    return new Promise((resolve, reject) => {
      const socket = share.socket;
      if (!socket || socket.readyState !== 1 || signal.aborted) { reject(new RelayError('Phone is offline')); return; }
      const requestId = randomUUID();
      const finish = (error?: Error, bytes?: Buffer) => {
        if (!share.pending.delete(requestId)) return;
        clearTimeout(timer);
        signal.removeEventListener('abort', abort);
        if (error) {
          if (socket.readyState === 1) socket.send(JSON.stringify({ type: 'cancel', requestId }));
          reject(error);
        } else resolve(bytes!);
      };
      const abort = () => finish(new RelayError('Playback request cancelled'));
      const timer = setTimeout(() => finish(new RelayError('Phone did not respond in time', 504)), chunkTimeout);
      share.pending.set(requestId, { length, resolve: bytes => finish(undefined, bytes), reject: error => finish(error) });
      signal.addEventListener('abort', abort, { once: true });
      socket.send(JSON.stringify({ type: 'read', requestId, offset, length }), error => { if (error) finish(new RelayError('Phone disconnected')); });
    });
  }

  async function stream(id: string, request: FastifyRequest, reply: FastifyReply) {
    const share = shares.get(id);
    if (!share) return reply.code(404).send({ error: 'Phone share is no longer available' });
    if (share.socket?.readyState !== 1) return reply.code(503).send({ error: 'Phone is reconnecting; try again shortly' });
    const size = share.video.size;
    const range = request.headers.range;
    const bounds = range ? parseRange(range, size) : { start: 0, end: size - 1 };
    reply.header('Accept-Ranges', 'bytes').header('Cache-Control', 'no-store');
    if (!bounds) return reply.code(416).header('Content-Range', `bytes */${size}`).send();
    if (request.method === 'HEAD') {
      reply.type(share.mime).header('Content-Length', bounds.end - bounds.start + 1);
      if (range) reply.code(206).header('Content-Range', `bytes ${bounds.start}-${bounds.end}/${size}`);
      return reply.send();
    }
    if (share.streams >= 4) return reply.code(429).send({ error: 'Too many viewers for this phone' });
    share.streams++;
    const controller = new AbortController();
    let released = false;
    const cancel = () => {
      if (released) return;
      released = true;
      controller.abort();
      reply.raw.removeListener('close', cancel);
      share.streams--;
    };
    reply.raw.on('close', cancel);
    let first: Buffer;
    try { first = await read(share, bounds.start, Math.min(CHUNK_BYTES, bounds.end - bounds.start + 1), controller.signal); }
    catch (error) {
      cancel();
      throw error;
    }
    reply.type(share.mime).header('Content-Length', bounds.end - bounds.start + 1);
    if (range) reply.code(206).header('Content-Range', `bytes ${bounds.start}-${bounds.end}/${size}`);
    async function* chunks() {
      try {
        yield first;
        for (let offset = bounds!.start + first.length; offset <= bounds!.end; ) {
          const bytes = await read(share!, offset, Math.min(CHUNK_BYTES, bounds!.end - offset + 1), controller.signal);
          offset += bytes.length;
          yield bytes;
        }
      } finally {
        cancel();
      }
    }
    return reply.send(Readable.from(chunks(), { objectMode: false, highWaterMark: CHUNK_BYTES }));
  }

  app.addHook('preClose', async () => { for (const id of shares.keys()) remove(id); });
  return {
    list: () => [...shares.values()].filter(share => share.socket?.readyState === 1).map(share => share.video),
    get: (id: string) => shares.get(id)?.video,
    progress: (id: string, position: number, completed: boolean) => {
      const video = shares.get(id)?.video;
      if (!video) return false;
      video.position = position; video.completed = Number(completed); video.watchedAt = Date.now();
      return true;
    },
    stream,
  };
}
