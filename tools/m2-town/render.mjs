// Software block study, not a client render. All colours and micro-textures are original.
import { deflateSync, crc32 } from 'node:zlib';
import { plan, random } from './plan.mjs';

const paints = {
  bookshelf: '814631', calcite: 'eedab7', cobblestone: '515466', cyan_wool: '35bba8',
  deepslate_tiles: '354156', emerald_block: '3fffb7', gold_block: 'ffc252', grass_block: '82ad61',
  lantern: 'ffde86', light_blue_stained_glass: '65e7f0', moss_block: '619051', oak_leaves: '65a857', oak_wall_sign: 'edbb73',
  ochre_froglight: 'ffce70', orange_wool: 'e86d32', polished_andesite: '90929d', raw_gold_block: 'ca873a',
  sea_lantern: 'befff2', smooth_sandstone: 'ffdfaa', smooth_stone: 'c4b9a6', spruce_leaves: '33735a',
  spruce_planks: 'ac5f36', stone_bricks: 'a59f9b', stripped_dark_oak_log: '5b302a',
  stripped_spruce_log: '83472f', water: '37c6d8', waxed_cut_copper: 'df7645',
  waxed_oxidized_cut_copper: '30968a', yellow_wool: 'ffbe3e',
};
const palette = plan.palette.map(m => m.split('[')[0]);
const colours = palette.map(m => {
  if (!paints[m]) throw new Error(`Missing ${m}`);
  return paints[m].match(/../g).map(c => parseInt(c, 16));
});
const lantern = palette.indexOf('lantern'), sign = palette.indexOf('oak_wall_sign');
const volume = new Uint8Array(64 * 64 * 32);
const index = (x, y, z) => x + 32 + (z + 32) * 64 + (y + 3) * 4096;
for (const [x, y, z, id] of plan.voxels) volume[index(x, y, z)] = id + 1;
const near = (p, d) => volume[p + d] ? 1 : 0;
function shade(p, a, b, i, j) {
  const da = i < .5 ? -a : a, db = j < .5 ? -b : b;
  const u = Math.abs(2 * i - 1), v = Math.abs(2 * j - 1);
  return 1 - near(p, da) * u * .22 - near(p, db) * v * .22 - near(p, da + db) * u * v * .1;
}
// DDA walks only the local array. Shadow rays may exit early on their first hit.
function trace(x, y, z, dx, dy, dz, shadow = false) {
  let ix = Math.floor(x), iy = Math.floor(y), iz = Math.floor(z);
  const sx = dx > 0 ? 1 : -1, sy = dy > 0 ? 1 : -1, sz = dz > 0 ? 1 : -1;
  const tx = 1 / Math.abs(dx), ty = 1 / Math.abs(dy), tz = 1 / Math.abs(dz);
  let ax = ((sx === 1 ? 1 : 0) + ix - x) / dx, ay = ((sy === 1 ? 1 : 0) + iy - y) / dy;
  let az = ((sz === 1 ? 1 : 0) + iz - z) / dz;
  let t = 0, face = 0;
  while (t < 152 && iy >= -2 && (!shadow || iy < 26)) {
    if (ix >= -21 && ix <= 21 && iz >= -21 && iz <= 21 && iy <= 25) {
      const p = index(ix, iy, iz), id = volume[p] - 1;
      if (id >= 0) {
        if (shadow) return id !== lantern && id !== sign;
        let inset = false;
        if (id === lantern || id === sign) {
          const isLamp = id === lantern;
          const bx = isLamp ? .26 : .02, by = isLamp ? 0 : .21, bz = isLamp ? .26 : .02;
          const start = Math.max((ix + (sx > 0 ? bx : 1 - bx) - x) / dx,
            (iy + (sy > 0 ? by : 1 - by) - y) / dy, (iz + (sz > 0 ? bz : isLamp ? .74 : .13) - z) / dz);
          const end = Math.min((ix + (sx > 0 ? 1 - bx : bx) - x) / dx,
            (iy + (sy > 0 ? 1 - by : by) - y) / dy, (iz + (sz > 0 ? isLamp ? .74 : .13 : bz) - z) / dz);
          inset = start >= end;
          if (!inset) t = start;
        }
        if (!inset) {
          const hx = x + dx * t, hy = y + dy * t, hz = z + dz * t;
          const u = face === 1 ? hz - iz : hx - ix;
          const v = face === 4096 ? hz - iz : hy - iy;
          const i = Math.floor(u * 12), j = Math.floor(v * 12);
          const m = palette[id], colour = colours[id];
          const lit = m === 'lantern' || m === 'ochre_froglight' || m === 'sea_lantern';
          const occ = shade(p + face, Math.abs(face) === 1 ? 64 : 1, face === 4096 ? 64 : 4096, u, v);
          const n = random(ix, iy, iz), grain = random(i + ix, j + iy, iz + id);
          const sun = !lit && face > 0 && !trace(hx - dx * .001, hy - dy * .001, hz - dz * .001, .74, 1, .44, true);
          let light = (face === 4096 ? 1.1 : face === 1 ? .98 : .86) * (sun ? 1.08 : .72);
          if (m.endsWith('_log')) light *= .92 + .2 * random(i, iy, iz);
          if (m.includes('leaves') || m.includes('wool')) light *= .76 + grain * .46;
          if (m.includes('copper') || m === 'gold_block' || m === 'emerald_block') {
            if (i === 0 || j === 0) light *= .8;
            if (j === 11 || i === 11) light *= 1.16;
          }
          if (m === 'stone_bricks' || m === 'deepslate_tiles' || m === 'spruce_planks') {
            if (j % 6 === 0 || (i + (j < 6 ? 6 : 0)) % 12 === 0) light *= .86;
          }
          if (m === 'water' || m === 'light_blue_stained_glass') light = .94 + grain * .12 + (i === 1 || j === 10 ? .34 : 0);
          light *= (.91 + n * .14 + grain * .06) * occ;
          if (lit) light = 1.15 + grain * .12;
          if (m === 'ochre_froglight' && (j === 0 || i === 0)) light = .49;
          if (m === 'lantern' && (j < 2 || j > 9 || i === 3 || i === 8)) light = .29;
          if (m === 'oak_wall_sign') {
            // Symbolic lettering and arrows; real sign strings are in plan.signs.
            const arrow = ix === 4 ? 5 - i : ix === 6 ? i - 6 : j - 5;
            const side = ix === 5 ? i - 5 : j - 5;
            const ink = iz === 11 ? (arrow >= -3 && arrow <= 3 && !side) ||
              (arrow >= 1 && Math.abs(side) === 3 - arrow) : j >= 4 && j <= 7 && i > 1 && i < 10 &&
              (j === 4 || (i + j) % 4 !== 0 && i !== 5);
            if (ink) light = .24;
          }
          return [colour[0] * light * (sun || lit ? 1.05 : .87) + 4,
            colour[1] * light + 7, colour[2] * light * (sun || lit ? .92 : 1.12) + 12];
        }
      }
    }
    if (ax < ay && ax < az) { t = ax; ax += tx; ix += sx; face = -sx; }
    else if (ay < az) { t = ay; ay += ty; iy += sy; face = -sy * 4096; }
    else { t = az; az += tz; iz += sz; face = -sz * 64; }
  }
  return shadow ? false : null;
}

