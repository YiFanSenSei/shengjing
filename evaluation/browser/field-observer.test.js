'use strict';
// Run from evaluation.verify_field_handoff with a synthetic Android export.
// Keep the original offline page and its CSP intact. Wait for a real download
// instead of fetching a blob URL or dumping the DOM at a guessed time.
const { chromium } = require('playwright-core');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { pathToFileURL } = require('node:url');

async function verify(executablePath, output, device) {
  const browser = await chromium.launch({
    executablePath, headless: true,
    args: ['--disable-background-networking', '--no-first-run', '--disable-extensions']
  });
  const errors = [], network = [];
  try {
    const page = await browser.newPage({ viewport: { width: 320, height: 860 }, acceptDownloads: true });
    page.setDefaultTimeout(8000);
    page.on('pageerror', error => errors.push(error.message));
    await page.route('**/*', route => {
      if (route.request().url().startsWith('file:///')) return route.continue();
      network.push(route.request().resourceType());
      return route.abort();
    });
    // Control only observation times. Actual file reads and downloads are asynchronous.
    await page.addInitScript(() => {
      window.observationTime = 0;
      Object.defineProperty(performance, 'now', { value: () => window.observationTime });
    });
    await page.goto(pathToFileURL(path.join(__dirname, '..', 'field-observer.html')).href);
    const click = id => page.locator('#' + id).click();
    const action = async (time, selector) => {
      await page.evaluate(ms => { window.observationTime = ms; }, time);
      await page.locator(selector).click();
    };
    const load = async (data, message) => {
      // Avoid matching the previous page status while a replacement file is read.
      await page.locator('#file').setInputFiles([]);
      await page.locator('#file').setInputFiles({
        name: 'device.json', mimeType: 'application/json',
        buffer: Buffer.from(JSON.stringify(data))
      });
      await page.locator('#message').filter({ hasText: message }).waitFor();
    };
    const complete = page.locator('#complete');
    const rows = page.locator('#rows');
    const round = page.locator('#round');
    const [first, second] = device.phone;
    const at = first.at_s * 1000;
    await click('visits');
    await click('wearer');
    await click('start');
    await round.fill(device.round);
    await action(at - 300, 'button[value=knock]');
    await action(at + 100, 'button[value=knock]');
    await page.locator('#events select').selectOption('doorbell');
    await action(at + 250, '#watch');
    await action(at + 400, 'button[value=repeat]');
    await action(at + 500, 'button[value=repeat]');
    await click('undo');
    await action(at + 550, 'button[value=repeat]');
    await action(at + 700, 'button[value=distractor]');
    await action(at + 800, 'button[value=distractor]');
    await action(device.duration_s * 1000 + 500, '#stop');

    await load({ ...device, phone: [{ ...first, label: 'uncertain_ring' }, second] }, '已载入');
    assert.match(await rows.innerText(), /待确认铃声/);
    assert.doesNotMatch(await rows.innerText(), /undefined/);
    assert.doesNotMatch(await page.locator('#sounds').innerText(), /待确认铃声/);
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1));
    await complete.check();
    const other = device.round === '00000000' ? '11111111' : '00000000';
    await round.fill(other);
    assert.ok(await complete.isDisabled());
    assert.ok(!(await complete.isChecked()));
    assert.equal(await rows.innerText(), '');
    await round.fill(device.round);
    for (const [invalid, message] of [
      [{ round: other }, '核对手机场次编号'],
      [{ duration_s: 0 }, '场次时长'],
      [{ simulated_excluded: -1 }, '模拟提醒数量'],
      [{ phone: [first, { ...second, n: 1 }] }, '序号或时间异常'],
      [{ phone: [first, { ...second, at_s: 0 }] }, '序号或时间异常'],
      [{ phone: [first, { ...second, at_s: device.duration_s + 1 }] }, '序号或时间异常'],
      [{ phone: [{ ...first, label: 'unknown' }] }, '无法识别'],
      [{ phone: [{ ...first, delivery: 'unknown' }] }, '无法识别']
    ]) {
      await load({ ...device, ...invalid }, message);
      assert.ok(await complete.isDisabled());
      assert.equal(await rows.innerText(), '');
    }
    await load({ ...device, duration_s: device.duration_s + 10 }, '观察时长不足');
    assert.ok(await complete.isDisabled());

    await load(device, '已载入');
    assert.ok(await page.locator('#events select').isDisabled());
    assert.equal(await rows.locator('select').count(), 1);
    await page.getByLabel('第 1 条的腕上观察').selectOption('0');
    await complete.check();
    const receipt = page.waitForEvent('download');
    await click('save');
    const download = await receipt;
    assert.equal(download.suggestedFilename(), 'observer-' + device.round + '.json');
    await download.saveAs(output);
    const result = JSON.parse(fs.readFileSync(output, 'utf8'));
    assert.equal(result.round, device.round);
    assert.equal(result.complete, true);
    assert.deepEqual(result.wrist, [{ n: 1, wrist: 'seen', wrist_s: (at + 250) / 1000 }]);
    assert.deepEqual(network, []);
    assert.deepEqual(errors, []);
  } finally {
    await browser.close();
  }
}

verify(process.argv[2], process.argv[3], JSON.parse(fs.readFileSync(0, 'utf8'))).catch(error => {
  console.error(error);
  process.exitCode = 1;
});
