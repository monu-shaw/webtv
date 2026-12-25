import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, mkdir, writeFile, rm, symlink } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { createApp } from '../src/app.js';
import { parseRange, within } from '../src/paths.js';

test('range parsing covers suffixes, open ends, clamping and invalid input',() => {
  assert.deepEqual(parseRange('bytes=2-5',10),{start:2,end:5});
  assert.deepEqual(parseRange('bytes=7-',10),{start:7,end:9});
  assert.deepEqual(parseRange('bytes=-3',10),{start:7,end:9});
  assert.deepEqual(parseRange('bytes=0-99',10),{start:0,end:9});
  for (const value of ['bytes=10-','bytes=5-3','bytes=-0','bytes=','bytes=0-1,3-4','junk']) assert.equal(parseRange(value,10),null);
  assert.equal(parseRange('bytes=0-',0),null);
  assert.equal(within('/media','/media-other/video.mp4'),false);
});
test('library scanning, byte streams, progress, symlinks and folder removal',async () => {
  const root = await mkdtemp(path.join(os.tmpdir(),'webtv-'));
  const media = path.join(root,'media'); const ui = path.join(root,'ui');
  await mkdir(media); await mkdir(ui); await writeFile(path.join(ui,'index.html'),'<h1>WebTV</h1>');
  await writeFile(path.join(media,'sample.mp4'),'0123456789');
  const app = await createApp({data:path.join(root,'data'),ui});
  try {
    assert.equal((await app.inject('/')).statusCode,200);
    assert.equal((await app.inject('/api/health')).json().status,'ok');
    assert.equal((await app.inject({method:'POST',url:'/api/folders',payload:{path:media},headers:{origin:'https://evil.example'}})).statusCode,403);
    assert.equal((await app.inject({method:'POST',url:'/api/folders',payload:{path:media}})).statusCode,201);
    for (let i=0;i<300;i++) { if ((await app.inject('/api/library/scans/current')).json().status !== 'running') break; await new Promise(resolve => setTimeout(resolve,10)); }
    const list = (await app.inject('/api/videos')).json();
    assert.equal(list.total,1); const id: string = list.items[0].id;
    const stream = `/api/videos/${id}/stream`;
    assert.equal((await app.inject(stream)).body,'0123456789');
    const partial = await app.inject({url:stream,headers:{range:'bytes=2-5'}});
    assert.equal(partial.statusCode,206); assert.equal(partial.body,'2345'); assert.equal(partial.headers['content-range'],'bytes 2-5/10');
    assert.equal((await app.inject({url:stream,headers:{range:'bytes=-3'}})).body,'789');
    assert.equal((await app.inject({url:stream,headers:{range:'bytes=99-'}})).statusCode,416);
    const head = await app.inject({method:'HEAD',url:stream}); assert.equal(head.body,''); assert.equal(head.headers['content-length'],'10');
    assert.equal((await app.inject({method:'PUT',url:`/api/progress/${id}`,payload:{position:3,completed:false}})).statusCode,200);
    assert.equal((await app.inject('/api/continue-watching')).json()[0].position,3);
    assert.equal((await app.inject({method:'PUT',url:`/api/progress/${id}`,payload:{position:-1,completed:false}})).statusCode,400);
    await rm(path.join(media,'sample.mp4')); await writeFile(path.join(root,'outside.mp4'),'private'); await symlink(path.join(root,'outside.mp4'),path.join(media,'sample.mp4'));
    assert.equal((await app.inject(stream)).statusCode,403);
    // A rescan removes the deleted file while never following its replacement symlink.
    assert.equal((await app.inject({method:'POST',url:'/api/library/scans'})).statusCode,202);
    for (let i=0;i<300;i++) { if ((await app.inject('/api/library/scans/current')).json().status !== 'running') break; await new Promise(resolve => setTimeout(resolve,10)); }
    assert.equal((await app.inject('/api/videos')).json().total,0);
    const folderId = (await app.inject('/api/folders')).json()[0].id;
    assert.equal((await app.inject({method:'DELETE',url:`/api/folders/${folderId}`})).statusCode,204);
    assert.equal((await app.inject('/api/videos')).json().total,0);
  } finally { await app.close(); await rm(root,{recursive:true,force:true}); }
});
