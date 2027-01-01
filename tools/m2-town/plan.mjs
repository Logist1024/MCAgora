// 阿戈拉镇 · 星针大厅。局部坐标；一个格子一个方块，不读取世界或任何外部材质。
const blocks = new Map();
function put(x, y, z, material) {
  const key = `${x},${y},${z}`;
  blocks.set(key, { x, y, z, material });
}
function box(x1, y1, z1, x2, y2, z2, material) {
  for (let x = x1; x <= x2; x++) for (let y = y1; y <= y2; y++)
    for (let z = z1; z <= z2; z++) put(x, y, z, material);
}
const brick = 'stone_bricks', trim = 'polished_andesite', pale = 'calcite';
const cobble = 'cobblestone', gold = 'gold_block', brass = 'raw_gold_block';
const timber = 'stripped_dark_oak_log', plank = 'spruce_planks', wood = 'stripped_spruce_log';
const tile = 'waxed_oxidized_cut_copper', dark = 'deepslate_tiles', wall = 'smooth_sandstone';
const light = 'ochre_froglight', jade = 'emerald_block', rim = 'waxed_cut_copper';
const leaf = 'spruce_leaves[persistent=true]', hedge = 'oak_leaves[persistent=true]';
const autumn = 'orange_wool', lamp = 'lantern', stone = 'smooth_stone';
const sides = [-1, 1];
export const random = (x, y, z) => {
  let v = Math.imul(x, 263167) ^ Math.imul(y, 73856093) ^ Math.imul(z, 19349663);
  v = Math.imul(v ^ (v >>> 16), 0x45d9f3b);
  v = Math.imul(v ^ (v >>> 16), 0x45d9f3b);
  return ((v ^ (v >>> 16)) >>> 0) / 4294967296;
};

// Courtyard, compass inlay and the three through-roads; +Z = south.
for (let x = -21; x <= 21; x++) for (let z = -21; z <= 21; z++) {
  const a = Math.abs(x), b = Math.abs(z - 4), d = Math.hypot(x, z - 4);
  if (a + Math.abs(z) > 36) continue;
  const noise = random(x, 5, z);
  box(x, -2, z, x, -1, z, noise < .24 ? cobble : brick);
  let floor = 'grass_block';
  if (d < 10 || b <= 3 || (z > 0 && a <= 3) || (z < 1 && x >= -12 && x <= 11)) {
    floor = noise < .15 ? trim : noise < .60 ? brick : stone;
    if (b === 3 || a === 3 || z === -3) floor = trim;
    if (d > 8.5 && d < 9.5) floor = rim;
    if (d < 7 && d >= 6) floor = pale;
    if ((!x || !b) && d > 4 && d < 8) floor = brass;
    if ((b === 2 || (a === 2 && z > 4)) && d > 9.6) floor = pale;
    if ((b === 3 || (a === 3 && z > 4)) && d > 9.6 && (a + b) % 4 === 0) floor = rim;
  } else if (a === 21 || Math.abs(z) === 21 || a + Math.abs(z) === 36) {
    floor = trim;
  } else if (noise < .16) floor = 'moss_block';
  put(x, 0, z, floor);
}

