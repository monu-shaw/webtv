import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
const execute = promisify(execFile);
export async function probe(file: string): Promise<{ duration: number | null; width: number | null; height: number | null }> {
  try {
    const { stdout } = await execute('ffprobe', ['-v','quiet','-show_format','-show_streams','-of','json',file], { timeout: 15000, maxBuffer: 1024 * 1024 });
    const data = JSON.parse(stdout) as { format?: { duration?: string }; streams?: { codec_type?: string; width?: number; height?: number }[] };
    const video = data.streams?.find(s => s.codec_type === 'video');
    const duration = Number(data.format?.duration);
    return { duration: Number.isFinite(duration) ? duration : null, width: video?.width ?? null, height: video?.height ?? null };
  } catch { return { duration: null, width: null, height: null }; }
}
export async function thumbnail(file: string, output: string): Promise<void> {
  await execute('ffmpeg', ['-nostdin','-v','error','-y','-i',file,'-frames:v','1','-vf','scale=480:-2',output], { timeout: 30000 });
}
