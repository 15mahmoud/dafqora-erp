import test from 'node:test';import assert from 'node:assert/strict';import {previewCsv} from './src/import-preview.mjs';
const head='sku,nameAr,defaultCostPrice,sellingPrice,unitOfMeasure\n';
test('checks all invalid columns and duplicates in the same preview',()=>{const rows=previewCsv(head+'X,,"10,3",-2,UNKNOWN\nX,ورق,10.1234,12,PIECE');assert.deepEqual(rows[0].issues,['NAME_REQUIRED','INVALID_COST','INVALID_PRICE','INVALID_UNIT']);assert.deepEqual(rows[1].issues,['DUPLICATE']);});
test('quoted fields, newline line numbers, and escaped quotes',()=>{const rows=previewCsv(head+'X,"اسم ""مميز""\nوسطر",10,12,PIECE\nY,اسم,0,3,BOX');assert.equal(rows[0].nameAr,'اسم "مميز"\nوسطر');assert.equal(rows[1].line,4);});
test('rejects missing headers and unfinished quotes',()=>{assert.throws(()=>previewCsv('sku,nameAr\nX,name'),/INVALID_HEADERS/);assert.throws(()=>previewCsv(head+'"X'),/INVALID_CSV/);});

test('late token refresh cannot replace a new same-user session or retry an old request',async t=>{
 const {Api}=await import('./src/api.ts');
 const api=new Api(), user={id:'user1',fullName:'Fixture'};
 let beginRefresh, finishRefresh, writes=0;
 const started=new Promise(resolve=>{beginRefresh=resolve;});
 const pending=new Promise(resolve=>{finishRefresh=resolve;});
 const auth=(accessToken,refreshToken)=>({user,accessToken,refreshToken,requiresTenantSelection:false,tenants:[],accessibleBranches:[]});
 t.mock.method(globalThis,'fetch',async(url,opts)=>{
  if(url.endsWith('/auth/refresh')){beginRefresh();return pending;}
  writes++;
  assert.equal(opts.headers.get('Authorization'),'Bearer old');
  return Response.json({success:false,error:{code:'AUTH'}},{status:401});
 });
 api.setSession(auth('old','old-refresh'));
 const outdated=api.call('/writes',{fixture:true});
 await started;
 api.setSession(undefined);
 api.setSession(auth('new','new-refresh'));
 finishRefresh(Response.json({success:true,data:auth('stale-rotated','stale-rotated-refresh')}));
 await assert.rejects(outdated,e=>e.status===401);
 assert.equal(api.current().accessToken,'new');
 assert.equal(writes,1);
});

test('opening CSV distinguishes stock and money and never accepts duplicate physical inventory rows',async()=>{
 const {parseOpeningCsv}=await import('./src/opening-file.mjs');
 const items=parseOpeningCsv('sku;quantity;unitCost\r\nA;6;25.5\r\na;2;27\r\n','stock');
 assert.equal(items[0].quantity,'6');assert.deepEqual(items[0].issues,[]);assert.deepEqual(items[1].issues,['DUPLICATE']);
 const money=parseOpeningCsv('party,amount,reference,dueDate\n"Company, LTD",12.99,R-1,2026-02-14\nA,12.999,R-2,2026-02-30','receivables');
 assert.equal(money[0].party,'Company, LTD');assert.deepEqual(money[1].issues,['AMOUNT','DATE']);
});
test('opening CSV rejects ambiguous headers and malformed quotes',async()=>{
 const {parseOpeningCsv}=await import('./src/opening-file.mjs');
 assert.throws(()=>parseOpeningCsv('sku,sku,unitCost\nA,2,1','stock'),/HEADERS/);
 assert.throws(()=>parseOpeningCsv('sku,quantity,unitCost\n"A,2,1','stock'),/CSV/);
});
