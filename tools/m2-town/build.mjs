// Node 22.15+; no packages. The only output paths are local review artefacts.
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { plan } from './plan.mjs';
import { render } from './render.mjs';

const option = process.argv.slice(2).join(' ');
assert(['', '--check', '--json'].includes(option), 'Usage: node tools/m2-town/build.mjs [--check|--json]');
const positions = new Map();
for (const [x, y, z, index] of plan.voxels) {
  assert([x, y, z, index].every(Number.isInteger) && Math.abs(x) <= 21 && Math.abs(z) <= 21 && y >= -2 && y <= 25);
  assert(plan.palette[index]);
  assert(!positions.has(`${x},${y},${z}`));
  positions.set(`${x},${y},${z}`, plan.palette[index]);
}
const get = (x, y, z) => positions.get(`${x},${y},${z}`);
const steps = [[1, 0], [-1, 0], [0, 1], [0, -1]];
const spawn = plan.spawn;
const queue = [[Math.floor(spawn.x), Math.floor(spawn.z)]];
const seen = new Set();
for (const [x, z] of queue) {
  if (seen.has(`${x},${z}`) || !get(x, 0, z) || get(x, 1, z) || get(x, 2, z)) continue;
  seen.add(`${x},${z}`);
  for (const [dx, dz] of steps) queue.push([x + dx, z + dz]);
}
for (const { name, stand: [x, y, z], block } of plan.anchors) {
  assert(y === 1 && seen.has(`${x},${z}`), `Unreachable ${name}`);
  if (block) {
    assert(get(...block), `Missing interaction block ${name}`);
    assert(Math.hypot(block[0] - x, block[1] - y - spawn.eyeHeight, block[2] - z) <= 3);
  }
}
for (const [x, y, z, id] of plan.voxels) {
  const m = plan.palette[id];
  if (m === 'water[level=0]') {
    assert(get(x, y - 1, z));
    for (const [dx, dz] of steps) assert(get(x + dx, y, z + dz), 'Water rim leak');
  }
  if (m === 'lantern') assert(get(x, y - 1, z), 'Missing lamp support');
}
for (const [x, y, z] of plan.signs) {
  assert.equal(get(x, y, z), 'oak_wall_sign[facing=south]');
  assert.equal(get(x, y, z - 1), 'spruce_planks');
}
// Sightlines from a standing player's eye to the centre of each landmark block.
for (const target of [[-7, 3, 10], [5, 4, 11], [0, 4, 4], [-5, 10, -5], [7, 12, -8]]) {
  const origin = [spawn.x, spawn.y + spawn.eyeHeight, spawn.z];
  const delta = target.map((v, i) => v + .5 - origin[i]);
  for (let n = 0; n <= 1000; n++) {
    const pos = origin.map((v, i) => Math.floor(v + delta[i] * n / 1000));
    if (!get(...pos)) continue;
    assert.deepEqual(pos, target, `Blocked view to ${target} by ${pos}`);
    break;
  }
  assert(get(...target));
}
const json = JSON.stringify(plan) + '\n';
if (option === '--json') {
  process.stdout.write(json);
} else {
  console.log(`Plan ${createHash('sha256').update(json).digest('hex')}`);
  console.log(`${plan.voxels.length} voxels, ${plan.palette.length} materials, ${seen.size} walking cells, ${plan.anchors.length} anchors reachable, 5 sightlines clear`);
  for (const [file, firstPerson] of [['plaza.png', false], ['spawn.png', true]]) {
    const url = new URL(`../../docs/ui/town/${file}`, import.meta.url);
    const png = render(firstPerson);
    if (option === '--check') assert(readFileSync(url).equals(png), `Regenerate ${file} with the documented Node version`);
    else writeFileSync(url, png);
    console.log(`${file} ${option === '--check' ? 'verified' : 'written'} · ${png.length} bytes`);
  }
}