// Adventure hall: real open doorway, upper king post, timber joists, desks, back shelves.
const hallX = -5;
box(-13, 0, -18, 3, 0, -7, plank);
for (let x = -13; x <= 3; x++) for (let z = -18; z <= -7; z++) {
  if (x !== -13 && x !== 3 && z !== -18 && z !== -7) continue;
  const u = Math.abs(x - hallX);
  if (z === -7 && u <= 1) continue;
  const beam = u === 8 ? (z + 3) % 4 === 0 || z === -18 : u === 2 || u === 6;
  for (let y = 1; y <= 7; y++) {
    const window = (u === 8 ? z % 4 === 0 : u === 4 || u === 5) && (y === 3 || y === 4 || y === 6);
    put(x, y, z, y === 1 ? brick : beam || y === 5 || y === 7 ? timber : window ? light : wall);
  }
}
box(-12, 1, -17, 2, 3, -17, 'bookshelf');
box(-9, 1, -14, -1, 1, -14, wood);
for (const x of [-9, -1]) put(x, 2, -14, lamp);
for (const x of [-11, 1]) box(x, 1, -14, x, 1, -10, plank);
box(-7, 5, -7, -3, 7, -7, timber);
for (const s of sides) {
  for (const u of [2, 6, 8]) {
    const x = hallX + u * s;
    box(x, 1, -6, x, 2, -6, brick);
    box(x, 3, -6, x, 6, -6, wood);
    put(x, 7, -6, brass);
  }
  box(hallX + s * 2, 1, -5, hallX + s * 2, 1, -5, trim);
  put(hallX + s * 2, 2, -5, lamp);
  for (const u of [4, 5]) put(hallX + s * u, 2, -6, hedge);
}
// Distinctive overlapping copper gable and dark verge.
for (let x = -14; x <= 4; x++) {
  const u = Math.abs(x - hallX), h = 16 - u;
  for (const z of [-7, -18]) {
    for (let y = 8; y < h; y++) put(x, y, z, !u || u === 3 || y === 11 ? timber : wall);
    put(x, h, z, timber);
  }
  for (let z = -19; z <= -5; z++) {
    const edge = z === -19 || z === -5 || u === 9 || u === 0;
    put(x, h + 1, z, edge ? dark : tile);
    if (u < 9) put(x, h, z, z === -5 ? wood : timber);
    if (z === -5 && (u === 0 || u === 6)) put(x, h, z, rim);
  }
  if (u <= 3) put(x, 5, -6, tile);
  if (u <= 3) put(x, 5, -5, dark);
  if (u <= 2) put(x, 4, -4, tile);
}
// Brass and emerald compass medallion on the projecting front gable.
for (let u = -3; u <= 3; u++) for (let v = -3; v <= 3; v++) {
  const d = Math.abs(u) + Math.abs(v);
  if (d <= 3) put(hallX + u, 10 + v, -6, d === 3 ? timber : d === 0 ? jade : u * v === 0 ? gold : tile);
}
put(hallX, 10, -5, jade);
put(hallX, 18, -5, gold);

// Clock belfry, attached to the east wall of the hall, stepped metal cap and pennant.
for (let x = 4; x <= 10; x++) for (let z = -15; z <= -9; z++) {
  const a = Math.abs(x - 7), b = Math.abs(z + 12);
  if (Math.max(a, b) !== 3) continue;
  for (let y = 1; y <= 14; y++) {
    let m = a === b || y === 5 || y === 10 || y === 14 ? timber : wall;
    if (y < 3) m = brick;
    if (Math.min(a, b) === 0 && [3, 4, 7, 8, 9, 12, 13].includes(y)) m = light;
    put(x, y, z, m);
  }
}
for (let dx = -4; dx <= 4; dx++) for (let dz = -4; dz <= 4; dz++) {
  const d = Math.max(Math.abs(dx), Math.abs(dz));
  if (d === 4) put(7 + dx, 10, -12 + dz, rim);
  const y = 19 - d;
  box(7 + dx, y, -12 + dz, 7 + dx, y + 1, -12 + dz, d === 4 || Math.abs(dx) === Math.abs(dz) ? dark : tile);
}
for (let u = -2; u <= 2; u++) for (let v = -2; v <= 2; v++) {
  const d = Math.hypot(u, v);
  if (d > 2.25) continue;
  const clock = d > 1.5 ? rim : (!u && v >= 0) || (u > 0 && !v) ? timber : light;
  put(7 + u, 12 + v, -8, clock);
  put(11, 12 + v, -12 + u, clock);
}
box(7, 21, -12, 7, 24, -12, wood);
put(7, 25, -12, gold);
box(8, 22, -12, 10, 23, -12, 'cyan_wool');
box(11, 21, -12, 12, 22, -12, 'cyan_wool');
put(9, 23, -12, gold);

// One-block sealed basin; four decorative glass jets avoid unbounded water updates.
for (let x = -3; x <= 3; x++) for (let z = 1; z <= 7; z++) {
  const d = Math.hypot(x, z - 4);
  if (d < 2.6) put(x, 1, z, 'water[level=0]');
  else if (d < 3.7) put(x, 1, z, x && z !== 4 ? trim : pale);
}
box(0, 1, 4, 0, 3, 4, tile);
for (const s of sides) {
  put(s, 2, 4, rim);
  put(0, 2, 4 + s, rim);
  put(s, 3, 4, 'light_blue_stained_glass');
  box(2 * s, 2, 4, 2 * s, 3, 4, 'light_blue_stained_glass');
}
put(0, 4, 4, 'sea_lantern');
put(0, 5, 4, gold);

