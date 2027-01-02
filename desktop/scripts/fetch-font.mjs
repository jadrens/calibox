// Gets MiSans from Xiaomi. Its license allows apps to bring the whole font along, but not to hand it
// out on its own, so it is not in this repository. Only its part of the archive is downloaded.
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { inflateRawSync } from 'node:zlib';

const URL_ = process.env.MISANS_URL ?? 'https://hyperos.mi.com/font-download/MiSans.zip';
const NAME = '/MiSansVF.ttf';
const SHA256 = '0ddef90648998900175cfdca9a6f087a2544c182f130b0ad4f7e94a03a115e79';
const file = join(import.meta.dirname, '../src/assets/MiSansVF.ttf');

const valid = (data) => createHash('sha256').update(data).digest('hex') === SHA256;

async function part(range) {
  const reply = await fetch(URL_, { headers: { Range: `bytes=${range}` }, signal: AbortSignal.timeout(120_000) });
  if (reply.status !== 206) throw new Error(`${URL_}: status ${reply.status} instead of 206`);
  return { data: Buffer.from(await reply.arrayBuffer()), size: Number(reply.headers.get('content-range').split('/')[1]) };
}

async function download() {
  // The end of a ZIP file says where its list of files is.
  const { data: tail, size } = await part('-65557');
  const end = tail.lastIndexOf('PK\x05\x06', undefined, 'latin1');
  if (end < 0) throw new Error('not a ZIP file');
  const listAt = tail.readUInt32LE(end + 16);
  const listSize = tail.readUInt32LE(end + 12);
  const { data: list } = await part(`${listAt}-${Math.min(size, listAt + listSize) - 1}`);
  for (let at = 0; at + 46 <= list.length; ) {
    const nameSize = list.readUInt16LE(at + 28);
    const name = list.toString('utf8', at + 46, at + 46 + nameSize);
    if (name.endsWith(NAME)) {
      const packed = list.readUInt32LE(at + 20);
      const start = list.readUInt32LE(at + 42);
      const { data: head } = await part(`${start}-${start + 29}`);
      const from = start + 30 + head.readUInt16LE(26) + head.readUInt16LE(28);
      const { data } = await part(`${from}-${from + packed - 1}`);
      return list.readUInt16LE(at + 10) === 0 ? data : inflateRawSync(data);
    }
    at += 46 + nameSize + list.readUInt16LE(at + 30) + list.readUInt16LE(at + 32);
  }
  throw new Error(`no ${NAME} in the archive`);
}

if (!existsSync(file) || !valid(readFileSync(file))) {
  let font;
  for (let attempt = 1; !font; attempt++) {
    try {
      font = await download();
    } catch (error) {
      if (attempt === 3) throw new Error(`MiSans cannot be downloaded: ${error.message}`);
      await new Promise((done) => setTimeout(done, 3000 * attempt));
    }
  }
  if (!valid(font)) throw new Error('MiSans is not the expected version');
  mkdirSync(dirname(file), { recursive: true });
  writeFileSync(`${file}.part`, font);
  renameSync(`${file}.part`, file);
  console.log(`MiSans: ${font.length} bytes`);
}
