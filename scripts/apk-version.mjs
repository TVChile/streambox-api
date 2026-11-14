// Escribe public/app/apk/version.json junto a app.apk (lo lee la app para actualizarse sola: Updater.kt).
// Toma versionCode y versionName de la APK recién compilada (output-metadata.json de Gradle).
import { createHash } from 'node:crypto';
import { readFileSync, writeFileSync } from 'node:fs';

const meta = JSON.parse(readFileSync('android/app/build/outputs/apk/release/output-metadata.json', 'utf8'));
const el = meta.elements[0];
const apk = readFileSync('public/app/apk/app.apk');
const info = {
  code: el.versionCode,
  name: el.versionName,
  size: apk.length,
  sha256: createHash('sha256').update(apk).digest('hex'),
};
writeFileSync('public/app/apk/version.json', JSON.stringify(info) + '\n');
console.log('[apk] version.json:', info.name, `(${info.code})`);
