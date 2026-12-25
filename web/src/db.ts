import { DatabaseSync } from 'node:sqlite';
import { mkdirSync } from 'node:fs';
import path from 'node:path';
import type { Folder, Video } from './types.js';
export function openDatabase(directory: string) {
  mkdirSync(directory, { recursive: true });
  const db = new DatabaseSync(path.join(directory, 'library.sqlite'));
  db.exec(`PRAGMA journal_mode=WAL; PRAGMA foreign_keys=ON;
    CREATE TABLE IF NOT EXISTS folders(id TEXT PRIMARY KEY,path TEXT UNIQUE NOT NULL,name TEXT NOT NULL);
    CREATE TABLE IF NOT EXISTS videos(id TEXT PRIMARY KEY,folderId TEXT NOT NULL REFERENCES folders(id) ON DELETE CASCADE,path TEXT UNIQUE NOT NULL,name TEXT NOT NULL,relativePath TEXT NOT NULL,size INTEGER NOT NULL,modified REAL NOT NULL,duration REAL,width INTEGER,height INTEGER);
    CREATE TABLE IF NOT EXISTS progress(videoId TEXT PRIMARY KEY REFERENCES videos(id) ON DELETE CASCADE,position REAL NOT NULL,completed INTEGER NOT NULL,watchedAt REAL NOT NULL);`);
  return db;
}
export type DB = ReturnType<typeof openDatabase>;
export function folders(db: DB): Folder[] { return db.prepare('SELECT * FROM folders ORDER BY name').all() as unknown as Folder[]; }
export function videos(db: DB): Video[] { return db.prepare(`SELECT v.id,v.folderId,v.name,v.relativePath,v.size,v.modified,v.duration,v.width,v.height,COALESCE(p.position,0) position,COALESCE(p.completed,0) completed,p.watchedAt FROM videos v LEFT JOIN progress p ON p.videoId=v.id ORDER BY v.name COLLATE NOCASE`).all() as unknown as Video[]; }
