import { spawn } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const workerPath = fileURLToPath(new URL('./ocr-worker.mjs', import.meta.url));
const dimensionMarkers = new Set([0xc0, 0xc1, 0xc2, 0xc3, 0xc5, 0xc6, 0xc7, 0xc9, 0xca, 0xcb, 0xcd, 0xce, 0xcf]);

export class OcrError extends Error {
  constructor(status, message) { super(message); this.status = status; }
}

function checkImage(buffer) {
  if (buffer.length > 4 * 1024 * 1024 || buffer[0] !== 0xff || buffer[1] !== 0xd8) {
    throw new OcrError(400, 'Expected a JPEG of at most 4 MiB');
  }
  for (let offset = 2; offset + 4 <= buffer.length;) {
    if (buffer[offset++] !== 0xff) break;
    while (buffer[offset] === 0xff) offset++;
    const marker = buffer[offset++];
    if (marker === 0xda || marker === 0xd9 || offset + 2 > buffer.length) break;
    const length = buffer.readUInt16BE(offset);
    if (length < 2 || offset + length > buffer.length) break;
    if (dimensionMarkers.has(marker) && length >= 8) {
      const height = buffer.readUInt16BE(offset + 3), width = buffer.readUInt16BE(offset + 5);
      if (!height || !width || height * width > 5_000_000 || Math.max(height, width) > 4096) {
        throw new OcrError(413, 'Image dimensions are too large');
      }
      return;
    }
    offset += length;
  }
  throw new OcrError(400, 'Cannot read JPEG dimensions');
}

export function createLocalOcr() {
  let working = false;
  return async (base64) => {
    const photo = Buffer.from(base64, 'base64');
    checkImage(photo);
    if (working) throw new OcrError(429, '正在识别另一张照片，请稍后重试。');
    working = true;
    try {
      return await new Promise((resolve, reject) => {
        const child = spawn(process.execPath, [workerPath], { stdio: ['pipe', 'pipe', 'ignore'], windowsHide: true });
        const chunks = [];
        let bytes = 0, failure;
        const timer = setTimeout(() => {
          failure = new OcrError(504, '识字超时，请缩小拍摄范围后重试。');
          child.kill();
        }, 14_000);
        child.on('error', () => { failure = new OcrError(503, '无法启动本机识字服务。'); });
        child.stdin.on('error', () => {});
        child.stdout.on('data', (chunk) => {
          bytes += chunk.length;
          if (bytes > 100_000) {
            failure = new OcrError(502, '识字输出过大。');
            child.kill();
          } else {
            chunks.push(chunk);
          }
        });
        child.on('close', (code) => {
          clearTimeout(timer);
          if (failure) return reject(failure);
          if (code === 2) return reject(new OcrError(503, '本机 OCR 组件尚未安装。'));
          if (code !== 0) return reject(new OcrError(422, '无法识别这张照片，请重新拍摄。'));
          try {
            const { text } = JSON.parse(Buffer.concat(chunks).toString('utf8'));
            if (typeof text !== 'string') throw new TypeError();
            resolve(text);
          } catch {
            reject(new OcrError(502, '识字服务返回格式不正确。'));
          }
        });
        child.stdin.end(photo);
      });
    } finally {
      working = false;
    }
  };
}
