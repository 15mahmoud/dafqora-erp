#!/usr/bin/env node
'use strict';
const { chromium } = require(process.env.DAFQORA_PLAYWRIGHT_MODULE || 'playwright');
const { randomBytes } = require('node:crypto');
const { writeFileSync } = require('node:fs');
const assert = require('node:assert/strict');

const input = process.argv[2] || '';
const resultPath = process.argv[3];
const base = new URL(input);
if (process.env.DAFQORA_DISPOSABLE_QA !== '1' || base.protocol !== 'http:' ||
    !['localhost','127.0.0.1','[::1]'].includes(base.hostname) || base.pathname !== '/' ||
    base.username || base.password || base.search || base.hash) {
  throw new Error('Only a disposable local ERP instance is supported.');
}
const tag = randomBytes(5).toString('hex');
const user = { email: 'dafqora-ui-' + tag + '@example.test', password: 'E2e' + randomBytes(18).toString('hex') };
const sku = 'QA-UI-' + tag;
const checks = [];
const prerequisites = new Set();
const uncaught = [];
const timeout = 10000;


async function phase(name, deps, fn) {
  if (!deps.every(x => prerequisites.has(x))) {
    checks.push({name,status:'SKIP',details:'Prerequisite: '+deps.join(', ')});
    return;
  }
  console.log('RUN',name);
  try { await fn(); prerequisites.add(name); checks.push({name,status:'PASS'}); }
  catch (e) {
    const parts = String(e?.message || e).split('\n').slice(0,4);
    const details=parts.join(' | ').replaceAll(user.email,'[synthetic email]').replaceAll(user.password,'[redacted]');
    checks.push({name,status:'FAIL',details});
    console.log('DETAIL',name,details);
  }
}

function resource(page, route) {
  return page.waitForResponse(r => {
    const url = new URL(r.url());
    return url.origin === base.origin && url.pathname === '/api/v1'+route && r.request().method() === 'POST';
  }, { timeout });
}
async function commit(page, route, target) {
  const [response] = await Promise.all([resource(page, route), target.click({ timeout })]);
  const body = await response.json();
  if (!response.ok() || !body.success) throw new Error(route+' returned '+response.status()+': '+(body.error?.code || 'MISSING_ENVELOPE'));
  return body.data;
}
function button(page, name) { return page.getByRole('button', { name, exact: typeof name === 'string' }); }
function heading(page, name) { return page.getByRole('heading', { name, exact: typeof name === 'string' }); }
function field(b,name) {
  return b.locator('input[name="'+name+'"], select[name="'+name+'"], textarea[name="'+name+'"]');
}
async function checkDir(page, direction, lang) {
  const got = await page.locator('html').evaluate(e => [e.dir,e.lang]);
  assert.deepEqual(got,[direction,lang]);
}
async function show(p) { await p.waitFor({state:'visible',timeout}); }
async function nav(page, name) {
  const overlay=page.getByRole('dialog');
  if(await overlay.isVisible()){
    await page.keyboard.press('Escape');
    await overlay.waitFor({state:'hidden',timeout});
  }
  const navigation = page.getByRole('navigation', { name:'Workspace navigation' });
  await button(navigation, name).click({timeout});
  await show(heading(page, name));
}
async function newEditor(page, cmp, headingText) {
  await button(page, cmp).click({timeout});
  const panel = page.getByRole('dialog');
  await show(heading(panel,headingText));
  return panel;
}

const save = panel => button(panel, /^Save operation/);
async function selectFirst(fieldLocator) {
  await fieldLocator.locator('option:not([value=""])').first().waitFor({state:'attached',timeout});
  const val=await fieldLocator.locator('option:not([value=""])').first().getAttribute('value');
  assert.ok(val);
  await fieldLocator.selectOption(val,{timeout});
}
async function browserContext(browser, viewport, mobile=false) {
  const context = await browser.newContext({viewport, isMobile:mobile, hasTouch:mobile, locale:'ar-EG'});
  await context.route('**/*', async route => {
    if (!route.request().url().startsWith(base.origin+'/')) return route.abort();
    return route.continue();
  });
  return context;
}
async function narrow(page, label) {
  const sizes = await page.evaluate(() => ({ client:document.documentElement.clientWidth, scroll:document.documentElement.scrollWidth }));
  assert.ok(sizes.client > 0 && sizes.scroll <= sizes.client+1, label+' outer viewport overflows: '+JSON.stringify(sizes));
}

