import { Component, computed, signal, HostListener } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Api, ApiFailure, Auth, Branch, Balance, Money, Movement, Page, Party, Product, Purchase, Sale } from './api';
import { WholesaleTools } from './wholesale-tools';
import { DeliveryDesk } from './delivery-desk';
import { CycleDesk } from './cycle-desk';
import { previewCsv } from './import-preview.mjs';

type View='home'|'catalog'|'stock'|'buy'|'sell'|'settings'|'opening'|'finance'|'deliveries'|'cycle';
type Mode='login'|'register'|'tenant'|'pick'|'app';
type EditorId='product'|'branch'|'category'|'supplier'|'customer'|'stockIn'|'stockOut'|'adjust'|'transfer'|'purchase'|'receive'|'sale'|'payment'|'return';
type Field={key:string;ar:string;en:string;type?:'number'|'text'|'tel'|'email'|'select'|'check';required?:boolean;min?:number;max?:number;step?:string;opts?:{value:string;label:string}[];};
type Line={productId:string;unitCost:string;unitPrice:string;quantity:string;taxRate:string;lineId:string;label?:string;max?:number};
type Preview={line:number;sku:string;nameAr:string;cost:string;price:string;unit:string;issues:string[]};
interface Card { ar:string; en:string; descAr:string;descEn:string; key:View; count:number; tone:string; }
const blankLine=():Line=>({productId:'',unitCost:'',unitPrice:'',quantity:'1',taxRate:'0',lineId:''});
const literals = ['PIECE','KG','GRAM','LITER','ML','PACK','CARTON','BOX','METER'];
const unitAr:Record<string,string>={PIECE:'قطعة',KG:'كيلوجرام',GRAM:'جرام',LITER:'لتر',ML:'مل',PACK:'عبوة',CARTON:'كرتونة',BOX:'صندوق',METER:'متر'};
const unitEn:Record<string,string>={PIECE:'Piece',KG:'Kilogram',GRAM:'Gram',LITER:'Litre',ML:'Millilitre',PACK:'Pack',CARTON:'Carton',BOX:'Box',METER:'Metre'};
const readLocale=()=>{try{return localStorage.getItem('dafqora.language')==='en'?'en':'ar'}catch{return 'ar'}};
@Component({
 selector:'app-root',standalone:true,imports:[FormsModule,WholesaleTools,DeliveryDesk,CycleDesk],templateUrl:'./workspace.html',
})
export class Workspace {
 readonly api=new Api();
 readonly language=signal<'ar'|'en'>(readLocale());
 readonly mode=signal<Mode>('login');
 readonly view=signal<View>('home');
 readonly busy=signal(false); readonly loading=signal(false);
 readonly error=signal(''); readonly formError=signal(''); readonly notice=signal('');
 readonly auth=signal<Auth|undefined>(undefined); readonly branchId=signal('');
 readonly filter=signal(''); readonly menu=signal(false); readonly reveal=signal(false);
 readonly products=signal<Product[]>([]); readonly balances=signal<Balance[]>([]);
 readonly movements=signal<Movement[]>([]); readonly purchases=signal<Purchase[]>([]); readonly sales=signal<Sale[]>([]);
 readonly branches=signal<Branch[]>([]); readonly suppliers=signal<Party[]>([]); readonly customers=signal<Party[]>([]);
 readonly categories=signal<Party[]>([]); readonly failed=signal<Set<string>>(new Set());
 readonly preview=signal<Preview[]|null>(null); readonly previewIssue=signal('');
 readonly stockTab=signal<'balances'|'movements'>('balances');
 readonly selectedSale=signal<Sale|null>(null); readonly selectedPurchase=signal<Purchase|null>(null);
 readonly page=signal(0); readonly productTotal=signal(0); readonly stockPage=signal(0); readonly stockTotal=signal(0);
 primary={identifier:'',password:'',email:'',fullName:'',businessNameAr:'',businessNameEn:'',mainBranchNameAr:''};
 editor:EditorId|null=null;
 values:Record<string,string|boolean>={};
 lines:Line[]=[];
 editProductId=''; operationKey=''; private attemptBody=''; private editAllowDecimal?:boolean; private editOriginalUnit?:string;
 private generation=0; private listGeneration=0;
 private mobileQuery=window.matchMedia('(max-width: 840px)');
 get ar() { return this.language()==='ar'; }
 t(ar:string,en:string) { return this.ar?ar:en; }
 readonly nav:{key:View; ar:string;en:string; icon:string}[]=[
 {key:'home',ar:'نظرة اليوم',en:'Daily overview',icon:'M3 4h7v7H3zm11 0h7v4h-7zm0 8h7v8h-7zM3 15h7v5H3z'},
 {key:'catalog',ar:'الأصناف',en:'Catalog',icon:'m3 7 9-4 9 4-9 4zm0 0v10l9 4 9-4V7m-9 4v10M7 5l10 4'},
 {key:'stock',ar:'المخزون',en:'Inventory',icon:'M3 21V9l9-6 9 6v12H3zm4 0v-9h10v9m-10-5h10'},
 {key:'cycle',ar:'الجرد الدوري',en:'Cycle counts',icon:'M4 5h16v14H4zm4 4h8m-8 4h8m-8 4h5'},
 {key:'buy',ar:'المشتريات',en:'Purchasing',icon:'M4 4h2l2 11h10l2-8H7m3 12h.01M17 19h.01'},
 {key:'sell',ar:'البيع والتحصيل',en:'Sales & collections',icon:'M5 3h14v18l-4-2-3 2-3-2-4 2V3zm3 5h8m-8 4h8'},
 {key:'opening',ar:'نقل الأرصدة',en:'Opening balances',icon:'M13 5h7v14H4V5h3m5 0v10m-3-3 3 3 3-3'},
 {key:'finance',ar:'المطابقة ومدفوعات الموردين',en:'Reconciliation & payouts',icon:'M4 6h16v12H4zM4 10h16m-12 4h4'},
 {key:'deliveries',ar:'طلبات التسليم',en:'Delivery orders',icon:'M3 5h13v11H3zM16 8h3l2 3v5h-5M8 18h.01m10 0h.01'},
 {key:'settings',ar:'الفروع والإعدادات',en:'Branches & settings',icon:'M3 21h18m-16 0V6l8-3 5 3v15M8 9h2m4 0h2m-8 4h2m4 0h2m-5 8v-4h3v4'}
 ];
 readonly tenant=computed(()=>this.auth()?.activeTenant);
 readonly branch=computed(()=>this.branches().find(b=>b.id===this.branchId()));
 visibleNav(){return this.nav.filter(n=>n.key==='opening'?this.owned():n.key==='finance'?this.manages():n.key==='deliveries'?this.sells():n.key==='cycle'?this.stocks():true);}
 readonly navItem=computed(()=>this.nav.find(n=>n.key===this.view())!);
 readonly owned=computed(()=>this.tenant()?.role==='ROLE_OWNER');
 readonly manages=computed(()=>['ROLE_OWNER','ROLE_BRANCH_MANAGER'].includes(this.tenant()?.role??''));
 readonly stocks=computed(()=>['ROLE_OWNER','ROLE_BRANCH_MANAGER','ROLE_INVENTORY_CLERK'].includes(this.tenant()?.role??''));
 readonly sells=computed(()=>['ROLE_OWNER','ROLE_BRANCH_MANAGER','ROLE_CASHIER'].includes(this.tenant()?.role??''));
 readonly dueSales=computed(()=>this.sales().filter(s=>Number(s.dueAmount)>0));
 readonly openBuys=computed(()=>this.purchases().filter(p=>['OPEN','PARTIAL'].includes(p.status)));
 readonly lowStock=computed(()=>this.balances().filter(b=>b.lowStock));
 readonly todays = computed(()=>{
  const key=(date:Date)=>new Intl.DateTimeFormat('en-CA',{timeZone:'Africa/Cairo',year:'numeric',month:'2-digit',day:'2-digit'}).format(date);
  const today=key(new Date());
  return this.sales().filter(x=>key(new Date(x.createdAt))===today);
 });
 readonly filteredBuy=computed(()=>this.match(this.purchases(),p=>[p.orderNumber,p.supplierName,p.status]));
 readonly filteredSell=computed(()=>this.match(this.sales(),s=>[s.documentNumber,s.customerName]));
 readonly filteredStock=computed(()=>this.match(this.balances(),b=>[b.sku,b.productNameAr]));
 readonly filteredMovement=computed(()=>this.match(this.movements(),b=>[b.sku,b.productNameAr,b.movementType]));
 readonly alerts=computed<Card[]>(()=>[
 {ar:'توريد لم يكتمل',en:'Open purchase orders',descAr:'راجع الكميات اللي لسه عند المورد.',descEn:'Check quantities still due from suppliers.',key:'buy',count:this.openBuys().length,tone:'warn'},
 {ar:'مبالغ لسه مستحقة',en:'Sales with balances',descAr:'راجع آخر مستندات البيع المفتوحة.',descEn:'Review the latest unsettled sales.',key:'sell',count:this.dueSales().length,tone:'mint'},
 {ar:'أصناف قربت تخلص',en:'Low-stock products',descAr:'راجع رصيد الفرع قبل تجهيز الطلبات.',descEn:'Check branch stock before fulfilling orders.',key:'stock',count:this.lowStock().length,tone:'slate'}
 ]);
 constructor(){this.syncLanguage();}
 private syncLanguage(){document.documentElement.lang=this.language(); document.documentElement.dir=this.ar?'rtl':'ltr'; document.title=this.t('دفقورا | نظام إدارة الأعمال','Dafqora | Operations ERP');}
 toggleLanguage(){this.language.set(this.ar?'en':'ar'); try{localStorage.setItem('dafqora.language',this.language());}catch{} this.syncLanguage();}
 party(n?:{nameAr?:string; nameEn?:string}|null){return (this.ar?n?.nameAr??n?.nameEn:n?.nameEn??n?.nameAr)||'—';}
 business(){const t=this.tenant();return t?this.party({nameAr:t.businessNameAr,nameEn:t.businessNameEn}):'Dafqora';}
 unit(v:string){return (this.ar?unitAr:unitEn)[v]??v;}
 qty(v:Money){return new Intl.NumberFormat(this.ar?'ar-EG':'en-EG',{maximumFractionDigits:4}).format(Number(v));}
 money(v:Money){return new Intl.NumberFormat(this.ar?'ar-EG':'en-EG',{style:'currency',currency:this.tenant()?.currency||'EGP',maximumFractionDigits:2}).format(Number(v));}
 shortDate(v:string){return new Intl.DateTimeFormat(this.ar?'ar-EG':'en-GB',{timeZone:'Africa/Cairo',month:'short',day:'numeric'}).format(new Date(v));}
 today(){return new Intl.DateTimeFormat(this.ar?'ar-EG':'en-GB',{timeZone:'Africa/Cairo',weekday:'long',day:'numeric',month:'long',year:'numeric'}).format(new Date());}
 role(){const m:Record<string,[string,string]>={ROLE_OWNER:['صاحب المنشأة','Owner'],ROLE_BRANCH_MANAGER:['مدير فرع','Branch manager'],ROLE_CASHIER:['مبيعات وكاشير','Cashier'],ROLE_INVENTORY_CLERK:['مسؤول مخزون','Inventory clerk']}; const v=m[this.tenant()?.role??''];return v?this.t(...v):'';}
 status(v:string){const m:Record<string,[string,string]>={OPEN:['مفتوح','Open'],PARTIAL:['استلام جزئي','Partial receipt'],RECEIVED:['تم الاستلام','Received'],RECEIPT:['استلام','Receipt'],ISSUE:['صرف','Issue'],ADJUSTMENT:['تسوية','Adjustment'],TRANSFER_IN:['تحويل وارد','Transfer in'],TRANSFER_OUT:['تحويل صادر','Transfer out'],PURCHASE_RECEIPT:['استلام مشتريات','Purchase receipt'],SALE_ISSUE:['صرف مبيعات','Sale issue'],SALE_RETURN:['مرتجع بيع','Sale return']};return m[v]?this.t(...m[v]):v.replaceAll('_',' ');}
 private match<T>(a:T[],get:(v:T)=>string[]){const s=this.filter().trim().toLowerCase();return !s?a:a.filter(x=>get(x).some(v=>v?.toLowerCase().includes(s)));}
 explain(e:unknown){
  if(e instanceof ApiFailure){
    if(e.status===0)return this.t('الاتصال بالخادم غير متاح. راجع الاتصال ثم جرّب مرة أخرى.','Could not reach the server. Check your connection and retry.');
    if(e.status===401||e.status===403)return this.t('الدخول غير صالح أو صلاحيتك لا تسمح بالإجراء.','Sign-in failed, expired, or this action is not permitted.');
    if(e.status>=500)return this.t('الخادم لم يكمل الطلب. جرّب مرة أخرى أو تواصل مع مسؤول النظام.','The server could not complete the request. Retry or contact your administrator.');
    if(this.ar && e.fault.message)return e.fault.message;
    return this.t('لم يتم حفظ الطلب. راجع القيم المطلوبة وعدم تكرار الرقم.','The request was not saved. Check required values and duplicate references.')+(e.fault.code?' ('+e.fault.code+')':'');
  }
  return this.t('تعذر إكمال العملية. حاول مرة أخرى.','Could not complete the operation. Try again.');
 }
 setAuthMode(next:Mode){this.mode.set(next);this.error.set('');this.primary.password='';this.reveal.set(false);}
 async submitAuth(){
  if(this.busy())return;this.busy.set(true);this.error.set('');
  try{
    if(this.mode()==='tenant'){const a=await this.api.call<Auth>('/tenants',{businessNameAr:this.primary.businessNameAr,businessNameEn:this.primary.businessNameEn||null,mainBranchNameAr:this.primary.mainBranchNameAr||null});this.acceptAuth(a);}
    else if(this.mode()==='register'){const a=await this.api.call<Auth>('/auth/register',{fullName:this.primary.fullName,email:this.primary.email,password:this.primary.password});this.acceptAuth(a);}
    else {const a=await this.api.call<Auth>('/auth/login',{identifier:this.primary.identifier,password:this.primary.password});this.acceptAuth(a);}
    this.primary.password='';
  }catch(e){this.error.set(this.explain(e))}finally{this.busy.set(false)}
 }
 private clearData(){++this.generation; ++this.listGeneration; this.products.set([]);this.balances.set([]);this.movements.set([]);this.purchases.set([]);this.sales.set([]);this.suppliers.set([]);this.customers.set([]);this.categories.set([]);this.failed.set(new Set());this.preview.set(null);this.productTotal.set(0);this.stockTotal.set(0);this.selectedPurchase.set(null);this.selectedSale.set(null);this.editor=null;this.formError.set('');this.notice.set('');}
 private acceptAuth(a:Auth){
  this.clearData(); this.api.setSession(a); this.auth.set(a); this.branches.set(a.accessibleBranches??[]);
  this.branchId.set(this.branches().find(b=>b.active&&b.id===a.activeTenant?.defaultBranchId)?.id??this.branches().find(b=>b.active)?.id??'');
  if(a.activeTenant){this.mode.set('app');this.navigate('home');void this.loadBranches();}
  else this.mode.set(a.tenants?.length?'pick':'tenant');
 }
 async pick(id:string){if(this.busy())return;this.busy.set(true);this.error.set('');try{this.acceptAuth(await this.api.call<Auth>('/auth/select-tenant',{tenantId:id}));}catch(e){this.error.set(this.explain(e));}finally{this.busy.set(false);}}
 async leave(){if(this.busy())return;const s=this.api.current();this.busy.set(true);let warning='';try{if(s)await this.api.call('/auth/logout',{refreshToken:s.refreshToken??null});}catch{warning=this.t('أُغلقت الجلسة على جهازك؛ لم نتمكن من تأكيد إنهائها على الخادم.','Signed out on this device; server revocation could not be confirmed.');}finally{this.clearData();this.api.setSession(undefined);this.auth.set(undefined);this.branchId.set('');this.branches.set([]);this.setAuthMode('login');this.error.set(warning);this.busy.set(false);}}