// Noticeboard faces south, wayfinder blade signs stand opposite.
for (const x of [-9, -5]) box(x, 1, 9, x, 4, 9, timber);
box(-8, 2, 9, -6, 3, 9, plank);
box(-10, 4, 9, -4, 4, 9, tile);
box(-9, 5, 9, -5, 5, 9, dark);
for (const x of [-8, -7, -6]) put(x, 3, 10, 'oak_wall_sign[facing=south]');
put(-9, 5, 9, lamp);
put(-5, 5, 9, lamp);
box(5, 1, 10, 5, 5, 10, wood);
box(4, 4, 10, 6, 4, 10, plank);
put(5, 6, 10, lamp);
for (const x of [4, 5, 6]) put(x, 4, 11, 'oak_wall_sign[facing=south]');

// Repeated street furniture, hedged pocket gardens and windblown woodland.
for (const s of sides) {
  for (const [x, z] of [[s * 6, 17], [s * 13, 8], [s * 13, 0], [s * 19, 8], [s * 19, 0]]) {
    put(x, 1, z, brick);
    box(x, 2, z, x, 4, z, wood);
    put(x, 5, z, rim);
    put(x, 6, z, lamp);
    put(x - s, 4, z, wood);
    put(x - s, 5, z, lamp);
  }
  for (let i = 0; i < 6; i++) {
    put(s * 9, 1, 12 + i, hedge);
    put(s * (14 + i), 1, 9, hedge);
    put(s * (14 + i), 1, -1, hedge);
    if (i < 4) {
      put(s * (8 + i), 1, -2, plank);
      put(s * (8 + i), 1, -3, timber);
      put(s * (8 + i), 2, -3, wood);
    }
  }
}
function tree(x, z, h, orange) {
  box(x, 1, z, x, h - 2, z, wood);
  for (let k = 0; k <= h - 3; k++) {
    const radius = orange ? [1.7, 2.5, 3.4, 3.1, 2.3, 1.6][k] : [0, 1.1, 1.8, 1.2, 2.3, 3.0, 1.7, 2.5, 3.5, 2.6][k];
    if (radius === undefined) break;
    for (let u = -3; u <= 3; u++) for (let v = -3; v <= 3; v++) {
      const n = random(x + u, k, z + v);
      if (Math.hypot(u, v) > radius + n * .6) continue;
      put(x + u, h - k, z + v, orange ? n > .8 ? 'yellow_wool' : autumn : n > .83 ? hedge : leaf);
    }
  }
}
for (const [x, z, h, orange] of [
  [-17, -15, 12], [-18, -9, 9, true], [-17, -4, 11], [14, -16, 12], [17, -11, 10], [15, -5, 8, true],
  [-16, 13, 10], [-12, 15, 8, true], [-8, 18, 8], [17, 12, 11], [13, 14, 8], [9, 18, 7, true],
]) tree(x, z, h, orange);

export const plan = {
  format: 'mcagora:plaza-draft/1',
  axes: '+X east, +Y up, +Z south; integer voxel indices, spawn in world units',
  spawn: { x: -.5, y: 1, z: 18.5, yaw: 180, pitch: -9, eyeHeight: 1.62 },
  anchors: [
    { name: 'board', label: '委托公告', block: [-7, 3, 10], stand: [-7, 1, 12] },
    { name: 'guide', label: '方向指引', block: [5, 4, 11], stand: [5, 1, 13] },
    { name: 'fountain', label: '喷泉集合', block: [0, 1, 7], stand: [0, 1, 8] },
    { name: 'hall', label: '冒险大厅', stand: [-5, 1, -7] },
    { name: 'desk', label: '手册咨询', block: [-5, 1, -14], stand: [-5, 1, -13] },
    { name: 'west', label: '西路接缝', stand: [-21, 1, 4] },
    { name: 'east', label: '东路接缝', stand: [21, 1, 4] },
    { name: 'south', label: '南路接缝', stand: [0, 1, 21] },
  ],
  signs: [
    [-8, 3, 10, '城镇委托'], [-7, 3, 10, '公告栏'], [-6, 3, 10, '招募消息'],
    [4, 4, 11, '← 西街'], [5, 4, 11, '↑ 大厅'], [6, 4, 11, '东街 →'],
  ],
  palette: [...new Set([...blocks.values()].map(b => b.material))].sort(),
};
plan.voxels = [...blocks.values()].map(({ x, y, z, material }) => [x, y, z, plan.palette.indexOf(material)])
  .sort(([x, y, z], [a, b, c]) => y - b || z - c || x - a);
