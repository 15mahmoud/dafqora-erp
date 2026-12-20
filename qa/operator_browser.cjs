const assert = require('node:assert/strict');
const { chromium } = require(process.env.DAFQORA_PLAYWRIGHT_MODULE || 'playwright');

(async () => {
  const browser = await chromium.launch({ executablePath: process.env.DAFQORA_CHROMIUM || undefined });
  try {
    const page = await browser.newPage({ viewport: { width: 390, height: 844 } });
    const errors = [];
    page.on('pageerror', err => errors.push(err.message));
    await page.goto(process.env.DAFQORA_QA_OPERATOR_BASE + '/');
    await page.getByLabel('كلمة السر').fill(process.env.DAFQORA_QA_OPERATOR_PASSWORD);
    await page.getByLabel('كود المصادقة أو الاسترداد').fill(process.env.DAFQORA_QA_OPERATOR_RECOVERY);
    await page.getByRole('button', { name: 'دخول آمن' }).click();
    await page.getByRole('heading', { name: 'شركات دفقورا' }).waitFor();
    assert.equal(await page.locator('html').getAttribute('dir'), 'rtl');
    await page.getByLabel('بحث باسم الشركة أو المعرّف').fill('Synthetic Beta');
    await page.getByRole('button', { name: 'بحث' }).click();
    await page.getByRole('link', { name: 'إدارة Synthetic Beta' }).click();
    await page.getByLabel('اسم الباقة (اختياري)').fill('Wholesale');
    await page.getByLabel('سبب التغيير').fill('Synthetic browser renewal');
    await page.getByRole('button', { name: 'تفعيل / تجديد' }).click();
    await page.getByRole('status').waitFor();
    await page.getByText('Synthetic browser renewal', { exact: true }).waitFor();
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true);
    await page.getByRole('button', { name: 'تسجيل الخروج' }).click();
    await page.getByRole('heading', { name: 'ادخل لوحة دفقورا' }).waitFor();
    assert.deepEqual(errors, []);
    console.log('PASS live Chromium operator flow: mobile RTL, login, finding company, renewal, audit, logout');
  } finally {
    await browser.close();
  }
})().catch(e => { console.error(e.name, String(e.message).split('\n')[0]); process.exitCode = 1; });
