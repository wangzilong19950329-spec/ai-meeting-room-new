import { createHmac, randomBytes } from 'node:crypto';
import { mkdirSync, readFileSync, writeFileSync, existsSync, appendFileSync } from 'node:fs';
import { join } from 'node:path';
export const STATE = process.env.PLUGIN_DATA || process.env.CLAUDE_PLUGIN_DATA || join(process.env.HOME, '.roundtable');
mkdirSync(STATE, { recursive: true });
const keyFile = join(STATE, 'secret.key');
export function secret() {
  if (!existsSync(keyFile)) writeFileSync(keyFile, randomBytes(32).toString('hex'), { mode: 0o600 });
  return readFileSync(keyFile, 'utf8').trim();
}
export const SIG_PREFIX = '【简报签名】';
export const sign = body => createHmac('sha256', secret()).update(body).digest('hex').slice(0, 24);
export const log = (file, obj) => appendFileSync(join(STATE, file), JSON.stringify({ at: new Date().toISOString(), ...obj }) + '\n');
