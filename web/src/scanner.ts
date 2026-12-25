import { readdir, stat } from 'node:fs/promises';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { folders, type DB } from './db.js';
import { probe, thumbnail } from './media.js';
import type { Scan } from './types.js';
const extensions = new Set(['.mp4','.m4v','.mkv','.webm','.mov','.avi','.ts','.mpeg','.mpg','.ogv']);
export function createScanner(db: DB, data: string) {
  let state: Scan = { status: 'idle', count: 0, errors: [] };
  async function run(): Promise<void> {
    for (const root of folders(db)) {
      const seen = new Set<string>();
      let healthy = true;
      async function walk(directory: string): Promise<void> {
        const entries = await readdir(directory, { withFileTypes: true });
        for (const entry of entries) {
          const file = path.join(directory, entry.name);
          if (entry.isDirectory()) { try { await walk(file); } catch { healthy = false; state.errors.push(`Cannot read ${file}`); } }
          else if (entry.isFile() && extensions.has(path.extname(file).toLowerCase())) {
            try {
              const info = await stat(file);
              const id = createHash('sha256').update(file).digest('hex').slice(0,24);
              seen.add(id);
              const existing = db.prepare('SELECT modified,size FROM videos WHERE id=?').get(id);
              if (!existing || existing.modified !== info.mtimeMs || existing.size !== info.size) {
                const meta = await probe(file);
                db.prepare(`INSERT INTO videos(id,folderId,path,name,relativePath,size,modified,duration,width,height) VALUES(?,?,?,?,?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET size=excluded.size,modified=excluded.modified,duration=excluded.duration,width=excluded.width,height=excluded.height`).run(id,root.id,file,entry.name,path.relative(root.path,file),info.size,info.mtimeMs,meta.duration,meta.width,meta.height);
                try { await thumbnail(file,path.join(data,'thumbnails',`${id}.jpg`)); } catch { /* Optional tool or unsupported file. */ }
              }
              state.count++;
            } catch { healthy = false; state.errors.push(`Cannot index ${file}`); }
          }
        }
      }
      try {
        await walk(root.path);
        if (healthy) for (const row of db.prepare('SELECT id FROM videos WHERE folderId=?').all(root.id)) {
          if (typeof row.id === 'string' && !seen.has(row.id)) db.prepare('DELETE FROM videos WHERE id=?').run(row.id);
        }
      } catch { state.errors.push(`Folder unavailable: ${root.path}`); }
    }
    state.status = state.errors.length ? 'failed' : 'complete';
  }
  return { status: () => state, start: () => {
    if (state.status === 'running') return state;
    state = { status: 'running', count: 0, errors: [] };
    void run().catch(() => { state.status = 'failed'; state.errors.push('Scan failed. Please retry.'); });
    return state;
  } };
}
