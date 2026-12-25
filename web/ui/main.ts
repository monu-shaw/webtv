import './styles.css';
import type { Folder, Video, Scan } from '../src/types.js';
function element<T extends HTMLElement>(id: string): T {
  const result = document.getElementById(id);
  if (!result) throw new Error(`Missing element ${id}`);
  return result as T;
}
async function api<T>(url: string, init?: RequestInit): Promise<T> {
  const response = await fetch(`/api${url}`,init);
  if (!response.ok) { const body = await response.json().catch(() => ({ error: 'Request failed' })) as { error?: string }; throw new Error(body.error || `Request failed (${response.status})`); }
  return (response.status === 204 ? undefined : await response.json()) as T;
}
const player = element<HTMLVideoElement>('player');
const dialog = element<HTMLDialogElement>('folder-dialog');
let library: Video[] = [];
let roots: Folder[] = [];
let selectedFolder = '';
let mode: 'all' | 'continue' | 'phone' = 'all';
let playing: Video | null = null;
let visible = 100;
let lastSave = 0;
let scanTimer: ReturnType<typeof setTimeout> | undefined;
let toastTimer: ReturnType<typeof setTimeout> | undefined;
function notify(message: string): void { element('toast').textContent = message; element('toast').hidden = false; clearTimeout(toastTimer); toastTimer = setTimeout(() => { element('toast').hidden = true; },5000); }
function escape(value: string): string { return value.replace(/[&<>"']/g, char => ({ '&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;' })[char] ?? char); }
function time(seconds: number): string { if (!Number.isFinite(seconds)) return ''; const n = Math.floor(seconds); return n >= 3600 ? `${Math.floor(n / 3600)}:${String(Math.floor(n / 60) % 60).padStart(2,'0')}:${String(n % 60).padStart(2,'0')}` : `${Math.floor(n / 60)}:${String(n % 60).padStart(2,'0')}`; }
function size(bytes: number): string { return bytes >= 1024 ** 3 ? `${(bytes / 1024 ** 3).toFixed(1)} GB` : `${Math.max(1,Math.round(bytes / 1024 ** 2))} MB`; }
function openFolder(): void { element('folder-error').textContent = ''; dialog.showModal(); element('folder-path').focus(); }
for (const id of ['add-folder','add-folder-secondary','empty-add']) element(id).addEventListener('click',openFolder);
element('cancel-folder').addEventListener('click',() => dialog.close());
element('folder-form').addEventListener('submit',event => {
  event.preventDefault();
  const button = element<HTMLButtonElement>('save-folder');
  button.disabled = true;
  void api('/folders',{ method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({path:element<HTMLInputElement>('folder-path').value.trim()}) }).then(async () => { dialog.close(); element<HTMLInputElement>('folder-path').value = ''; await refresh(); await pollScan(); }).catch((error: Error) => { element('folder-error').textContent = error.message; }).finally(() => { button.disabled = false; });
});
function renderFolders(): void {
  const container = element('folders'); container.replaceChildren();
  for (const folder of roots) {
    const row = document.createElement('div'); row.className = 'folder-item';
    const button = document.createElement('button'); button.className = `nav${selectedFolder === folder.id ? ' active' : ''}`; button.title = folder.path;
    button.innerHTML = `<span>▱</span><span>${escape(folder.name)}</span>`;
    button.onclick = () => { mode = 'all'; selectedFolder = folder.id; visible = 100; render(); };
    const remove = document.createElement('button'); remove.className = 'icon-button remove-folder'; remove.textContent = '×'; remove.setAttribute('aria-label',`Remove ${folder.name} from library`);
    remove.onclick = () => { if (!confirm(`Remove “${folder.name}” from the library? Your files will stay on disk.`)) return; void api(`/folders/${folder.id}`,{method:'DELETE'}).then(async () => { if (selectedFolder === folder.id) selectedFolder = ''; await refresh(); }).catch((error: Error) => notify(error.message)); };
    row.append(button,remove); container.append(row);
  }
}
function render(): void {
  renderFolders();
  element('all-videos').classList.toggle('active',mode === 'all' && !selectedFolder);
  element('continue').classList.toggle('active',mode === 'continue');
  element('phone-shares').classList.toggle('active',mode === 'phone');
  element('video-count').textContent = String(library.length);
  const title = mode === 'phone' ? 'Shared from phone' : mode === 'continue' ? 'Continue watching' : roots.find(f => f.id === selectedFolder)?.name || 'All videos';
  element('current-section').textContent = title;
  const titleNode = element('list-title'); titleNode.firstChild!.textContent = `${title} `;
  const query = element<HTMLInputElement>('search').value.toLowerCase().trim();
  const sort = element<HTMLSelectElement>('sort').value;
  const filtered = library.filter(v => (!selectedFolder || v.folderId === selectedFolder) && (mode !== 'continue' || (v.position > 0 && !v.completed)) && (mode !== 'phone' || v.source === 'phone') && v.relativePath.toLowerCase().includes(query));
  filtered.sort((a,b) => mode === 'continue' ? (b.watchedAt ?? 0) - (a.watchedAt ?? 0) : sort === 'newest' ? b.modified - a.modified : sort === 'size' ? b.size - a.size : a.name.localeCompare(b.name));
  element('list-count').textContent = String(filtered.length);
  element('collection-label').textContent = `${library.length} VIDEO${library.length === 1 ? '' : 'S'} IN YOUR COLLECTION`;
  const grid = element('videos'); grid.replaceChildren();
  for (const video of filtered.slice(0,visible)) {
    const card = document.createElement('button'); card.className = 'video-card'; card.title = video.relativePath;
    const format = video.name.split('.').pop()?.toUpperCase() ?? 'VIDEO';
    card.innerHTML = `<div class="cover"><span class="cover-symbol">▻</span><img loading="lazy" alt="" src="/api/videos/${video.id}/thumbnail"><span class="play-mark">▶</span><span class="duration">${video.duration ? time(video.duration) : escape(format)}</span>${video.position > 0 && video.duration ? `<div class="progress-track"><progress max="${video.duration}" value="${Math.min(video.position,video.duration)}"></progress></div>` : ''}</div><div class="video-name">${escape(video.name)}</div><div class="video-meta"><span>${escape(video.source === 'phone' ? video.sharedBy || 'Phone' : roots.find(f => f.id === video.folderId)?.name ?? '')}${video.height ? ` · ${video.height}p` : ''}</span><span>${size(video.size)}</span></div>`;
    card.querySelector('img')?.addEventListener('error',event => { (event.target as HTMLImageElement).hidden = true; });
    card.onclick = () => play(video); grid.append(card);
  }
  element('load-more').hidden = filtered.length <= visible;
  element('empty').hidden = filtered.length > 0;
  const hasFolders = roots.length > 0;
  element('empty').querySelector('h2')!.textContent = mode === 'phone' ? 'Your phone, on the big screen.' : !hasFolders ? 'Your next movie night starts here.' : query ? 'No videos match your search.' : mode === 'continue' ? 'A fresh start.' : 'No videos here yet.';
  element('empty').querySelector('p')!.textContent = mode === 'phone' ? 'Open WebTV Share on your Android phone, choose a video and keep sharing active.' : !hasFolders ? 'Add a folder from your computer to bring your videos together.' : query ? 'Try another filename or clear your search.' : mode === 'continue' ? 'Videos you start watching will appear here.' : 'Scan your library to find supported video files.';
  element('empty-add').hidden = hasFolders || mode === 'phone';
}
async function refresh(): Promise<void> {
  const [folderList,first] = await Promise.all([api<Folder[]>('/folders'),api<{items:Video[];total:number}>('/videos?limit=200')]);
  roots = folderList;
  const all = [...first.items];
  for (let offset = all.length; offset < first.total; offset += 200) { const page = await api<{items:Video[]}>('/videos?limit=200&offset=' + offset); all.push(...page.items); }
  library = all; render();
}
function save(completed = false): void {
  if (!playing || !Number.isFinite(player.currentTime) || player.readyState === 0) return;
  playing.position = player.currentTime; playing.completed = Number(completed); playing.watchedAt = Date.now();
  void api(`/progress/${playing.id}`,{method:'PUT',headers:{'Content-Type':'application/json'},body:JSON.stringify({ position:player.currentTime,completed }),keepalive:true}).catch((error: Error) => notify(`Progress not saved: ${error.message}`));
}
function play(video: Video): void {
  if (playing) save(player.ended);
  player.pause(); playing = video;
  element('player-panel').hidden = false;
  element('playing-title').textContent = video.name;
  element('player-message').textContent = 'Direct playback · Original quality';
  player.src = `/api/videos/${video.id}/stream`;
  player.onloadedmetadata = () => { if (!video.completed && video.position > 0 && Number.isFinite(player.duration)) player.currentTime = Math.min(video.position,Math.max(0,player.duration - 1)); void player.play().catch(() => { element('player-message').textContent = 'Press play to begin.'; }); };
  player.load(); element('player-panel').scrollIntoView({ behavior:'smooth',block:'start' });
}
player.addEventListener('timeupdate',() => { if (Date.now() - lastSave > 10000) { lastSave = Date.now(); save(); } });
player.addEventListener('pause',() => save(player.ended));
player.addEventListener('ended',() => { save(true); render(); });
player.addEventListener('error',() => { element('player-message').textContent = 'This file could not be played. Its codec may be unsupported by your browser, or the file is unavailable. Try a browser-compatible MP4/WebM file.'; });
document.addEventListener('visibilitychange',() => { if (document.hidden) save(player.ended); });
element('close-player').onclick = () => { player.pause(); player.removeAttribute('src'); player.load(); playing = null; element('player-panel').hidden = true; render(); };
element('all-videos').onclick = () => { mode = 'all'; selectedFolder = ''; visible = 100; render(); };
element('continue').onclick = () => { mode = 'continue'; selectedFolder = ''; visible = 100; render(); };
element('search').addEventListener('input',() => { visible = 100; render(); });
element('sort').addEventListener('change',render);
element('load-more').onclick = () => { visible += 100; render(); };
async function pollScan(): Promise<void> {
  clearTimeout(scanTimer);
  const state = await api<Scan>('/library/scans/current');
  const status = element('scan-status');
  const running = state.status === 'running';
  element<HTMLButtonElement>('rescan').disabled = running;
  status.hidden = state.status === 'idle';
  status.textContent = running ? `Scanning your library… ${state.count} videos found` : `${state.count} videos scanned.${state.errors.length ? ' ' + state.errors.join(' · ') : ' Your library is up to date.'}`;
  if (running) scanTimer = setTimeout(() => { void refresh().then(pollScan).catch((error: Error) => notify(error.message)); },1500);
  else await refresh();
}
element('rescan').onclick = () => { void api('/library/scans',{method:'POST'}).then(pollScan).catch((error: Error) => notify(error.message)); };
void refresh().then(() => api('/library/scans', { method: 'POST' })).then(pollScan).catch((error: Error) => { notify(`Library refresh failed: ${error.message}`); element('empty').hidden = false; });

element('phone-shares').onclick = () => { mode = 'phone'; selectedFolder = ''; visible = 100; render(); };
let phoneSnapshot = '';
setInterval(() => {
  if (document.hidden || playing) return;
  void api<Video[]>('/phone-shares').then(shares => {
    if (playing) return;
    const snapshot = JSON.stringify(shares);
    if (snapshot === phoneSnapshot) return;
    phoneSnapshot = snapshot;
    library = [...library.filter(video => video.source !== 'phone'), ...shares];
    render();
  }).catch(() => { /* Manual refresh reports connection errors. */ });
},5000);
