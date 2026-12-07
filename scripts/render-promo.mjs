import {execFile, spawn} from 'node:child_process';
import {mkdir, readFile, writeFile, rm} from 'node:fs/promises';
import {promisify} from 'node:util';
import {once} from 'node:events';
import {createHash} from 'node:crypto';
import {resolve, dirname, join} from 'node:path';
import {fileURLToPath} from 'node:url';
import {launchBrowser, createPage} from './promo-browser.mjs';

// Usage: node scripts/render-promo.mjs [--samples] [--workers=3]
// Prerequisites: Node 22+, Chrome/Chromium, ffmpeg. No npm install is needed.
// Playback: open docs/promo/index.html. All assets are local; nothing is fetched remotely.

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const HTML = join(ROOT, 'docs/promo/index.html');
const MEDIA = join(ROOT, 'docs/media');
const WORK = join(ROOT, 'docs/promo/.render');
const OUTPUT = join(MEDIA, 'dsh-connect-1080p60.mp4');
const SHORT_OUTPUT = join(MEDIA, 'dsh-connect-short-1080p60.mp4');
const execFileAsync = promisify(execFile);
const FPS = 60;
const DURATION = 45;
const FRAMES = FPS * DURATION;
const sampleTimes = [3.4, 8.8, 13.4, 15.1, 18, 24.9, 26.5, 27.4, 32.5, 34.1, 38.5, 43.7];
// Frame intervals are half-open; 900 output frames form the 15-second social cut.
// The cut shows the current connection list, long-press scanning,
// quick-scan save, iOS edge controls, favourite ordering, and the current iPad/iPhone layouts.
const shortCuts = [[0,120], [774,840], [870,972], [984,1104], [1404,1482], [1506,1644], [1953,2049], [2220,2280], [2556,2676]];

async function exportShort() {
  const cuts = shortCuts.map(([start,end],i) =>
    `[0:v]trim=start_frame=${start}:end_frame=${end},setpts=PTS-STARTPTS[v${i}]`);
  const inputs = shortCuts.map((_,i) => `[v${i}]`).join('');
  const graph = [...cuts, `${inputs}concat=n=${cuts.length}:v=1:a=0[v]`,
    '[0:a]atrim=end=15,asetpts=PTS-STARTPTS,afade=t=out:st=14.2:d=0.8[a]'].join(';');
  await run('ffmpeg', ['-hide_banner','-loglevel','error','-y','-i',OUTPUT,'-filter_complex',graph,
    '-map','[v]','-map','[a]','-c:v','libx264','-preset','fast','-crf','16','-pix_fmt','yuv420p',
    '-r',String(FPS),'-c:a','aac','-b:a','192k','-movflags','+faststart',SHORT_OUTPUT]);
}

async function verifyVideo(file, seconds) {
  const {stdout} = await execFileAsync('ffprobe', ['-v','error','-count_frames','-show_entries',
    'stream=codec_type,codec_name,width,height,pix_fmt,avg_frame_rate,r_frame_rate,display_aspect_ratio,sample_aspect_ratio,nb_read_frames,duration,channels,sample_rate',
    '-of','json',file]);
  const {streams} = JSON.parse(stdout);
  const video = streams.find(s => s.codec_type === 'video');
  const audio = streams.find(s => s.codec_type === 'audio');
  if (!video || video.width !== 1440 || video.height !== 1080 || video.sample_aspect_ratio !== '1:1' ||
      video.display_aspect_ratio !== '4:3' || video.codec_name !== 'h264' || video.pix_fmt !== 'yuv420p' ||
      video.avg_frame_rate !== '60/1' || video.r_frame_rate !== '60/1' || +video.nb_read_frames !== seconds*FPS ||
      +video.duration !== seconds || !audio || audio.codec_name !== 'aac' || audio.channels !== 2 ||
      +audio.sample_rate !== 48000 || +audio.duration !== seconds) throw new Error(`Unexpected export: ${stdout}`);
  await run('ffmpeg', ['-hide_banner','-loglevel','error','-xerror','-i',file,'-f','null','-']);
  return {duration:seconds, decodedFrames:+video.nb_read_frames, fps:video.avg_frame_rate, dimensions:[video.width,video.height],
    pixelAspect:video.sample_aspect_ratio, displayAspect:video.display_aspect_ratio, audio:audio.codec_name, audioDuration:+audio.duration};
}

