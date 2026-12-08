import { copyFileSync, existsSync, mkdirSync, readFileSync, renameSync, rmSync } from 'node:fs';
import { createRequire } from 'node:module';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const npmRequire = createRequire(import.meta.url);
const languages = ['chi_sim', 'eng'];
const langPath = fileURLToPath(new URL('./node_modules/.cache/pillbox-ocr-1', import.meta.url));

function prepareLanguageFiles() {
  mkdirSync(langPath, { recursive: true });
  for (const code of languages) {
    const model = code + '.traineddata.gz';
    const destination = join(langPath, model);
    if (existsSync(destination)) continue;
    const source = join(dirname(npmRequire.resolve('@tesseract.js-data/' + code)), '4.0.0_best_int', model);
    const temporary = destination + '.' + process.pid + '.tmp';
    try {
      copyFileSync(source, temporary);
      renameSync(temporary, destination);
    } finally {
      rmSync(temporary, { force: true });
    }
  }
}

let engine;
try {
  engine = npmRequire('tesseract.js');
  prepareLanguageFiles();
} catch {
  process.exitCode = 2;
}

if (!process.exitCode) {
  let worker;
  try {
    const image = readFileSync(0);
    worker = await engine.createWorker(languages, engine.OEM.LSTM_ONLY, { langPath, cacheMethod: 'none', errorHandler: () => {} });
    await worker.setParameters({ tessedit_pageseg_mode: engine.PSM.AUTO });
    const result = await worker.recognize(image);
    const text = result.data.text.trim().replace(/(\p{Script=Han})[ \t]+(?=\p{Script=Han})/gu, '$1');
    process.stdout.write(JSON.stringify({ text: text.slice(0, 20000) }));
  } catch {
    process.exitCode = 1;
  } finally {
    if (worker) await worker.terminate();
  }
}