function png(w, h, data) {
  function integer(n) { const v = Buffer.alloc(4); v.writeUInt32BE(n); return v; }
  function chunk(type, payload) {
    const body = Buffer.concat([Buffer.from(type), payload]);
    return Buffer.concat([integer(payload.length), body, integer(crc32(body))]);
  }
  return Buffer.concat([
    Buffer.from('89504e470d0a1a0a', 'hex'),
    chunk('IHDR', Buffer.concat([integer(w), integer(h), Buffer.from([8, 2, 0, 0, 0])])),
    chunk('IDAT', deflateSync(data, { level: 9 })), chunk('IEND', Buffer.alloc(0)),
  ]);
}
export function render(spawn, w = 1440) {
  const h = w * 9 / 16, data = Buffer.alloc((w * 3 + 1) * h);
  const angle = .43, pitch = .48;
  const ca = Math.cos(angle), sa = Math.sin(angle), cp = Math.cos(pitch), sp = Math.sin(pitch);
  const eye = plan.spawn, tilt = -eye.pitch * Math.PI / 180;
  const field = Math.tan(51 * Math.PI / 180);
  const samples = w < 900 ? 1 : 2;
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
    const rgb = [0, 0, 0];
    for (let a = 0; a < samples; a++) for (let b = 0; b < samples; b++) {
      const i = (x + (a + .5) / samples - w / 2) / w, j = (h / 2 - y - (b + .5) / samples) / w;
      let p;
      if (spawn) {
        const v = 2 * j * field;
        p = trace(eye.x, eye.y + eye.eyeHeight, eye.z, 2 * i * field || .00001,
          Math.sin(tilt) + v * Math.cos(tilt), -Math.cos(tilt) + v * Math.sin(tilt));
        if (!p) {
          const glow = 1 - Math.min(1, Math.max(0, (j + .06) * 3));
          const cloud = (i > -.43 && i < -.22 && j > .19 && j < .22) ||
            (i > -.36 && i < -.27 && j > .20 && j < .245) ||
            (i > .24 && i < .47 && j > .13 && j < .16) ||
            (i > .33 && i < .42 && j > .15 && j < .18);
          p = cloud ? [201, 217, 224] : [65 + glow * 190, 125 + glow * 90, 176 + glow * 6];
        }
      } else {
        const u = i * 79, v = j * 79;
        p = trace(.5 + sa * cp * 72 + ca * u - sa * sp * v, 7.1 + sp * 72 + cp * v,
          .5 + ca * cp * 72 - sa * u - ca * sp * v, -sa * cp, -sp, -ca * cp);
        if (!p) {
          const glow = Math.max(0, 1 - 3 * i * i - 10 * j * j);
          p = [16 + glow * 12, 24 + glow * 33, 32 + glow * 35];
        }
      }
      for (let k = 0; k < 3; k++) rgb[k] += p[k];
    }
    for (let k = 0; k < 3; k++) data[y * (w * 3 + 1) + 1 + x * 3 + k] = Math.min(255, Math.round(rgb[k] / samples ** 2));
  }
  return png(w, h, data);
}
