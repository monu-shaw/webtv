import Fastify from 'fastify';
import staticFiles from '@fastify/static';
import websocket from '@fastify/websocket';
import { createReadStream } from 'node:fs';
import { mkdir, realpath, stat } from 'node:fs/promises';
import path from 'node:path';
import { randomUUID } from 'node:crypto';
import { openDatabase, folders, videos } from './db.js';
import { within, parseRange } from './paths.js';
import { createScanner } from './scanner.js';
import { createPhoneShares } from './phone-shares.js';

export async function createApp(options: { data: string; ui: string; logger?: boolean }) {
  const app = Fastify({ logger: options.logger ?? false, bodyLimit: 16384 });
  const db = openDatabase(options.data);
  await mkdir(path.join(options.data,'thumbnails'), { recursive: true });
  const scanner = createScanner(db, options.data);
  // Reject cross-origin mutations while allowing native Android clients without Origin.
  app.addHook('onRequest', async (request, reply) => {
    if (['POST','PUT','DELETE','PATCH'].includes(request.method) && request.headers.origin) {
      try { if (new URL(request.headers.origin).host !== request.headers.host) return reply.code(403).send({ error: 'Cross-origin request rejected' }); }
      catch { return reply.code(403).send({ error: 'Invalid origin' }); }
    }
  });
  app.addHook('onSend', async (_request, reply, payload) => {
    reply.header('X-Content-Type-Options','nosniff');
    reply.header('Content-Security-Policy',"default-src 'self'; img-src 'self' data:; media-src 'self'; style-src 'self'; script-src 'self'; frame-ancestors 'none'");
    return payload;
  });
  app.setErrorHandler((error, _request, reply) => {
    app.log.error(error);
    const status = error instanceof Error && 'statusCode' in error && typeof error.statusCode === 'number' ? error.statusCode : 500;
    reply.code(status).send({ error: status < 500 && error instanceof Error ? error.message : 'Server error' });
  });
  app.get('/api/health', async () => ({ status: 'ok', capabilities: { phoneSharing: true } }));
  await app.register(websocket, { options: { maxPayload: 4096 } });
  const phoneShares = createPhoneShares(app);
  const allVideos = () => [...videos(db), ...phoneShares.list()].sort((a,b) => a.name.localeCompare(b.name));
  app.get('/api/folders', async () => folders(db));
  app.post<{ Body: { path: string } }>('/api/folders', {
    schema: { body: { type: 'object', required: ['path'], additionalProperties: false, properties: { path: { type: 'string', minLength: 1, maxLength: 4096 } } } }
  }, async (request, reply) => {
    if (scanner.status().status === 'running') return reply.code(409).send({ error: 'Wait for the current scan to finish' });
    let location: string;
    try { location = await realpath(path.resolve(request.body.path)); if (!(await stat(location)).isDirectory()) throw new Error(); }
    catch { return reply.code(400).send({ error: 'Enter an accessible folder path on this computer' }); }
    if (folders(db).some(folder => within(folder.path,location) || within(location,folder.path))) return reply.code(409).send({ error: 'This folder overlaps an existing library folder' });
    db.prepare('INSERT INTO folders VALUES(?,?,?)').run(randomUUID(),location,path.basename(location) || location);
    scanner.start();
    return reply.code(201).send(folders(db));
  });
  app.delete<{ Params: { id: string } }>('/api/folders/:id', async (request, reply) => {
    if (scanner.status().status === 'running') return reply.code(409).send({ error: 'Wait for the scan to finish' });
    db.prepare('DELETE FROM folders WHERE id=?').run(request.params.id);
    return reply.code(204).send();
  });
  app.get<{ Querystring: { query?: string; folderId?: string; offset?: string; limit?: string } }>('/api/videos', async request => {
    const q = request.query;
    const list = allVideos().filter(v => (!q.folderId || v.folderId === q.folderId) && (!q.query || v.relativePath.toLowerCase().includes(q.query.toLowerCase())));
    const offset = Math.max(0,Number(q.offset) || 0);
    const limit = Math.min(200,Math.max(1,Number(q.limit) || 100));
    return { items: list.slice(offset,offset + limit), total: list.length };
  });
  app.get('/api/continue-watching', async () => allVideos().filter(v => v.position > 0 && !v.completed).sort((a,b) => (b.watchedAt ?? 0) - (a.watchedAt ?? 0)));
  app.get<{ Params: { id: string } }>('/api/videos/:id', async (request,reply) => allVideos().find(v => v.id === request.params.id) ?? reply.code(404).send({ error: 'Video not found' }));
  app.put<{ Params: { id: string }; Body: { position: number; completed: boolean } }>('/api/progress/:id', {
    schema: { body: { type: 'object', required: ['position','completed'], additionalProperties: false, properties: { position: { type: 'number', minimum: 0, maximum: 1e9 }, completed: { type: 'boolean' } } } }
  }, async (request,reply) => {
    if (phoneShares.progress(request.params.id, request.body.position, request.body.completed)) return { saved: true };
    if (!db.prepare('SELECT id FROM videos WHERE id=?').get(request.params.id)) return reply.code(404).send({ error: 'Video not found' });
    db.prepare('INSERT INTO progress VALUES(?,?,?,?) ON CONFLICT(videoId) DO UPDATE SET position=excluded.position,completed=excluded.completed,watchedAt=excluded.watchedAt').run(request.params.id,request.body.position,Number(request.body.completed),Date.now());
    return { saved: true };
  });
  app.post('/api/library/scans', async (_request,reply) => reply.code(202).send(scanner.start()));
  app.get('/api/library/scans/current', async () => scanner.status());
  app.get<{ Params: { id: string } }>('/api/videos/:id/thumbnail', async (request,reply) => {
    if (!/^[a-f0-9]{24}$/.test(request.params.id)) return reply.code(404).send();
    const file = path.join(options.data,'thumbnails',`${request.params.id}.jpg`);
    try { await stat(file); } catch { return reply.code(404).send(); }
    return reply.type('image/jpeg').send(createReadStream(file));
  });
  app.route<{ Params: { id: string } }>({ method: ['GET','HEAD'], url: '/api/videos/:id/stream', handler: async (request,reply) => {
    if (request.params.id.startsWith('phone-')) return phoneShares.stream(request.params.id, request, reply);
    const row = db.prepare('SELECT v.path,f.path root FROM videos v JOIN folders f ON v.folderId=f.id WHERE v.id=?').get(request.params.id);
    if (!row || typeof row.path !== 'string' || typeof row.root !== 'string') return reply.code(404).send({ error: 'Video not found' });
    let file: string;
    let size: number;
    try { file = await realpath(row.path); if (!within(await realpath(row.root),file)) return reply.code(403).send(); const info = await stat(file); if (!info.isFile()) return reply.code(404).send(); size = info.size; }
    catch { return reply.code(404).send({ error: 'File unavailable; rescan your library' }); }
    const mime: Record<string,string> = { '.mp4':'video/mp4','.m4v':'video/mp4','.webm':'video/webm','.mkv':'video/x-matroska','.mov':'video/quicktime','.avi':'video/x-msvideo','.ogv':'video/ogg','.ts':'video/mp2t','.mpeg':'video/mpeg','.mpg':'video/mpeg' };
    reply.type(mime[path.extname(file).toLowerCase()] ?? 'application/octet-stream').header('Accept-Ranges','bytes').header('Cache-Control','no-cache');
    const range = request.headers.range;
    if (range) {
      const bounds = parseRange(range,size);
      if (!bounds) return reply.code(416).header('Content-Range',`bytes */${size}`).send();
      reply.code(206).header('Content-Range',`bytes ${bounds.start}-${bounds.end}/${size}`).header('Content-Length',bounds.end - bounds.start + 1);
      return request.method === 'HEAD' ? reply.send() : reply.send(createReadStream(file,bounds));
    }
    reply.header('Content-Length',size);
    return request.method === 'HEAD' ? reply.send() : reply.send(createReadStream(file));
  } });
  await app.register(staticFiles, { root: options.ui, prefix: '/' });
  app.addHook('onClose', async () => { db.close(); });
  return app;
}
