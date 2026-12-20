import {Component,input,signal,OnChanges,SimpleChanges} from '@angular/core';
import {FormsModule} from '@angular/forms';
import {Api,ApiFailure,Money,Page,Party,Product} from './api';
import {parseOpeningCsv} from './opening-file.mjs';
type Kind='stock'|'receivables'|'payables';
type Row={line:number;sku:string;party:string;reference:string;dueDate:string;quantity:string;unitCost:string;amount:string;issues:string[]};
type Source={'stock':Row[];'receivables':Row[];'payables':Row[]};
type Closing={expectedCash:Money;expectedNonCash:Money;reportedCash:Money|null;reportedNonCash:Money|null;cashDifference:Money|null;nonCashDifference:Money|null;status:string;reviewReason?:string};
type Payment={id:string;amount:Money;method:string;createdAt?:string;referenceNote?:string;reversesPaymentId?:string;reversed?:boolean};
type OpeningDebt={id:string;partyId:string;reference:string;dueDate?:string;amount:Money;paidAmount:Money;outstanding:Money};
type OpeningDetails={summary:Preview|null;receivables:OpeningDebt[];payables:OpeningDebt[]};
type Payables={dueAmount:Money;entries:Payment[]};
type StatementDoc={source:'OPENING'|'SALE';id:string;reference:string;created_at:string;due_date:string|null;amount:Money;paid_amount:Money;due_amount:Money};
type Statement={branchName:string;customerName:string;generatedAt:string;amountDue:Money;documents:StatementDoc[]};
type Preview={inventoryCount?:number;receivablesCount?:number;payablesCount?:number;inventoryValue?:Money;receivablesTotal?:Money;payablesTotal?:Money;errors?:unknown[];valid?:boolean;canApply?:boolean};
const empty=():Source=>({stock:[],receivables:[],payables:[]});
const date=()=>new Intl.DateTimeFormat('sv-SE',{timeZone:'Africa/Cairo',year:'numeric',month:'2-digit',day:'2-digit'}).format(new Date());
@Component({selector:'app-wholesale-tools',standalone:true,imports:[FormsModule],templateUrl:'./wholesale-tools.html'})
export class WholesaleTools implements OnChanges{
 api=input.required<Api>(); branchId=input.required<string>(); language=input.required<'ar'|'en'>(); mode=input.required<'opening'|'finance'>(); currency=input('EGP');
 roles=input(false); // true only for a company owner
 fDate=date(); actualCash=''; actualNonCash=''; reason=''; supplier=''; payAmount=''; payMethod='BANK_TRANSFER'; payNote=''; reversalId=''; reversalReason='';
 readonly types:Kind[]=['stock','receivables','payables']; readonly lists=signal<Source>(empty());
 readonly busy=signal(false); readonly fault=signal(''); readonly notice=signal('');
 readonly openingDetails=signal<OpeningDetails|null>(null); readonly openingCustomers=signal<Party[]>([]); openingDebt=''; openingAmount=''; openingMethod='BANK_TRANSFER'; openingRef='';
 readonly preview=signal<Preview|null>(null); readonly checked=signal(false);
 readonly report=signal<Closing|null>(null); readonly suppliers=signal<Party[]>([]); readonly payments=signal<Payment[]>([]); readonly supplierDue=signal<Money|null>(null);
 customersForStatement=signal<Party[]>([]); statement=signal<Statement|null>(null); statementCustomer=''; statementPrint=signal(false);
 private batch:unknown=null; private keys=new Map<string,string>(); private generation=0;
 t(a:string,b:string){return this.language()==='ar'?a:b;}
 label(k:Kind){return k==='stock'?this.t('رصيد المخزون','Opening stock'):k==='receivables'?this.t('مستحقات العملاء','Customer receivables'):this.t('مستحقات الموردين','Supplier payables');}
 money(n:Money|null|undefined){return n===null||n===undefined?'—':new Intl.NumberFormat(this.t('ar-EG','en-EG'),{style:'currency',currency:this.currency()}).format(Number(n));}
 ngOnChanges(changes:SimpleChanges){if(!changes['api']&&!changes['branchId']&&!changes['mode']&&!changes['roles'])return;++this.generation;this.openingDetails.set(null);this.openingCustomers.set([]);this.customersForStatement.set([]);this.statement.set(null);this.statementCustomer='';this.openingDebt='';this.openingAmount='';this.openingRef='';this.busy.set(false);this.fault.set('');this.notice.set('');this.lists.set(empty());this.invalidate();this.report.set(null);this.payments.set([]);this.supplierDue.set(null);this.suppliers.set([]);this.supplier='';this.actualCash='';this.actualNonCash='';this.reason='';this.reversalId='';this.reversalReason='';this.payAmount='';this.payNote='';this.keys.clear();}
 invalidate(){this.batch=null;this.preview.set(null);this.checked.set(false);}
 async file(e:Event,k:Kind){
  let input=e.target as HTMLInputElement;const file=input.files?.[0];input.value='';if(!file||this.busy())return;const g=this.generation;
  this.fault.set('');this.notice.set('');this.invalidate();this.lists.update(a=>({...a,[k]:[]}));
  try{if(file.size>2800000)throw Error('LIMIT'); const raw=await file.text();if(g===this.generation)this.lists.update(a=>({...a,[k]:parseOpeningCsv(raw,k) as Row[]}));}
  catch {if(g===this.generation)this.fault.set(this.t('الملف غير صالح. استخدم نموذج CSV واحفظه بترميز UTF-8.','Invalid file. Use the UTF-8 CSV template.'))}
 }
 download(k:Kind){
  const sample=k==='stock'?'sku,quantity,unitCost\r\nSKU-001,5,25.00\r\n':'party,amount,reference,dueDate\r\nExample Name,100.00,OPEN-001,2027-01-01\r\n';
  const url=URL.createObjectURL(new Blob(['\uFEFF'+sample],{type:'text/csv;charset=utf-8'}));
  const link=document.createElement('a'); link.href=url;link.download='dafqora-opening-'+k+'.csv';link.click();setTimeout(()=>URL.revokeObjectURL(url),1000);
 }
 private async operate(work:(active:()=>boolean)=>Promise<void>,reset=true){
  if(this.busy())return;const g=this.generation, active=()=>this.generation===g;this.busy.set(true);this.fault.set('');if(reset)this.notice.set('');
  try {await work(active);} catch(e) {
   if(active())this.fault.set(e instanceof ApiFailure?((this.language()==='ar'&&e.fault.message)||this.t('العملية لم تُحفظ. راجع المدخلات والصلاحيات.','Operation not saved. Check the values and permissions.')+(e.fault.code?' ('+e.fault.code+')':'')):e instanceof Error?e.message:this.t('تعذر إكمال العملية.','Could not finish the operation.'));
  } finally {if(active())this.busy.set(false);}
 }
 private async post<T>(path:string,body:object){
  const key=path+' '+JSON.stringify(body);
  if(!this.keys.has(key)){if(this.keys.size>80)this.keys.delete(this.keys.keys().next().value!);this.keys.set(key,crypto.randomUUID());}
  const id=this.keys.get(key);
  const value=await this.api().call<T>(path,body,'POST',id);
  if(this.keys.get(key)===id)this.keys.delete(key);
  return value;
 }
 private query(){return '?'+new URLSearchParams({branchId:this.branchId(),date:this.fDate});}
 noRows(){return !this.types.some(k=>this.lists()[k].length);}
 badRows(){return this.types.some(k=>this.lists()[k].some(r=>r.issues.length));}
 visibleRows(k:Kind){const rows=this.lists()[k];return rows.filter(r=>r.issues.length).concat(rows.filter(r=>!r.issues.length)).slice(0,60);}
 clear(k:Kind){if(this.busy())return;this.lists.update(a=>({...a,[k]:[]}));this.invalidate();}
 issuesText(items:string[]){return items.map(x=>this.issue(x)).join(this.language()==='ar'?'، ':', ');}
 issue(s:string){const m:Record<string,[string,string]>={COLUMNS:['عدد الأعمدة','Column count'],IDENTITY:['الكود أو الاسم','Code or name'],AMOUNT:['الكمية أو المبلغ','Quantity or amount'],COST:['التكلفة','Cost'],REFERENCE:['المرجع','Reference'],DATE:['التاريخ','Date'],DUPLICATE:['سطر مكرر','Duplicate']};return m[s]?this.t(...m[s]):s;}
 private ref<T extends {id:string}>(matches:T[], key:string){if(matches.length!==1)throw Error(this.t('مش لاقي تطابق واحد للمرجع: ','No single match for: ')+key);return matches[0].id;}
 async reviewOpening(){
  this.invalidate();if(this.badRows()||this.noRows())return; await this.operate(async active=>{
   const data=this.lists();const branchId=this.branchId();let catalog:Product[]=[];
   if(data.stock.length){
    let pages=1;for(let i=0;i<pages;i++){const p=await this.api().call<Page<Product>>('/products?'+new URLSearchParams({page:String(i),size:'100'}));if(!active())return;catalog.push(...p.items);pages=p.totalPages;if(pages>220)throw Error(this.t('الكتالوج أكبر من حد هذه الأداة.','Catalog exceeds this tool’s lookup limit.'));}
   }
   const [customers,suppliers]=await Promise.all([data.receivables.length?this.api().call<Party[]>('/sales/customers'):Promise.resolve([]),data.payables.length?this.api().call<Party[]>('/suppliers'):Promise.resolve([])]);
   if(!active())return;
   const norm=(s:string|undefined)=>s?.trim().normalize('NFC').toLowerCase();
   const party=(r:Row,items:Party[])=>({partyId:this.ref(items.filter(x=>x.active!==false&&[x.id,x.nameAr,x.nameEn].some(n=>norm(n)===norm(r.party))),r.party),amount:r.amount,reference:r.reference,dueDate:r.dueDate||null});
   const payload={branchId,inventory:data.stock.map(r=>({productId:this.ref(catalog.filter(x=>x.active&&norm(x.sku)===norm(r.sku)),r.sku),quantity:r.quantity,unitCost:r.unitCost})),receivables:data.receivables.map(r=>party(r,customers)),payables:data.payables.map(r=>party(r,suppliers))};
   const checked=await this.api().call<Preview>('/opening-balances/preview',payload);
   if(active()){this.batch=payload;this.preview.set(checked);if(checked.valid===false||checked.canApply===false||checked.errors?.length)this.fault.set(this.t('المعاينة رصدت بيانات لازم تتراجع قبل الحفظ.','Preview found issues that must be resolved before saving.'));}
  });
 }
 ready(){const p=this.preview();return !!p&&p.valid!==false&&p.canApply!==false&&!p.errors?.length&&this.checked()&&!!this.batch;}
 async applyOpening(){if(!this.ready())return;const body=this.batch as object;await this.operate(async active=>{await this.post('/opening-balances/apply',body);if(active()){this.lists.set(empty());this.invalidate();this.notice.set(this.t('اتحفظ الرصيد الافتتاحي. راجع المخزون والأرصدة قبل أول حركة.','Opening balances saved. Verify balances before your first movement.'));await this.syncOpening(active);}});}
 private async syncOpening(active:()=>boolean){const [d,p]=await Promise.all([this.api().call<OpeningDetails>('/opening-balances?'+new URLSearchParams({branchId:this.branchId()})),this.api().call<Party[]>('/sales/customers')]);if(active()){this.openingDetails.set(d);this.openingCustomers.set(p);}}
 openingParty(id:string){return this.openingCustomers().find(x=>x.id===id)?.nameAr||id;}
 async loadOpening(){await this.operate(active=>this.syncOpening(active));}
 async collectOpening(){
  if(!this.openingDebt||!this.openingAmount.trim())return;
  await this.operate(async active=>{await this.post('/opening-balances/receivables/'+encodeURIComponent(this.openingDebt)+'/payments',{branchId:this.branchId(),amount:this.openingAmount,method:this.openingMethod,referenceNote:this.openingRef.trim()||null});
   if(active()){this.openingDebt='';this.openingAmount='';this.openingRef='';this.notice.set(this.t('اتسجّل التحصيل على الرصيد السابق.','Collection posted against the opening receivable.'));await this.syncOpening(active);}
  });
 }
 async loadStatementCustomers(){await this.operate(async active=>{const c=await this.api().call<Party[]>('/sales/customers');if(active())this.customersForStatement.set(c);});}
 async loadStatement(){if(!this.statementCustomer)return;this.statement.set(null);await this.operate(async active=>{const r=await this.api().call<Statement>('/exports/customer-statement?'+new URLSearchParams({branchId:this.branchId(),customerId:this.statementCustomer}));if(active())this.statement.set(r);});}
 statementDate(v:string|null){return v?v.slice(0,10):'—';}
 printStatement(){
  if(!this.statement())return;this.statementPrint.set(true);document.body.classList.add('print-statement');
  setTimeout(()=>{try{window.print()}finally{document.body.classList.remove('print-statement');this.statementPrint.set(false);}},30);
 }
 async loadFinance(){this.report.set(null);this.actualCash='';this.actualNonCash='';this.reason='';await this.operate(async active=>{const [r,s]=await Promise.all([this.api().call<Closing>('/finance/reconciliations'+this.query()),this.api().call<Party[]>('/suppliers')]);if(active()){this.report.set(r);this.suppliers.set(s.filter(x=>x.active!==false));}});}
 async count(){await this.operate(async active=>{const r=await this.post<Closing>('/finance/reconciliations',{branchId:this.branchId(),date:this.fDate,actualCash:this.actualCash,actualNonCash:this.actualNonCash,reason:this.reason.trim()||null});if(active()){this.report.set(r);this.notice.set(this.t('العد اتسجّل. راجع الفروقات قبل الاعتماد.','Count recorded. Review discrepancies before approval.'));}});}
 async closeReview(){await this.operate(async active=>{const r=await this.post<Closing>('/finance/reconciliations/reviews',{branchId:this.branchId(),date:this.fDate,reason:this.reason.trim()});if(active()){this.report.set(r);this.notice.set(this.t('اتسجّلت المراجعة.','Review recorded.'));}});}
 private payQuery(){return '?'+new URLSearchParams({branchId:this.branchId(),supplierId:this.supplier});}
 acceptPayments(p:Payables){this.payments.set(p.entries);this.supplierDue.set(p.dueAmount);}
 async loadPayments(){this.payments.set([]);this.supplierDue.set(null);this.reversalId='';if(!this.supplier)return;await this.operate(async active=>{const p=await this.api().call<Payables>('/finance/supplier-payments'+this.payQuery());if(active())this.acceptPayments(p);});}
 async supplierPay(){await this.operate(async active=>{await this.post('/finance/supplier-payments',{branchId:this.branchId(),supplierId:this.supplier,amount:this.payAmount,method:this.payMethod,referenceNote:this.payNote.trim()||null});if(active()){this.payAmount='';this.payNote='';this.notice.set(this.t('الدفعة اتسجّلت.','Payment recorded.'));const p=await this.api().call<Payables>('/finance/supplier-payments'+this.payQuery());if(active())this.acceptPayments(p);}});}
 async reverse(){if(!this.reversalId||!this.reversalReason.trim())return;await this.operate(async active=>{await this.post('/finance/supplier-payments/'+encodeURIComponent(this.reversalId)+'/reversals',{branchId:this.branchId(),reason:this.reversalReason.trim()});if(active()){this.reversalId='';this.reversalReason='';this.notice.set(this.t('اتسجّل قيد عكسي والدفعة الأصلية لسه موجودة.','Reversal posted; the original record was preserved.'));const p=await this.api().call<Payables>('/finance/supplier-payments'+this.payQuery());if(active())this.acceptPayments(p);}});}
}
