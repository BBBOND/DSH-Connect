import {resolve, dirname, join} from 'node:path';
import {fileURLToPath} from 'node:url';
import {mkdir, writeFile} from 'node:fs/promises';
import {launchBrowser, createPage} from './promo-browser.mjs';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const output = join(root, 'docs/promo/.render');
await mkdir(output, {recursive: true});
const browser = await launchBrowser();
const references = [
  {name: 'android-list', selector: '#hero-phone .phone', time: 3.4, width: 411, height: 914},
  {name: 'android-add-empty', selector: '#pair-phone .phone', time: 14.5, width: 411, height: 914},
  {name: 'android-add-filled', selector: '#pair-phone .phone', time: 18, width: 411, height: 914},
  {name: 'ios-list', selector: '#family-phone .phone', time: 38.5, width: 402, height: 874},
];
try {
  for (const reference of references) {
    const page = await createPage(browser, join(root, 'docs/promo/index.html'), reference.width, reference.height);
    try {
      await page.frame(Math.round(reference.time * 60));
      const measurements = await page.evaluate(`(() => {
        const phone=document.querySelector(${JSON.stringify(reference.selector)});
        const viewport=phone.querySelector('.phone-screen');
        const frame=phone.getBoundingClientRect(), display=viewport.getBoundingClientRect();
        const expectedAspect=phone.classList.contains('android')?1080/2400:402/874;
        if(Math.abs(display.width/display.height-expectedAspect)>.0001) throw new Error('Screen aspect ratio changed');
        const clone=phone.cloneNode(true);
        clone.querySelectorAll('[id]').forEach(element=>element.removeAttribute('id'));
        // Compare the app viewport to the native screenshot without the hardware bezel.
        Object.assign(clone.style,{position:'fixed',inset:'0 auto auto 0',zIndex:'99999',border:'0',borderRadius:'0',boxShadow:'none',width:'${reference.width}px',height:'${reference.height}px'});
        Object.assign(clone.querySelector('.phone-screen').style,{inset:'0',borderRadius:'0',boxShadow:'none'});
        clone.querySelector('.ios-island,.camera-hole')?.remove();
        document.body.append(clone);
        const row=clone.querySelector('.android-row');
        return {enclosureAspect:frame.width/frame.height,displayAspect:display.width/display.height,platform:${JSON.stringify(reference.name)},appBar:clone.querySelector('.android-appbar')?.getBoundingClientRect().height,row:row?.getBoundingClientRect().height,pageColor:getComputedStyle(clone.querySelector('.phone-screen')).backgroundColor,fonts:[...document.fonts].map(f=>({family:f.family,status:f.status}))};
      })()`);
      await writeFile(join(output, `html-${reference.name}.png`), await page.frame(Math.round(reference.time * 60), 'png'));
      console.log(JSON.stringify(measurements));
    } finally { await page.close(); }
  }
} finally { await browser.close(); }