function run(command, args) {
  return new Promise((resolve, reject) => {
    const child = spawn(command, args, {stdio: ['ignore', 'ignore', 'pipe']});
    let errorText = '';
    child.stderr.on('data', data => { errorText = (errorText + data).slice(-5000); });
    child.on('error', reject);
    child.on('exit', code => code === 0 ? resolve() : reject(new Error(`${command} exited ${code}: ${errorText}`)));
  });
}

async function renderSamples(browser) {
  const page = await createPage(browser, HTML);
  try {
    const first = await page.frame(1494, 'png');
    await page.frame(2500);
    const again = await page.frame(1494, 'png');
    const digest = bytes => createHash('sha256').update(bytes).digest('hex');
    if (digest(first) !== digest(again)) throw new Error('Frame 1494 is not deterministic after seeking');
    console.log('Verified: seek-independent deterministic rendering.');
    const bounds = [];
    for (const time of sampleTimes) {
      const image = await page.frame(Math.round(time * FPS), 'png');
      await writeFile(join(WORK, `sample-${String(Math.round(time * 10)).padStart(3, '0')}.png`), image);
      const result = await page.evaluate(`(() => {
        const stage = document.getElementById('stage').getBoundingClientRect();
        const active = document.querySelector('.scene.active');
        const bad = [...active.querySelectorAll('h1,h2,.deck,.repo-link,.mast,.annotation,.platform-footnote,.phone,.tablet-shell')].filter(el => {
          const r=el.getBoundingClientRect();return r.left<stage.left-1 || r.top<stage.top-1 || r.right>stage.right+1 || r.bottom>stage.bottom+1 || el.scrollWidth>el.clientWidth+2;
        }).map(el => ({text:el.textContent.slice(0,50),width:el.clientWidth,scroll:el.scrollWidth}));
        const screens = [...active.querySelectorAll('.phone-screen,.ipad-screen')].map(screen => {
          const rect=screen.getBoundingClientRect();
          const [width,height]=screen.matches('.ipad-screen')?[1194,834]:screen.closest('.ios')?[402,874]:[1080/2.625,2400/2.625];
          if(screen.offsetWidth!==Math.round(width) || screen.offsetHeight!==Math.round(height) || Math.abs(rect.width/rect.height-width/height)>.0001)
            throw new Error('Screen stretched in '+active.id);
          return {width,height};
        });
        return {scene:active.id,overflow:bad,screens,images:[...document.images].every(image=>image.complete&&image.naturalWidth>0)};
      })()`);
      bounds.push({time, ...result});
      if (result.overflow.length || !result.images) throw new Error(`Layout check failed: ${JSON.stringify(result)}`);
    }
    await writeFile(join(MEDIA, 'dsh-connect-cover.png'), await page.frame(204, 'png'));
    await writeFile(join(WORK, 'layout-checks.json'), JSON.stringify(bounds, null, 2));
    console.log(`Verified: ${sampleTimes.length} scene samples fit the 1440×1080 canvas.`);
  } finally { await page.close(); }
}

