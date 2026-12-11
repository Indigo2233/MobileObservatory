// Run with Node 24+: node scripts/Write-IrisModel.mjs
// Only needed after changing the Iris rig. Android builds use the checked-in files.
import { createHash } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { mkdir, readFile, writeFile } from 'node:fs/promises';
import { stripTypeScriptTypes } from 'node:module';
import { basename } from 'node:path';

const modelDir = new URL('../app/src/main/assets/iris/', import.meta.url);
const cache = new URL('../build/iris-model-writer/', import.meta.url);
const revision = '4378a87535b0b55101615e05892957b311cc2c5a';
const modules = {
  'test/support/synth.ts': '8545aa1e4020e0d63adc7bfbdb75e0eed86a3f707995c918eb7029902c409ba3',
  'src/core/moc/schema.ts': '43810242e553d6420753a79bdf26a098d56e245212557cff854e5af5f4142193',
  'src/core/moc/write.ts': '98372da82e7f9b8c2c8b3504e31b7ab20e8007a5dd7e7b86f856094c924084f3',
};

await mkdir(cache, { recursive: true });
for (const [path, hash] of Object.entries(modules)) {
  const original = new URL(basename(path), cache);
  let input;
  try {
    input = await readFile(original);
  } catch (error) {
    if (error.code !== 'ENOENT') throw error;
    const url = `https://raw.githubusercontent.com/waifucave/Mochi2D/${revision}/${path}`;
    if (process.platform === 'win32') {
      // Use the system proxy configuration used by the project's PowerShell build.
      const result = execFileSync('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command',
        "$wc = New-Object System.Net.WebClient; [Convert]::ToBase64String($wc.DownloadData($env:IRIS_SOURCE_URL))"],
        { env: { ...process.env, IRIS_SOURCE_URL: url } });
      input = Buffer.from(result.toString().trim(), 'base64');
    } else {
      const response = await fetch(url);
      if (!response.ok) throw new Error(`${path} HTTP ${response.status}`);
      input = Buffer.from(await response.arrayBuffer());
    }
  }
  if (createHash('sha256').update(input).digest('hex') !== hash) throw new Error(`Invalid hash for ${path}`);
  await writeFile(original, input);
  const js = stripTypeScriptTypes(input.toString(), { mode: 'transform' })
    .replace('../../src/core/moc/write.js', './write.mjs')
    .replace('./schema.js', './schema.mjs');
  await writeFile(new URL(basename(path, '.ts') + '.mjs', cache), js);
}

const { Synth } = await import(new URL('synth.mjs', cache));
const model = new Synth(3);
model.canvas = { width: 122, height: 160, originX: 61, originY: 80, pixelsPerUnit: 160, flags: 0 };
model.part({ id: 'PartIris' });
const poseCount = 42;
const parameter = model.param('ParamIrisFrame', 0, poseCount - 1);
const positions = [-61/160, -0.5, 61/160, -0.5, -61/160, 0.5, 61/160, 0.5];
for (let frame = 0; frame < poseCount; frame++) {
  const keys = [frame - 1, frame, frame + 1].filter(key => key >= 0 && key < poseCount);
  const band = model.band([model.binding(parameter, keys)]);
  const x = (frame % 9) / 9;
  const y = Math.floor(frame / 9) / 5;
  model.mesh({
    id: 'ArtMeshIris' + frame, band, flags: 4,
    uvs: [x, y, x + 1/9, y, x, y + 1/5, x + 1/9, y + 1/5],
    triangles: [0, 2, 1, 1, 2, 3],
    keyforms: keys.map(key => ({ opacity: key === frame ? 1 : 0, drawOrder: 500, positions })),
  });
}
await writeFile(new URL('iris.moc3', modelDir), model.build());
await mkdir(new URL('motions/', modelDir), { recursive: true });
const ring = [27,28,33,34,35,36,37,38];
const blinkingRing = [27,28,33,39,40,41,37,38];
const clips = {
  Idle: [[6,80]],
  Greet: Array.from({length:27}, (_, i) => [i, i === 14 ? 800 : 80]),
  Think: [...ring,...ring,...blinkingRing].map(frame => [frame,120]),
  Reply: [[10,80],[11,80],[12,80],[13,80],[14,800],[15,80],[17,80],[29,120],[30,160],[29,120],[6,120]],
  Error: [[6,100],[31,180],[32,240],[31,140],[6,120]],
};
const motions = {};
for (const [name, poses] of Object.entries(clips)) {
  const segments = [0, poses[0][0]];
  let millis = 0;
  for (const [index, [pose, duration]] of poses.entries()) {
    millis += duration;
    segments.push(2, millis / 1000, poses[index+1]?.[0] ?? pose); // stepped interpolation
  }
  const count = poses.length;
  const file = 'motions/' + name.toLowerCase() + '.motion3.json';
  const meta = { Duration: millis/1000, Fps: 12.5, Loop: name === 'Think', AreBeziersRestricted: true, CurveCount: 1,
    TotalSegmentCount: count, TotalPointCount: count+1, UserDataCount: 0, TotalUserDataSize: 0 };
  const curves = [{ Target: 'Parameter', Id: 'ParamIrisFrame', FadeInTime: 0, FadeOutTime: 0, Segments: segments }];
  await writeFile(new URL(file, modelDir), JSON.stringify({ Version: 3, Meta: meta, Curves: curves }));
  motions[name] = [{ File: file, FadeInTime: 0, FadeOutTime: 0 }];
}
const refs = { Moc: 'iris.moc3', Textures: ['iris.png'], Motions: motions };
await writeFile(new URL('iris.model3.json', modelDir), JSON.stringify({ Version: 3, FileReferences: refs }, null, 2));