 exportFrom=new Intl.DateTimeFormat('sv-SE',{timeZone:'Africa/Cairo',year:'numeric',month:'2-digit',day:'2-digit'}).format(new Date(Date.now()-30*86400e3));
 async exportOperations(){
  if(this.busy()||!this.owned()||!this.branchId()||!this.exportFrom)return;
  this.error.set('');this.notice.set('');this.busy.set(true);
  try{
   const data=await this.api.call<object>('/exports/operations?'+new URLSearchParams({branchId:this.branchId(),from:this.exportFrom}));
   const blob=new Blob([JSON.stringify(data,null,2)],{type:'application/json;charset=utf-8'});
   const url=URL.createObjectURL(blob), a=document.createElement('a');a.href=url;a.download='dafqora-'+(this.branch()?.code||'branch').replace(/[^a-z0-9_-]/gi,'-')+'-'+this.exportFrom+'.json';a.click();setTimeout(()=>URL.revokeObjectURL(url),1000);
   this.notice.set(this.t('اتجهّز ملف بيانات الفرع للتنزيل.','Branch extract prepared for download.'));
  }catch(e){this.error.set(this.explain(e));}finally{this.busy.set(false);}
 }
 async loadBranches(){const g=this.generation;try{const b=await this.api.call<Branch[]>('/branches'); if(g===this.generation)this.branches.set(b);}catch{/* authenticated branch list from login remains */}}
 setBranch(id:string){if(id===this.branchId()||this.busy())return;this.clearData();this.branchId.set(id);this.filter.set('');this.page.set(0);this.stockPage.set(0);void this.load();}
 navigate(v:View){this.view.set(v);this.menu.set(false);this.filter.set('');this.page.set(0);this.stockPage.set(0);this.closeEditor(false);this.selectedSale.set(null);this.selectedPurchase.set(null);this.error.set('');this.preview.set(null);this.previewIssue.set('');void this.load();window.scrollTo(0,0);}
 setFilter(text:string){this.filter.set(text);if(this.view()==='catalog'){this.page.set(0);void this.loadCatalog();}}
 changePage(by:number){const p=this.page()+by;if(p<0||p*20>=this.productTotal())return;this.page.set(p);void this.loadCatalog();}
 changeStockPage(by:number){const p=this.stockPage()+by;if(p<0||p*20>=this.stockTotal())return;this.stockPage.set(p);void this.load();}
 private async loadCatalog(query=this.filter()){const n=++this.listGeneration, g=this.generation;try{const p=await this.api.call<Page<Product>>('/products?'+new URLSearchParams({page:String(this.page()),size:'20',query})); if(n===this.listGeneration&&g===this.generation){this.products.set(p.items);this.productTotal.set(p.totalElements);}}catch(e){if(n===this.listGeneration&&g===this.generation)this.error.set(this.explain(e));}}
 async load(){
  if(this.mode()!=='app')return;
  const g=++this.generation,b=this.branchId(),v=this.view();this.loading.set(true);this.error.set('');this.failed.set(new Set());
  const misses=new Set<string>(); const q='?branchId='+encodeURIComponent(b);
  const task=<T,>(id:string,path:string,apply:(d:T)=>void)=>this.api.call<T>(path).then(d=>{if(g===this.generation)apply(d);}).catch(()=>{misses.add(id);});
  const ts:Promise<unknown>[]=[];
  if(v==='catalog') ts.push(this.loadCatalog(),task<Party[]>('categories','/categories',d=>this.categories.set(d)));
  if(v==='settings') ts.push(task<Branch[]>('branches','/branches',d=>this.branches.set(d)));
  if(b&&(v==='home'||v==='stock'))ts.push(task<Balance[]>('stock','/inventory/balances'+q,d=>this.balances.set(d)));
  if(b&&v==='stock'&&this.stockTab()==='movements')ts.push(task<Page<Movement>>('stock','/inventory/movements'+q+'&page='+this.stockPage()+'&size=20',d=>{this.movements.set(d.items);this.stockTotal.set(d.totalElements);}));
  if(b&&(v==='home'||v==='buy'))ts.push(task<Purchase[]>('buy','/purchases'+q,d=>this.purchases.set(d)));
  if(b&&v==='buy')ts.push(task<Party[]>('suppliers','/suppliers',d=>this.suppliers.set(d)));
  if(b&&(v==='home'||v==='sell'))ts.push(task<Sale[]>('sell','/sales'+q,d=>this.sales.set(d)));
  if(b&&v==='sell')ts.push(task<Party[]>('customers','/sales/customers',d=>this.customers.set(d)));
  if(v==='home')ts.push(task<Page<Product>>('catalog','/products?size=1',d=>this.productTotal.set(d.totalElements)));
  await Promise.all(ts); if(g!==this.generation)return;this.failed.set(misses);this.loading.set(false);
 }
 selectStockTab(v:'balances'|'movements'){this.stockTab.set(v);this.filter.set('');this.stockPage.set(0);void this.load();}
 async showPurchase(p:Purchase){
   const g=this.generation; this.selectedPurchase.set(p);
   try{const d=await this.api.call<Purchase>('/purchases/'+encodeURIComponent(p.id)+'?branchId='+encodeURIComponent(this.branchId()));if(g===this.generation&&this.selectedPurchase()?.id===p.id)this.selectedPurchase.set(d);}
   catch(e){if(g===this.generation)this.error.set(this.explain(e));}
 }
 async showSale(s:Sale){
   const g=this.generation;this.selectedSale.set(s);
   try{const d=await this.api.call<Sale>('/sales/'+encodeURIComponent(s.id));if(g===this.generation&&this.selectedSale()?.id===s.id)this.selectedSale.set(d);}
   catch(e){if(g===this.generation)this.error.set(this.explain(e));}
 }
 openEditor(mode:EditorId,product?:Product){
  if(this.busy())return;this.editor=mode;this.operationKey=globalThis.crypto?.randomUUID?.()??String(Date.now())+'-'+Math.random().toString(36).slice(2);this.attemptBody='';this.formError.set('');this.notice.set('');this.editProductId=product?.id??'';this.editAllowDecimal=product?.allowDecimalQty;this.editOriginalUnit=product?.unitOfMeasure;
  this.values={nameAr:product?.nameAr??'',nameEn:product?.nameEn??'',sku:product?.sku??'',barcode:product?.barcode??'',unitOfMeasure:product?.unitOfMeasure??'PIECE',defaultCostPrice:String(product?.defaultCostPrice??''),sellingPrice:String(product?.sellingPrice??''),minStockThreshold:String(product?.minStockThreshold??'0'),taxRate:String(product?.taxRate??'0'),taxInclusive:product?.taxInclusive??false,categoryId:product?.categoryId??'',method:'CASH'};
  this.lines=['purchase','sale'].includes(mode)?[blankLine()]:[];
  if(mode==='receive')this.lines=(this.selectedPurchase()?.lines??[]).filter(l=>Number(l.quantity)>Number(l.receivedQuantity)).map(l=>({...blankLine(),quantity:'',lineId:l.id,label:l.productName,max:Number(l.quantity)-Number(l.receivedQuantity)}));
  if(mode==='return')this.lines=(this.selectedSale()?.items??[]).filter(l=>Number(l.quantity)>Number(l.returnedQuantity)).map(l=>({...blankLine(),quantity:'',lineId:l.id,label:l.productName,max:Number(l.quantity)-Number(l.returnedQuantity)}));
  if(['stockIn','stockOut','adjust','transfer','purchase','sale'].includes(mode))void this.loadPicker();
  requestAnimationFrame(()=>document.getElementById('editor-title')?.focus());
 }
 closeEditor(focus=true){this.editor=null;this.formError.set('');if(focus)requestAnimationFrame(()=>document.getElementById('workspace-start')?.focus());}
 readonly picker=signal<Product[]>([]); readonly pickerInfo=signal('');
 async loadPicker(query=''){
  const g=this.generation;try{const d=await this.api.call<Page<Product>>('/products?activeOnly=true&size=100&query='+encodeURIComponent(query)); if(g===this.generation){this.picker.set(d.items);this.pickerInfo.set(d.totalElements>d.items.length?this.t('نتائج أكثر: ابحث باسم أو كود الصنف.','More results: search by product name or SKU.'):'');}}
  catch(e){if(g===this.generation)this.pickerInfo.set(this.explain(e));}
 }
 setLineProduct(line:Line,id:string){line.productId=id;const p=this.picker().find(x=>x.id===id);if(p){line.unitPrice=String(p.sellingPrice);line.unitCost=String(p.defaultCostPrice);line.taxRate=String(p.taxRate??0);}}
 addLine(){this.lines=[...this.lines,blankLine()];}
 removeLine(i:number){this.lines=this.lines.filter((_,n)=>i!==n);}
 MathMaxPage(total:number){return Math.max(1,Math.ceil(total/20));}
 positive(v:Money){return Number(v)>0;}
 returnable(s:Sale){return s.items?.some(i=>Number(i.quantity)>Number(i.returnedQuantity));}
 trapFocus(event:Event){if(!(event instanceof KeyboardEvent)||event.key!=='Tab')return;const e=event;
  const arr=Array.from((e.currentTarget as HTMLElement).querySelectorAll<HTMLElement>('button:not(:disabled),input:not([type=hidden]):not(:disabled),select:not(:disabled),textarea:not(:disabled),a[href]'));
  if(!arr.length)return; const head=arr[0],tail=arr[arr.length-1];
  if(e.shiftKey&&(document.activeElement===head||document.activeElement?.id==='editor-title')){e.preventDefault();tail.focus();}
  else if(!e.shiftKey&&document.activeElement===tail){e.preventDefault();head.focus();}
 }
 editorTitle(){
  const map:Record<EditorId,[string,string]>={product:this.editProductId?['تعديل صنف','Edit product']:['إضافة صنف','New product'],branch:['إضافة فرع','New branch'],category:['إضافة تصنيف','New category'],supplier:['إضافة مورد','New supplier'],customer:['إضافة عميل','New customer'],stockIn:['استلام يدوي','Manual receipt'],stockOut:['صرف يدوي','Manual issue'],adjust:['تسوية الجرد','Stock adjustment'],transfer:['تحويل مخزون','Stock transfer'],purchase:['أمر شراء جديد','New purchase order'],receive:['استلام أمر شراء','Receive purchase order'],sale:['تسجيل بيع وتسليم','Post sale and delivery'],payment:['تسجيل تحصيل','Record payment'],return:['تسجيل مرتجع بيع','Record sales return']};
  return this.editor?this.t(...map[this.editor]):'';
 }
 fields():Field[]{
  const F=(key:string,ar:string,en:string,extra:Partial<Field>={}):Field=>({key,ar,en,...extra});
  const names=[F('nameAr','الاسم بالعربية','Arabic name',{required:true,max:255}),F('nameEn','الاسم بالإنجليزية','English name',{max:255})];
  const note=F('notes','ملاحظات','Notes',{max:500});
  const val=(key:string,ar:string,en:string,min=0,required=true)=>F(key,ar,en,{type:'number',required,min,step:'0.0001'});
  const opt=(ps:Party[])=>ps.filter(p=>p.active!==false).map(p=>({value:p.id,label:this.party(p)}));
  const prod=F('productId','الصنف','Product',{type:'select',required:true,opts:this.picker().map(p=>({value:p.id,label:p.sku+' · '+this.party(p)}))});
  if(this.editor==='product')return [F('sku','كود الصنف','SKU',{required:true,max:64}),F('barcode','الباركود','Barcode',{max:64}),...names,F('categoryId','التصنيف','Category',{type:'select',opts:opt(this.categories())}),F('unitOfMeasure','وحدة القياس','Unit',{type:'select',required:true,opts:literals.map(v=>({value:v,label:this.unit(v)}))}),val('defaultCostPrice','التكلفة الافتراضية','Default unit cost'),val('sellingPrice','سعر البيع','Selling price'),val('minStockThreshold','حد التنبيه','Low stock threshold'),{...val('taxRate','نسبة الضريبة (%)','Tax rate (%)'),max:100,step:'0.01'},F('taxInclusive','السعر شامل الضريبة','Price includes tax',{type:'check'})];
  if(this.editor==='branch')return [F('code','كود الفرع','Branch code',{required:true,max:30}),...names,F('city','المدينة','City',{max:100}),F('phone','الهاتف','Phone',{type:'tel',max:30})];
  if(this.editor==='category')return names;
  if(this.editor==='supplier'||this.editor==='customer')return [...names,F('phone','الهاتف','Phone',{type:'tel',max:30}),...(this.editor==='supplier'?[F('email','البريد الإلكتروني','Email',{type:'email',max:255}),F('address','العنوان','Address',{max:500})]:[])];
  if(this.editor==='stockIn')return [prod,val('quantity','الكمية','Quantity',0.0001),val('unitCost','تكلفة الوحدة','Unit cost'),note];
  if(this.editor==='stockOut')return [prod,val('quantity','الكمية','Quantity',0.0001),F('spoilage','تسجيل كتالف','Record as spoilage',{type:'check'}),note];
  if(this.editor==='adjust')return [prod,val('countedQuantity','الكمية الفعلية','Counted quantity'),val('unitCostIfIncrease','تكلفة الوحدة عند الزيادة','Unit cost if stock increases',0,false),{...note,required:true}];
  if(this.editor==='transfer')return [prod,F('toBranchId','الفرع المستلم','Destination branch',{type:'select',required:true,opts:this.branches().filter(b=>b.active&&b.id!==this.branchId()).map(b=>({value:b.id,label:this.party(b)}))}),val('quantity','الكمية','Quantity',0.0001),note];
  if(this.editor==='purchase')return [F('supplierId','المورد','Supplier',{type:'select',required:true,opts:opt(this.suppliers())}),F('orderNumber','رقم أمر الشراء','Purchase order number',{required:true,max:64}),note];
  if(this.editor==='receive')return [F('invoiceNumber','رقم فاتورة المورد','Supplier invoice number',{required:true,max:64}),note];
  if(this.editor==='sale')return [F('customerId','العميل','Customer',{type:'select',required:true,opts:opt(this.customers())}),note];
  if(this.editor==='payment')return [{...val('amount','المبلغ','Amount',0.01),step:'0.01'},F('method','طريقة الدفع','Payment method',{required:true,type:'select',opts:[{value:'CASH',label:this.t('نقدي','Cash')},{value:'CARD',label:this.t('بطاقة','Card')},{value:'BANK_TRANSFER',label:this.t('تحويل بنكي','Bank transfer')},{value:'INSTAPAY',label:'InstaPay'},{value:'WALLET',label:this.t('محفظة إلكترونية','Mobile wallet')}]}),F('referenceNote','مرجع الدفع أو ملاحظة','Payment reference or note',{max:255})];
  if(this.editor==='return')return [F('reason','سبب المرتجع','Reason',{required:true,max:255})];
  return [];
 }
 async saveEditor(){
  if(!this.editor||this.busy())return;
  const id=this.editor, branchId=this.branchId(), p=this.selectedPurchase()?.id, s=this.selectedSale()?.id;let path='',method='POST';
  let data:Record<string,unknown>={};
  for(const f of this.fields()){
    const raw=this.values[f.key];
    if(f.type==='number'&&raw!=null&&String(raw).trim()!==''){
      const value=String(raw).trim(),n=Number(value),places=f.step==='0.01'?2:4;
      if(!new RegExp('^\\d{1,10}(\\.\\d{1,'+places+'})?$').test(value)||n<(f.min??0)||(f.max!==undefined&&n>f.max)){this.formError.set(this.t('قيمة غير صالحة في: ','Check the value entered for: ')+this.t(f.ar,f.en));return;}
    }
    if(f.required&&(raw===undefined||String(raw).trim()==='')){this.formError.set(this.t('اكمل الحقول المطلوبة.','Complete the required fields.'));return;}
    data[f.key]=f.type==='check'?!!raw:typeof raw==='string'&&raw.trim()!==''?raw.trim():null;
  }
  // Spring deserializes number strings as BigDecimal; do not round-tripping through JS Number before posting.
  switch(id){
   case 'product': path='/products'+(this.editProductId?'/'+this.editProductId:'');method=this.editProductId?'PUT':'POST';if(data['unitOfMeasure']===this.editOriginalUnit&&this.editAllowDecimal!==undefined)data['allowDecimalQty']=this.editAllowDecimal;break;
   case 'branch':path='/branches';break;
   case 'category':path='/categories';break;
   case 'supplier':path='/suppliers';break;
   case 'customer':path='/sales/customers';break;
   case 'stockIn':case 'stockOut':case 'adjust':case 'transfer':
   path='/inventory/'+({stockIn:'receipt',stockOut:'issue',adjust:'adjustment',transfer:'transfer'}[id]); data={...data,[id==='transfer'?'fromBranchId':'branchId']:branchId};break;
   case 'purchase':path='/purchases';data={...data,branchId,lines:this.lines.map(({productId,quantity,unitCost,taxRate})=>({productId,quantity,unitCost,taxRate}))};break;
   case 'receive':path='/purchases/'+p+'/receipts';data={...data,branchId,lines:this.lines.filter(l=>String(l.quantity??'').trim()!=='').map(({lineId,quantity})=>({lineId,quantity}))};break;
   case 'sale':path='/sales';data={...data,branchId,items:this.lines.map(({productId,quantity,unitPrice})=>({productId,quantity,unitPrice}))};break;
   case 'payment':path='/sales/'+s+'/payments';break;
   case 'return':path='/sales/'+s+'/returns';data={...data,items:this.lines.filter(l=>String(l.quantity??'').trim()!=='').map(({lineId,quantity})=>({lineId,quantity}))};break;
  }
  const l=(data['items']??data['lines']) as Record<string,string>[]|undefined;
  if(l&&l.some(x=>{const q=x['quantity']; const row=this.lines.find(y=>y.lineId===x['lineId']);return !/^\d{1,10}(\.\d{1,4})?$/.test(q)||(row?.max!==undefined&&Number(q)>row.max)||['unitPrice','unitCost','taxRate'].some(k=>k in x&&!/^\d{1,10}(\.\d{1,4})?$/.test(x[k]));})){
   this.formError.set(this.t('راجع الكميات والتكلفة والسعر. لا تتجاوز الكمية المتاحة.','Check quantities, costs, and prices. Do not exceed the available quantity.'));return;
  }
  if(l && (!l.length||l.some(x=>!(x['lineId']||x['productId'])||Number(x['quantity'])<=0||('unitCost' in x&&x['unitCost']==='')||('unitPrice' in x&&x['unitPrice']==='')))){this.formError.set(this.t('أضف بندًا صالحًا واحدًا على الأقل وأكمل الكمية والسعر.','Add at least one valid line and complete its quantity and price.'));return;}
  const serialized=JSON.stringify(data);if(this.attemptBody&&this.attemptBody!==serialized)this.operationKey=globalThis.crypto?.randomUUID?.()??String(Date.now())+'-'+Math.random().toString(36).slice(2);this.attemptBody=serialized;
  this.formError.set('');this.busy.set(true);
  try{
   await this.api.call(path,data,method,this.operationKey);
   this.closeEditor();this.notice.set(this.t('تم الحفظ.','Changes saved.'));
   await this.load();
   if(p&&this.view()==='buy'){const x=this.purchases().find(r=>r.id===p);if(x)void this.showPurchase(x);}
   if(s&&this.view()==='sell'){const x=this.sales().find(r=>r.id===s);if(x)void this.showSale(x);}
   if(id==='branch')await this.loadBranches();
  }catch(e){this.formError.set(this.explain(e));}finally{this.busy.set(false);}
 }
 async prepareCsv(ev:Event){
  const n=ev.target as HTMLInputElement,f=n.files?.[0];if(!f)return;
  const g=this.generation;
  this.preview.set(null);this.previewIssue.set('');
  try{if(f.size>1_000_000)throw new Error('TOO_LARGE');const rows=previewCsv(await f.text(),new Set(this.products().map(p=>p.sku.toUpperCase())));if(g===this.generation)this.preview.set(rows);}
  catch{if(g===this.generation)this.previewIssue.set(this.t('اقرأ ملف CSV صالح حتى ٥٠٠ صف، باستخدام أعمدة القالب.','Use a valid CSV with the sample columns and no more than 500 rows.'));}
  n.value='';
 }
 issueText(key:string){const map:Record<string,[string,string]>={SKU_REQUIRED:['كود الصنف مطلوب أو طويل','SKU is missing or too long'],NAME_REQUIRED:['الاسم العربي مطلوب أو طويل','Arabic name is missing or too long'],DUPLICATE:['كود صنف مكرر','Duplicate SKU'],INVALID_COST:['التكلفة غير صالحة','Invalid cost'],INVALID_PRICE:['السعر غير صالح','Invalid price'],INVALID_UNIT:['الوحدة غير معروفة','Unknown unit']};return map[key]?this.t(...map[key]):key;}
 canImport(){const p=this.preview();return !!p?.length&&!p.some(x=>x.issues.length);}
 async commitImport(){
  const rows=this.preview();if(this.busy()||!rows?.length||rows.some(x=>x.issues.length))return;
  this.busy.set(true);this.previewIssue.set('');
  try{
   const r=await this.api.call<{createdCount:number}>('/products/bulk',{rows:rows.map(x=>({sku:x.sku,nameAr:x.nameAr,defaultCostPrice:x.cost,sellingPrice:x.price,unitOfMeasure:x.unit}))});
   this.preview.set(null);this.notice.set(this.t('تم استيراد الأصناف: ','Catalog rows imported: ')+this.qty(r.createdCount));this.page.set(0);this.filter.set('');await this.load();
  }catch(e){this.previewIssue.set(this.explain(e));}finally{this.busy.set(false);}
 }
 downloadSample(){const a=document.createElement('a');a.href=URL.createObjectURL(new Blob(['\uFEFFsku,nameAr,defaultCostPrice,sellingPrice,unitOfMeasure\nSKU-100,عبوة ورقية,10.0000,12.5000,PIECE\n'],{type:'text/csv;charset=utf-8'}));a.download='dafqora-catalog-template.csv';a.click();const url=a.href;setTimeout(()=>URL.revokeObjectURL(url),250);}
 @HostListener('document:keydown.escape') escape(){if(this.editor&&!this.busy())this.closeEditor();else this.menu.set(false);}
 toggleMenu(){if(this.mobileQuery.matches)this.menu.update(v=>!v);}
}
