export interface Folder { id: string; path: string; name: string }
export interface Video { id: string; folderId: string; name: string; relativePath: string; size: number; modified: number; duration: number | null; width: number | null; height: number | null; position: number; completed: number; watchedAt: number | null; source?: 'library' | 'phone'; sharedBy?: string }
export interface Scan { status: 'idle' | 'running' | 'complete' | 'failed'; count: number; errors: string[] }
