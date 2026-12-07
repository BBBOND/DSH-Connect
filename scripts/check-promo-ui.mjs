import assert from 'node:assert/strict';
import {resolve, dirname, join} from 'node:path';
import {fileURLToPath} from 'node:url';
import {mkdir, writeFile} from 'node:fs/promises';
import {launchBrowser, createPage} from './promo-browser.mjs';

// README illustrations use the film's UI factories; these are HTML reconstructions.
const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const output = join(root, 'docs/media/current-ui');
await mkdir(output, {recursive: true});
const browser = await launchBrowser();
const names = ['android-home','android-form','android-settings','ios-home','ios-form','ios-workspace','ios-workspace-docked','ipad'];
const checks = [];
try {
  for (const name of names) {
    const [width,height] = name==='ipad'?[1194,834]:name.startsWith('ios')?[1206,2622]:[1080,2400];
    const page = await createPage(browser, join(root, 'docs/promo/index.html'), width,height,{gallery:name});
    try {
      await page.frame(0);
      const result = await page.evaluate(`(() => {
        const root=document.querySelector('.gallery-still'),display=root.querySelector('.phone-screen,.ipad-screen');
        const rect=display.getBoundingClientRect(),titles=[...root.querySelectorAll('.android-row-title,.ios-name')];
        return {
          dimensions:[Math.round(rect.width),Math.round(rect.height)],pageColor:getComputedStyle(display).backgroundColor,
          title:root.querySelector('.android-homebar strong,.ios-title,.ipad-title')?.textContent,
          rowHeight:root.querySelector('.android-row,.ios-card')?.offsetHeight,tileWidth:root.querySelector('.app-tile')?.offsetWidth,
          hasBottomAdd:!!root.querySelector('.android-add-row'),
          singleLine:titles.every(el=>getComputedStyle(el).whiteSpace==='nowrap'&&getComputedStyle(el).textOverflow==='ellipsis'),
          longTitleTruncated:titles.some(el=>el.scrollWidth>el.clientWidth),
          footerText:root.querySelector('.android-footer,.ios-footer')?.textContent.trim(),
          controlSize:root.querySelector('.web-float>div')?.offsetWidth,collapsed:root.querySelector('.web-edge')?.style.opacity,
          images:[...root.querySelectorAll('img')].every(image=>image.complete&&image.naturalWidth>0),
          fonts:[...document.fonts].every(font=>font.status==='loaded'),
        };
      })()`);
      assert.deepEqual(result.dimensions,[width,height]);assert.equal(result.images,true);assert.equal(result.fonts,true);
      assert.equal(result.hasBottomAdd,false);
      if(name.endsWith('-home')) {
        assert.equal(result.title,'连接');assert.equal(result.pageColor,'rgb(242, 242, 241)');
        assert.equal(result.rowHeight,78);assert.equal(result.tileWidth,44);
        assert.equal(result.singleLine,true);assert.equal(result.longTitleTruncated,true);
      }
      if(name.endsWith('-form'))assert.equal(result.footerText,name.startsWith('ios')?'保存修改':'保存并打开');
      if(name.startsWith('ios-workspace')){assert.equal(result.controlSize,44);assert.equal(result.collapsed,name.endsWith('docked')?'1':'0');}
      await writeFile(join(output,`${name}.png`),await page.frame(0,'png'));
      checks.push({name,...result});console.log(`Verified ${name}: ${width}×${height}`);
    } finally { await page.close(); }
  }
  const page = await createPage(browser,join(root,'docs/promo/index.html'));
  try {
    for(const [time,expression] of [
      [13.4,'getComputedStyle(document.getElementById("pair-hold")).opacity > 0.9'],
      [15.1,'getComputedStyle(document.getElementById("pair-scanner")).opacity === "1"'],
      [18,'getComputedStyle(document.getElementById("pair-saved")).opacity === "1"'],
      [26.5,'getComputedStyle(document.getElementById("web-handle")).opacity === "1"'],
      [27.4,'getComputedStyle(document.getElementById("web-buttons")).opacity === "1"'],
      [34.1,'document.querySelector("#manage .saved-group .android-row:nth-child(2)").classList.contains("is-favorite")'],
    ]){await page.frame(Math.round(time*60));assert.equal(await page.evaluate(expression),true,`Timeline state at ${time}s`);}
  } finally { await page.close(); }
  const render=join(root,'docs/promo/.render');await mkdir(render,{recursive:true});
  await writeFile(join(render,'ui-checks.json'),JSON.stringify(checks,null,2)+'\n');
} finally { await browser.close(); }
