#!/usr/bin/env node
'use strict';
const assert=require('node:assert/strict');
const {readFileSync,writeFileSync}=require('node:fs');
const {randomBytes}=require('node:crypto');
const {chromium}=require(process.env.DAFQORA_PLAYWRIGHT_MODULE||'playwright');
const base=new URL(process.argv[2]||'');
const output=process.argv[3];
if(process.env.DAFQORA_DISPOSABLE_QA!=='1'||base.protocol!=='http:'||
  !['localhost','127.0.0.1','[::1]'].includes(base.hostname)||base.pathname!=='/'||base.search||base.hash||base.username||base.password)
  throw Error('Use an explicitly disposable loopback ERP instance.');
const tag=randomBytes(5).toString('hex');
const secret='Qa1_'+randomBytes(20).toString('hex');
const email='owner-upgrade-'+tag+'@example.test',manager='manager-upgrade-'+tag+'@example.test';
const sku='UP-'+tag.toUpperCase(), customerName='عميل اختبار '+tag, supplierName='مورد اختبار '+tag;
const results=[], good=new Set(), uncaught=[];
const cap=12000;
let token, branch, productId, customerId, supplierId, activeOrder;
const arRef='AR-'+tag,apRef='AP-'+tag;
const redact=s=>s.replaceAll(email,'[synthetic user]').replaceAll(manager,'[synthetic user]').replaceAll(secret,'[redacted]');
const btn=(p,n)=>p.getByRole('button',{name:n,exact:typeof n==='string'});
const head=(p,n)=>p.getByRole('heading',{name:n,exact:typeof n==='string'});
const group=(p,n)=>p.getByRole('group',{name:n,exact:true});
const control=(p,name)=>p.locator('label').filter({hasText:new RegExp('^'+Array.from(name,c=>'.*+?^$()[]{}|'.includes(c)?'\\'+c:c).join(''))}).locator('input,select,textarea');
const named=(p,n)=>p.locator('[name="'+n+'"]');
const wait=p=>p.waitFor({state:'visible',timeout:cap});
async function phase(name,deps,action){
  if(deps.some(x=>!good.has(x))){results.push({name,status:'SKIP',details:'Failed prerequisite'});return;}
  console.log('RUN',name);
  try{await action();good.add(name);results.push({name,status:'PASS'});}
  catch(e){
    const details=redact(String(e?.message||e).replace(/\x1b\[[0-9;]*m/g,'').split('\n').slice(0,5).join(' | '));
    results.push({name,status:'FAIL',details});console.log('DETAIL',name,details);
  }
}
function response(page,method,path){
  return page.waitForResponse(r=>new URL(r.url()).origin===base.origin&&new URL(r.url()).pathname==='/api/v1'+path&&
    r.request().method()===method,{timeout:cap});
}
async function decode(response,path,status){
  const pay=await response.json();
  if(response.status()!==status||pay.success!==true) throw Error(path+' returned '+response.status()+' / '+(pay.error?.code||'ERROR'));
  return pay.data;
}
async function clickRest(page,method,path,target,status=201){
  const [r]=await Promise.all([response(page,method,path),target.click({timeout:cap})]);
  return decode(r,path,status);
}
async function api(page,method,path,data,status=200,auth=token){
  const r=await page.request.fetch(new URL('/api/v1'+path,base).href,{method,data,maxRedirects:0,timeout:cap,
   headers:auth?{Authorization:'Bearer '+auth}:{}});
  if(status>=400){assert.equal(r.status(),status,path+' response status');return;}
  return decode(r,path,status);
}
async function startPage(context){
  const p=await context.newPage();
  p.setDefaultTimeout(cap);
  p.on('pageerror',e=>uncaught.push(redact(e.message)));
  await p.goto(base.href,{waitUntil:'networkidle',timeout:cap});
  return p;
}
async function context(browser,mobile=false){
  const c=await browser.newContext({viewport:mobile?{width:390,height:844}:{width:1440,height:950},
    isMobile:mobile,hasTouch:mobile,acceptDownloads:true,locale:'ar-EG'});
  await c.route('**/*',route=>new URL(route.request().url()).origin===base.origin?route.continue():route.abort());
  return c;
}
async function switchEnglish(p){
  await btn(p,'التبديل للإنجليزية').click();
  await wait(head(p,'Welcome back'));
  assert.equal(await p.locator('html').getAttribute('dir'),'ltr');
}
async function nav(p,name){
  await btn(p.getByRole('navigation',{name:'Workspace navigation'}),name).click();
  await wait(head(p,name));
}
function csv(box,text){
  return box.locator('input[type=file]').setInputFiles({name:'synthetic-upload.csv',mimeType:'text/csv',buffer:Buffer.from(text)});
}
async function stock(p){return Number((await api(p,'GET','/inventory/balances?branchId='+branch)).find(r=>r.productId===productId)?.quantityOnHand||0);}
async function run(){
  const opts={headless:true,args:['--no-sandbox','--disable-dev-shm-usage','--disable-gpu']};
  if(process.env.DAFQORA_CHROMIUM)opts.executablePath=process.env.DAFQORA_CHROMIUM;
  const browser=await chromium.launch(opts);
  try{
    const guest=await context(browser,true);
    await phase('public Arabic help guide without authentication',[],async()=>{
      const p=await startPage(guest);
      const [guide]=await Promise.all([guest.waitForEvent('page',{timeout:cap}),
        p.getByRole('link',{name:/دليل الاستخدام/}).click()]);
      await wait(head(guide,'دليل تشغيل دفقورا'));
      assert.equal(new URL(guide.url()).pathname,'/guide/index.html');
      assert.equal(await guide.locator('html').getAttribute('dir'),'rtl');
      await wait(btn(guide,'اطبع الدليل'));
      assert.equal(await guide.evaluate(()=>document.documentElement.scrollWidth<=document.documentElement.clientWidth+1),true,'manual has no mobile overflow');
      await api(p,'GET','/products',undefined,401,null);
    });
    await guest.close();
    const owner=await context(browser);
    const p=await startPage(owner);
    await phase('real owner onboarding and master-data setup',[],async()=>{
      await switchEnglish(p);
      await btn(p,'New here? Create an account').click();
      await named(p,'fullName').fill('QA Upgrade Owner');
      await named(p,'email').fill(email);
      await named(p,'password').fill(secret);
      await clickRest(p,'POST','/auth/register',btn(p,/^Create account/));
      await named(p,'businessNameAr').fill('شركة اختبار الترقية');
      await named(p,'businessNameEn').fill('QA Upgrade Company');
      const c=await clickRest(p,'POST','/tenants',btn(p,/^Create company/));
      await wait(head(p,'Today’s operations'));
      token=c.accessToken;branch=c.accessibleBranches[0].id;
      productId=(await api(p,'POST','/products',{sku,nameAr:'عبوة تجريبية',nameEn:'QA Stock Box',unitOfMeasure:'PIECE',
        defaultCostPrice:10,sellingPrice:15,taxRate:0,minStockThreshold:1},201)).id;
      customerId=(await api(p,'POST','/sales/customers',{nameAr:customerName,nameEn:'QA Customer'},201)).id;
      supplierId=(await api(p,'POST','/suppliers',{nameAr:supplierName,nameEn:'QA Supplier'},201)).id;
      await api(p,'POST','/memberships',{email:manager,fullName:'QA Branch Manager',initialPassword:secret,
        role:'ROLE_BRANCH_MANAGER',defaultBranchId:branch,branchIds:[branch]},201);
    });
    await phase('CSV opening validates real stock and both party balances without writing', ['real owner onboarding and master-data setup'],async()=>{
      await nav(p,'Opening balances');
      await csv(group(p,'Opening stock'),'sku,quantity,unitCost\n'+sku+',20,10\n');
      await csv(group(p,'Customer receivables'),'party,amount,reference,dueDate\n'+customerName+',70,'+arRef+',\n');
      await csv(group(p,'Supplier payables'),'party,amount,reference,dueDate\n'+supplierName+',60,'+apRef+',\n');
      const data=await clickRest(p,'POST','/opening-balances/preview',btn(p,'Validate opening batch'),200);
      assert.equal(Number(data.inventoryValue),200);assert.equal(Number(data.receivablesTotal),70);assert.equal(Number(data.payablesTotal),60);
      await wait(control(p,'I verified the branch and balances and want to post this batch'));
      assert.equal(await stock(p),0,'preview must not mutate stock');
      const before=await api(p,'GET','/opening-balances?branchId='+branch);
      assert.equal(before.summary,null,'preview must not create batch');
    });
    await phase('opening preview visibly shows both debt totals', ['CSV opening validates real stock and both party balances without writing'],async()=>{
      const total=async label=>p.locator('.tool-metrics div').filter({has:p.getByText(label,{exact:true})}).locator('dd').innerText();
      assert.match(await total('Customer receivables'),/70\.00/,'customer receivables metric');
      assert.match(await total('Supplier payables'),/60\.00/,'supplier payables metric');
    });
    await phase('opening CSV confirmation and collection from imported receivable', ['CSV opening validates real stock and both party balances without writing'],async()=>{
      const post=btn(p,'Post opening balances');
      assert.ok(await post.isDisabled(),'checkbox required');
      await control(p,'I verified the branch and balances and want to post this batch').check();
      const opened=await clickRest(p,'POST','/opening-balances/apply',post);
      assert.equal(Number(opened.inventoryValue),200);
      assert.equal(await stock(p),20);
      const row=p.getByRole('row').filter({hasText:arRef});
      await btn(row,'Select to collect').click();
      const pay=group(p,'Opening balance payment');
      await control(pay,'Amount').fill('10');
      await control(pay,'Method').selectOption('CASH');
      await control(pay,'Payment reference').fill('QA manual receipt');
      const debts=await api(p,'GET','/opening-balances?branchId='+branch);
      await clickRest(p,'POST','/opening-balances/receivables/'+debts.receivables[0].id+'/payments',btn(pay,'Post collection'));
      await wait(row.getByRole('cell',{name:/60\.00/}));
    });
    const mg=await context(browser);
    const mp=await startPage(mg);
    await phase('manager posts payout and discrepancy; owner-only review is unavailable', ['opening CSV confirmation and collection from imported receivable'],async()=>{
      await switchEnglish(mp);
      await named(mp,'identifier').fill(manager);await named(mp,'password').fill(secret);
      await clickRest(mp,'POST','/auth/login',btn(mp,/^Sign in to workspace/),200);
      await wait(head(mp,'Today’s operations'));
      assert.equal(await btn(mp.getByRole('navigation',{name:'Workspace navigation'}),'Opening balances').count(),0);
      await nav(mp,'Reconciliation & payouts');
      const date=await control(group(mp,'Review day'),'Date').inputValue();
      let report=await clickRest(mp,'GET','/finance/reconciliations',btn(mp,'Load expected amounts'),200);
      assert.equal(Number(report.expectedCash),10);
      const payment=group(mp,'Payment');
      await control(payment,'Supplier').selectOption(supplierId);
      await control(payment,'Amount').fill('7');
      await control(payment,'Method').selectOption('BANK_TRANSFER');
      await control(payment,'Payment reference').fill('QA branch transfer');
      const settlement=await clickRest(mp,'POST','/finance/supplier-payments',btn(payment,'Post payment'));
      assert.equal(settlement.direction,'OUTBOUND');assert.equal(Number(settlement.amount),7);
      await wait(mp.getByRole('row').filter({hasText:'QA branch transfer'}));
      report=await clickRest(mp,'GET','/finance/reconciliations',btn(mp,'Load expected amounts'),200);
      assert.equal(Number(report.expectedNonCash),-7);
      const entry=group(mp,'Count and review');
      await control(entry,'Actual cash').fill('9');
      await control(entry,'Actual non-cash').fill('-7');
      await control(entry,'Count note or review reason').fill('QA closing count shortage');
      const checked=await clickRest(mp,'POST','/finance/reconciliations',btn(entry,'Record count'));
      assert.equal(checked.date,date);assert.equal(checked.status,'DIFFERENCE');assert.equal(Number(checked.cashDifference),-1);
      assert.ok(await btn(entry,'Record review').isDisabled(),'manager cannot review');
      assert.equal(await btn(mp,'Select for reversal').count(),0,'manager cannot reverse');
    });
    await mg.close();
    await phase('owner reviews persisted manager close without erasing variance', ['manager posts payout and discrepancy; owner-only review is unavailable'],async()=>{
      await nav(p,'Reconciliation & payouts');
      const before=await clickRest(p,'GET','/finance/reconciliations',btn(p,'Load expected amounts'),200);
      assert.equal(before.status,'DIFFERENCE');
      const entry=group(p,'Count and review');
      await control(entry,'Count note or review reason').fill('QA owner review persists shortage');
      const reviewed=await clickRest(p,'POST','/finance/reconciliations/reviews',btn(entry,'Record review'));
      assert.equal(reviewed.status,'REVIEWED');assert.equal(Number(reviewed.cashDifference),-1);
      await wait(p.getByText(/QA owner review persists shortage/));
    });
    await phase('carton order and first partial delivery keep stock and receivable accurate', ['opening CSV confirmation and collection from imported receivable'],async()=>{
      await nav(p,'Delivery orders');
      const setup=group(p,'Product and price setup');
      await p.getByText('Carton size and customer price',{exact:true}).click();
      await control(setup,'Product').selectOption(productId);
      await control(setup,'Base units per carton').fill('4');
      await clickRest(p,'PUT','/sales/products/'+productId+'/packaging',btn(setup,'Save carton size'),200);
      const order=group(p,'New order');
      await control(order,'Customer').selectOption(customerId);
      const line=group(p,'Line 1');
      await control(line,'Product').selectOption(productId);
      await control(line,'Ordered quantity').fill('3');
      await control(line,'Selling unit').selectOption('CARTON');
      activeOrder=await clickRest(p,'POST','/sales',btn(p,'Save order'));
      assert.equal(activeOrder.deliveryStatus,'PENDING');assert.equal(Number(activeOrder.items[0].quantity),12);
      assert.equal(await stock(p),20);
      await p.getByRole('textbox',{name:/^Deliver now:/}).fill('4');
      const delivery=await clickRest(p,'POST','/sales/'+activeOrder.id+'/deliveries',btn(p,'Post delivered quantities'),200);
      assert.equal(delivery.deliveryStatus,'PARTIAL');assert.equal(Number(delivery.items[0].deliveredQuantity),4);
      assert.equal(Number(delivery.dueAmount),60);assert.equal(await stock(p),16);
    });
    await phase('separate equal delivery submissions are not mistaken for a retry', ['carton order and first partial delivery keep stock and receivable accurate'],async()=>{
      await p.getByRole('textbox',{name:/^Deliver now:/}).fill('4');
      const next=await clickRest(p,'POST','/sales/'+activeOrder.id+'/deliveries',btn(p,'Post delivered quantities'),200);
      assert.equal(Number(next.items[0].deliveredQuantity),8,'second intended installment must be a distinct posting');
      await p.getByRole('textbox',{name:/^Deliver now:/}).fill('4');
      const final=await clickRest(p,'POST','/sales/'+activeOrder.id+'/deliveries',btn(p,'Post delivered quantities'),200);
      assert.equal(final.deliveryStatus,'DELIVERED');assert.equal(Number(final.items[0].deliveredQuantity),12);
      assert.equal(await stock(p),8);
    });
    await phase('customer statement combines opening balance and delivered sale with printable scope',
      ['separate equal delivery submissions are not mistaken for a retry'],async()=>{
      await nav(p,'Reconciliation & payouts');
      const selection=group(p,'Customer selection');
      await clickRest(p,'GET','/sales/customers',btn(selection,'Load customers'),200);
      await control(selection,'Customer').selectOption(customerId);
      const statement=await clickRest(p,'GET','/exports/customer-statement',btn(selection,'Show statement'),200);
      assert.equal(statement.customerId,customerId);
      assert.equal(Number(statement.amountDue),240,'opening balance plus delivered sale');
      assert.ok(statement.documents.some(d=>d.reference===arRef));
      assert.ok(statement.documents.some(d=>d.reference===activeOrder.documentNumber));
      await wait(p.locator('.statement-print-area').getByRole('row').filter({hasText:arRef}));
      await wait(btn(p,'Print or save PDF'));
      await p.locator('body').evaluate(e=>e.classList.add('print-statement'));
      try{
        const pdf=await p.pdf({format:'A4',printBackground:true});
        assert.equal(pdf.subarray(0,4).toString(),'%PDF','Chromium renders statement to PDF');
        assert.ok(pdf.length>2000);
      }finally{await p.locator('body').evaluate(e=>e.classList.remove('print-statement'));}
    });
    await phase('owner downloads valid scoped branch JSON from settings', ['opening CSV confirmation and collection from imported receivable'],async()=>{
      await nav(p,'Branches & settings');
      const [,d]=await Promise.all([response(p,'GET','/exports/operations'),p.waitForEvent('download',{timeout:cap}),btn(p,'Download branch extract').click()]);
      assert.match(d.suggestedFilename(),/^dafqora-.*\.json$/);
      const raw=readFileSync(await d.path(),'utf8'), obj=JSON.parse(raw);
      assert.equal(obj.formatVersion,1);assert.equal(obj.branchId,branch);
      assert.ok(obj.datasets.catalog.some(p=>p.sku===sku));
      assert.ok(obj.datasets.openingReceivables.some(p=>p.reference===arRef));
      assert.ok(obj.datasets.openingPayables.some(p=>p.reference===apRef));
      assert.ok(!raw.includes(secret)&&!raw.includes(email));
    });
    await phase('no uncaught browser exceptions',[],async()=>assert.deepEqual(uncaught,[]));
    await owner.close();
  }finally{await browser.close();}
}
run().catch(e=>results.push({name:'launch/session',status:'FAIL',details:redact(String(e.message).split('\n')[0])})).finally(()=>{
  for(const r of results) console.log(r.status,r.name,r.details||'');
  const counts=Object.fromEntries(['PASS','FAIL','SKIP'].map(s=>[s,results.filter(r=>r.status===s).length]));
  if(output)writeFileSync(output,JSON.stringify({counts,checks:results},null,2)+'\n');
  console.log('UPGRADE UI SUMMARY',counts);
  process.exitCode=(counts.FAIL||counts.SKIP)?1:0;
});
