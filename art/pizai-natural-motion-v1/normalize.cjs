// Reproduce reviewed canvas registration only. Never overwrite the generated masters.
const fs = require('node:fs');
const path = require('node:path');
const sharp = require(process.env.PIZAI_SHARP_PATH || 'sharp');
const dir = __dirname;
const frames = [
  ['walk_left_01', 118, 1192, 275, 104],
  ['walk_left_02', 120, 1184, 275, 104],
  ['walk_left_03', 59, 1235, 243, 104],
  ['walk_left_04', 59, 1218, 243, 104],
  ['walk_right_01', 145, 1206, 1020, 408],
  ['walk_right_02', 145, 1201, 1020, 408],
  ['walk_right_03', 145, 1215, 1020, 408],
  ['walk_right_04', 145, 1210, 1020, 408],
  ['stand_left', 118, 1195, 275, 104],
  ['stand_right', 35, 1229, 1088, 408],
  ['idle_closed', 169, 1178, 565, 232],
  ['idle_tail', 169, 1178, 565, 232],
];

async function main() {
  const out = path.join(dir, 'frames');
  fs.mkdirSync(out, { recursive: true });
  const report = [];
  for (const [name, ear, foot, nose, targetNose] of frames) {
    const source = path.join(dir, 'masters', `${name}.png`);
    const metadata = await sharp(source).metadata();
    if (metadata.width !== 1254 || metadata.height !== 1254 || !metadata.hasAlpha) {
      throw new Error(`Unexpected reviewed master geometry: ${name}`);
    }
    // Measured landmarks register scale without cropping or changing the drawing.
    const scale = 408 / (foot - ear);
    const resizedSize = Math.round(1254 * scale);
    const actualScale = resizedSize / 1254;
    const x = Math.round(targetNose - nose * actualScale);
    const y = Math.round(480 - foot * actualScale);
    const { data: scaled } = await sharp(source).ensureAlpha()
      .resize(resizedSize, resizedSize, { kernel: 'lanczos3' }).raw().toBuffer({ resolveWithObject: true });
    const pixels = Buffer.alloc(512 * 512 * 4);
    let discardedFaint = 0;
    for (let sy = 0; sy < resizedSize; sy++) for (let sx = 0; sx < resizedSize; sx++) {
      const dx = sx + x, dy = sy + y, si = (sy * resizedSize + sx) * 4;
      const alpha = scaled[si + 3];
      // Below 3.2% opacity is generated transparency dust, not painted silhouette.
      // The fixed SpriteEnvelope clips only outside the already reviewed safe area.
      if (alpha < 8 || dx < 52 || dx > 461 || dy < 28 || dy > 480) {
        if (alpha) discardedFaint++;
        if (alpha >= 32 && (dx < 52 || dx > 461 || dy < 28 || dy > 480)) {
          throw new Error(`Painted content outside safe envelope: ${name} at ${dx},${dy}`);
        }
        continue;
      }
      const di = (dy * 512 + dx) * 4;
      scaled.copy(pixels, di, si, si + 4);
    }
    const output = path.join(out, `pet_ambient_${name}.png`);
    await sharp(pixels, { raw: { width: 512, height: 512, channels: 4 } })
      .png({ palette: false }).toFile(output);
    report.push({ name, source: `masters/${name}.png`, output: `frames/pet_ambient_${name}.png`,
      sourceEar: ear, sourceFoot: foot, sourceNose: nose, targetNose,
      scale: actualScale, x, y, discardedFaint });
  }
  console.log(JSON.stringify(report, null, 2));
}
main().catch(error => { console.error(error.message); process.exitCode = 1; });