async function run() {
  const opts={headless:true};
  if (process.env.DAFQORA_CHROMIUM) opts.executablePath=process.env.DAFQORA_CHROMIUM;
  if (process.env.DAFQORA_DISABLE_BROWSER_SANDBOX==='1') opts.args=['--no-sandbox','--disable-dev-shm-usage'];
  const browser = await chromium.launch(opts);
  try {
    const desktop = await browserContext(browser,{width:1440,height:900});
    const page = await desktop.newPage();
    page.setDefaultTimeout(timeout);
    page.on('pageerror',e => uncaught.push(String(e.message)));
    await phase('desktop Arabic entry, brand and English direction', [], async () => {
      await page.goto(base.href,{waitUntil:'networkidle',timeout});
      await show(heading(page,'أهلًا بيك'));
      await checkDir(page,'rtl','ar');
      await narrow(page,'desktop Arabic sign-in');
      const icon = await page.request.get(new URL('/brand-mark.svg',base).href);
      assert.ok(icon.ok() && /<svg[\s>]/.test(await icon.text()),'brand SVG loads');
      await button(page,'التبديل للإنجليزية').click({timeout});
      await checkDir(page,'ltr','en');
      await show(heading(page,'Welcome back'));
    });
    await phase('owner onboarding through actual browser forms',
      ['desktop Arabic entry, brand and English direction'], async () => {
      await button(page,'New here? Create an account').click({timeout});
      await field(page,'fullName').fill('QA Desktop '+tag);
      await field(page,'email').fill(user.email);
      await field(page,'password').fill(user.password);
      await commit(page,'/auth/register',button(page,/^Create account/));
      await show(heading(page,'Set up your company'));
      await field(page,'businessNameAr').fill('اختبار واجهة '+tag);
      await field(page,'businessNameEn').fill('QA ERP '+tag);
      await field(page,'mainBranchNameAr').fill('فرع اختبار');
      await commit(page,'/tenants',button(page,/^Create company/));
      await show(heading(page,'Today’s operations'));
      if(process.env.DAFQORA_UI_OVERVIEW_SCREENSHOT){
        await page.waitForLoadState('networkidle');
        await page.screenshot({path:process.env.DAFQORA_UI_OVERVIEW_SCREENSHOT,fullPage:false});
      }
    });
    await phase('desktop catalog numeric form and Arabic item',
      ['owner onboarding through actual browser forms'], async () => {
      await nav(page,'Catalog');
      const editor = await newEditor(page,/^New product/,'New product');
      await field(editor,'sku').fill(sku);
      await field(editor,'nameAr').fill('صندوق شاشة اختبار');
      await field(editor,'nameEn').fill('QA Browser Box');
      await field(editor,'barcode').fill('B-'+sku);
      await field(editor,'defaultCostPrice').fill('20.2500');
      await field(editor,'sellingPrice').fill('30.7500');
      await field(editor,'taxRate').fill('0');
      await field(editor,'minStockThreshold').fill('2');
      const p=await commit(page,'/products',save(editor));
      assert.equal(Number(p.defaultCostPrice),20.25);
      await show(page.getByRole('row').filter({hasText:sku}));
      await page.getByRole('dialog').waitFor({state:'hidden',timeout});
    });
    await phase('CSV preview flags multiple invalid fields without writes',
      ['desktop catalog numeric form and Arabic item'], async () => {
      const postHits = [];
      const listener = request => { if (request.method()==='POST' && new URL(request.url()).pathname==='/api/v1/products') postHits.push(1); };
      page.on('request',listener);
      try{
        await page.locator('input[type=file]').setInputFiles({name:'qa-catalog.csv',mimeType:'text/csv',
          buffer:Buffer.from('sku,nameAr,unitOfMeasure,defaultCostPrice,sellingPrice\n'+sku+',,WRONG,-1,nope\n')});
        const row = page.locator('.import-card tr').filter({hasText:sku});
        await show(row);
        assert.ok(await row.locator('.tag.warn').count()>=2,'two or more validation issues rendered');
        assert.equal(postHits.length,0);
      }finally{page.off('request',listener)}
    });
    let orderId,saleId;
    await phase('desktop order and partial receipt forms',
      ['desktop catalog numeric form and Arabic item'], async () => {
      await nav(page,'Purchasing');
      let editor = await newEditor(page,'New supplier','New supplier');
      await field(editor,'nameAr').fill('مورد اختبار الواجهة');
      await field(editor,'nameEn').fill('QA Supplier UI');
      await commit(page,'/suppliers',save(editor));
      editor = await newEditor(page,/^Purchase order/,'New purchase order');
      await selectFirst(field(editor,'supplierId'));
      await field(editor,'orderNumber').fill('PO-UI-'+tag);
      await selectFirst(field(editor,'pn0'));
      await field(editor,'qn0').fill('5');
      await field(editor,'c0').fill('20.2500');
      const order=await commit(page,'/purchases',save(editor));
      assert.equal(order.status,'OPEN');
      orderId=order.id;
      await button(page.getByRole('row').filter({hasText:'PO-UI-'+tag}),'Details').click({timeout});
      editor = await newEditor(page,'Record receipt','Receive purchase order');
      await field(editor,'invoiceNumber').fill('PI-UI-'+tag);
      await field(editor,'q0').fill('4');
      const updated=await commit(page,'/purchases/'+orderId+'/receipts',save(editor));
      assert.equal(updated.status,'PARTIAL');
      assert.equal(Number(updated.lines[0].receivedQuantity),4);
      await show(page.locator('.detail').getByText('Partial receipt',{exact:false}).first());
    });
    await phase('desktop sale, cash collection and return forms',
      ['desktop order and partial receipt forms'], async () => {
      await nav(page,'Sales & collections');
      let editor = await newEditor(page,'New customer','New customer');
      await field(editor,'nameAr').fill('عميل اختبار الواجهة');
      await field(editor,'nameEn').fill('QA Customer UI');
      await commit(page,'/sales/customers',save(editor));
      editor = await newEditor(page,/^Post sale/,'Post sale and delivery');
      await selectFirst(field(editor,'customerId'));
      await selectFirst(field(editor,'pn0'));
      await field(editor,'qn0').fill('2');
      await field(editor,'p0').fill('30.7500');
      const sale=await commit(page,'/sales',save(editor));
      assert.equal(Number(sale.dueAmount),61.50);
      saleId=sale.id;
      await button(page.getByRole('row').filter({hasText:sale.documentNumber}),'Details').click({timeout});
      editor = await newEditor(page,'Record collection','Record payment');
      await field(editor,'amount').fill('10.25');
      const payment=await commit(page,'/sales/'+saleId+'/payments',save(editor));
      assert.equal(Number(payment.dueAmount),51.25);
      editor = await newEditor(page,'Return items','Record sales return');
      await field(editor,'reason').fill('Synthetic QA return');
      await field(editor,'q0').fill('1');
      const returned=await commit(page,'/sales/'+saleId+'/returns',save(editor));
      assert.equal(Number(returned.dueAmount),20.50);
      await show(page.locator('.detail').getByText(/20\.50/).first());
    });
    await phase('mobile Arabic sign-in, menu and readable narrow dashboard',
      ['owner onboarding through actual browser forms'], async () => {
      const m=await browserContext(browser,{width:390,height:844},true);
      try{
        const mp=await m.newPage();
        mp.setDefaultTimeout(timeout);
        mp.on('pageerror',e=>uncaught.push(String(e.message)));
        await mp.goto(base.href,{waitUntil:'networkidle',timeout});
        await checkDir(mp,'rtl','ar');
        await show(heading(mp,'أهلًا بيك'));
        await narrow(mp,'Arabic mobile sign-in');
        await field(mp,'identifier').fill(user.email);
        await field(mp,'password').fill(user.password);
        await commit(mp,'/auth/login',button(mp,/^دخول مساحة العمل/));
        await show(heading(mp,'نظرة على شغل النهارده'));
        await narrow(mp,'Arabic mobile dashboard');
        if(process.env.DAFQORA_UI_MOBILE_SCREENSHOT) await mp.screenshot({path:process.env.DAFQORA_UI_MOBILE_SCREENSHOT,fullPage:false});
        await button(mp,'القائمة').click({timeout});
        await nav(mp,'الأصناف');
        if(prerequisites.has('desktop catalog numeric form and Arabic item')) await show(mp.getByRole('row').filter({hasText:sku}));
        await narrow(mp,'Arabic mobile catalog');
      }finally{ await m.close(); }
    });
    await phase('keyboard focus stays inside the catalog editor',
      ['desktop catalog numeric form and Arabic item'], async () => {
        await nav(page,'Catalog');
        const panel = await newEditor(page,/^New product/,'New product');
        await panel.locator('#editor-title').evaluate(e=>e.focus());
        await page.keyboard.press('Shift+Tab');
        assert.ok(await panel.evaluate(e=>e.contains(document.activeElement)),'Shift+Tab from dialog heading must not leave dialog');
        await page.keyboard.press('Tab');
        assert.ok(await panel.evaluate(e=>e.contains(document.activeElement)),'Tab at dialog boundary must not leave dialog');
        await page.keyboard.press('Escape');
        await panel.waitFor({state:'hidden',timeout});
    });
    await phase('desktop inventory receipt, balances, and movement ledger',
      ['desktop sale, cash collection and return forms'], async () => {
        await nav(page,'Inventory');
        const productRow=page.getByRole('row').filter({hasText:sku});
        await show(productRow.getByRole('cell',{name:'3',exact:true}));
        const editor=await newEditor(page,/^Manual receipt/,'Manual receipt');
        await selectFirst(field(editor,'productId'));
        await field(editor,'quantity').fill('2');
        await field(editor,'unitCost').fill('20.25');
        await commit(page,'/inventory/receipt',save(editor));
        await show(productRow.getByRole('cell',{name:'5',exact:true}));
        await button(page,'Movement ledger').click({timeout});
        await show(page.getByRole('cell',{name:'Sales return',exact:true}).or(page.getByRole('cell',{name:'Sale return',exact:true})));
    });
    await phase('desktop branches settings and selector refresh',
      ['owner onboarding through actual browser forms'], async () => {
        await nav(page,'Branches & settings');
        const editor=await newEditor(page,/^New branch/,'New branch');
        const branchCode='QA-'+tag.toUpperCase();
        await field(editor,'code').fill(branchCode);
        await field(editor,'nameAr').fill('فرع تخزين تجريبي');
        await field(editor,'nameEn').fill('QA Warehouse');
        await commit(page,'/branches',save(editor));
        await show(page.getByRole('row').filter({hasText:branchCode}));
        const selector=page.getByRole('combobox',{name:'Select branch',exact:true});
        const option=selector.locator('option').filter({hasText:'QA Warehouse'});
        await option.waitFor({state:'attached',timeout});
        await selector.selectOption({label:'QA Warehouse'});
    });
    await phase('commit a valid CSV through the review and import workflow',
      ['desktop catalog numeric form and Arabic item'], async () => {
        await nav(page,'Catalog');
        const importSku = sku+'-CSV';
        await page.locator('input[type=file]').setInputFiles({name:'qa-catalog-valid.csv',mimeType:'text/csv',
          buffer:Buffer.from('sku,nameAr,defaultCostPrice,sellingPrice,unitOfMeasure\n'+importSku+',عبوة استيراد,5.50,8.75,PIECE\n')});
        await show(page.locator('.import-card').getByText('Preview valid',{exact:true}));
        const result=await commit(page,'/products/bulk',button(page,'Commit catalog import'));
        assert.equal(result.createdCount,1);
        await show(page.locator('.records tr').filter({hasText:importSku}));
    });
    await phase('no uncaught browser JS errors',[],async ()=>{
      if (process.env.DAFQORA_UI_SCREENSHOT && prerequisites.has('owner onboarding through actual browser forms')) {
        await page.screenshot({path:process.env.DAFQORA_UI_SCREENSHOT,fullPage:false});
      }
      assert.deepEqual(uncaught,[]);
    });
    await desktop.close();
  } finally {
    await browser.close();
  }
}

run().catch(e => { checks.push({name:'browser startup',status:'FAIL',details:String(e.message).split('\n').slice(0,6).join(' | ')}); }).finally(()=>{
  for(const c of checks) console.log(c.status, c.name, c.details||'');
  const counts=Object.fromEntries(['PASS','FAIL','SKIP'].map(k=>[k,checks.filter(x=>x.status===k).length]));
  if(resultPath) writeFileSync(resultPath,JSON.stringify({counts,checks},null,2)+'\n','utf8');
  console.log('UI SUMMARY',counts);
  process.exitCode = counts.FAIL || counts.SKIP ? 1 : 0;
});