async function renderSegment(browser, index, workers) {
  const from = Math.floor(FRAMES * index / workers);
  const to = Math.floor(FRAMES * (index + 1) / workers);
  const path = join(WORK, `segment-${index}.mp4`);
  const page = await createPage(browser, HTML);
  const encoder = spawn('ffmpeg', [
    '-hide_banner', '-loglevel', 'error', '-y', '-f', 'image2pipe', '-framerate', String(FPS),
    '-vcodec', 'png', '-i', 'pipe:0', '-an', '-c:v', 'libx264', '-preset', 'fast',
    '-crf', '16', '-threads', '2', '-pix_fmt', 'yuv420p', '-r', String(FPS),
    '-vf', 'scale=in_range=pc:out_range=tv:out_color_matrix=bt709,setsar=1', '-color_primaries', 'bt709', '-color_trc', 'bt709',
    '-colorspace', 'bt709', '-movflags', '+faststart', path,
  ], {stdio: ['pipe', 'ignore', 'pipe']});
  let encoderError = '';
  encoder.stderr.on('data', data => { encoderError = (encoderError + data).slice(-4000); });
  const complete = new Promise((resolve, reject) => {
    encoder.on('error', reject);
    encoder.on('exit', code => code === 0 ? resolve() : reject(new Error(`Encoder ${index}: ${encoderError}`)));
  });
  // Attach early so an encoder failure while screenshots are in flight is handled.
  complete.catch(() => {});
  encoder.stdin.on('error', () => {});
  try {
    for (let frame = from; frame < to; frame++) {
      const image = await page.frame(frame, 'png');
      if (!encoder.stdin.write(image)) await once(encoder.stdin, 'drain');
      if ((frame - from + 1) % 150 === 0) console.log(`Segment ${index + 1}/${workers}: ${frame - from + 1}/${to - from} frames`);
    }
    encoder.stdin.end();
    await complete;
    console.log(`Segment ${index + 1}/${workers}: complete (${from}…${to - 1}).`);
    return {index, from, to: to - 1, frames: to - from, path};
  } catch (error) {
    encoder.kill('SIGTERM');
    throw error;
  } finally { await page.close(); }
}

await mkdir(MEDIA, {recursive: true});
await mkdir(WORK, {recursive: true});
const browser = await launchBrowser();
try {
  await renderSamples(browser);
  if (!process.argv.includes('--samples')) {
    const workerFlag = process.argv.find(arg => arg.startsWith('--workers='));
    const workers = Number(workerFlag?.split('=')[1] || '3');
    if (!Number.isInteger(workers) || workers < 1 || workers > 6) throw new Error('--workers must be between 1 and 6');
    const started = Date.now();
    const segments = await Promise.all(Array.from({length: workers}, (_, index) => renderSegment(browser, index, workers)));
    const concatPath = join(WORK, 'concat.txt');
    // Paths are generated internally; reject the only character unsafe in concat quoting.
    if (segments.some(segment => segment.path.includes("'"))) throw new Error('Render path cannot contain a single quote');
    await writeFile(concatPath, segments.map(segment => `file '${segment.path}'`).join('\n') + '\n');
    await run('ffmpeg', ['-hide_banner', '-loglevel', 'error', '-y', '-f', 'concat', '-safe', '0', '-i', concatPath,
      '-i', join(ROOT, 'docs/promo/assets/score.m4a'), '-map', '0:v:0', '-map', '1:a:0', '-c', 'copy',
      '-t', String(DURATION), '-movflags', '+faststart', OUTPUT]);
    await exportShort();
    const [master,short] = await Promise.all([verifyVideo(OUTPUT, DURATION),verifyVideo(SHORT_OUTPUT, 15)]);
    const metadata = {width: 1440, height: 1080, fps: FPS, duration: DURATION, frames: FRAMES,
      method: 'Chromium HTML/CSS/SVG snapshots at t = frame / 60; Lossless PNG intermediate frames; H.264 CRF 16 output',
      soundtrack: 'Original synthesized ambient score and UI cues', secondsToRender: (Date.now() - started) / 1000,
      segments: segments.map(({path, ...rest}) => rest), shortCuts,
      sourceSha256: createHash('sha256').update(await readFile(HTML)).digest('hex'), sourceRevision: (await execFileAsync('git', ['rev-parse','--short','HEAD'], {cwd:ROOT})).stdout.trim(),
      uiReference: 'Current Compose/SwiftUI layouts, long-press quick scanning, iOS Liquid Glass save and edge controls', validation:{master,short}};
    await writeFile(join(MEDIA, 'dsh-connect-render.json'), JSON.stringify(metadata, null, 2) + '\n');
    console.log(`Exported ${OUTPUT}\n${FRAMES} frames · 1440×1080 · 60fps · 45 seconds`);
    // Keep small scene samples, not multiple redundant copies of the video.
    await Promise.all(segments.map(segment => rm(segment.path)));
    await rm(concatPath);
  }
} finally { await browser.close(); }
