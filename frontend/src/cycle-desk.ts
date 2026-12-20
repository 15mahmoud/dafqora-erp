import { Component, OnChanges, OnDestroy, SimpleChanges, computed, input, output, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Api, ApiFailure, Money, Page, Product } from './api';

type CycleState = 'DRAFT'|'SUBMITTED'|'APPROVED'|'REJECTED';
interface CycleLine {
 productId:string; productName:string; expectedQuantity:Money; actualQuantity:Money|null; variance:Money|null;
 reason:string|null; movementId:string|null; allowDecimalQty?:boolean; unitOfMeasure?:string; sku?:string;
}
interface CycleCount {
 id:string; branchId:string; countDate:string; status:CycleState; createdAt:string; createdBy:string;
 submittedAt:string|null; submittedBy:string|null; reviewedAt:string|null; reviewedBy:string|null;
 reviewNote:string|null; lines:CycleLine[];
}
type CountEdit={actual:string;reason:string};
const base='/inventory/cycle-counts';
const key=()=>globalThis.crypto?.randomUUID?.()??Array.from(globalThis.crypto.getRandomValues(new Uint8Array(16)),n=>n.toString(16).padStart(2,'0')).join('');

/** Normalize Egyptian/Arabic/Persian digits without treating separator characters as grouping. */
export function cycleQuantity(raw: string, decimal = true): string|null {
 const value=raw.trim().replace(/[٠-٩۰-۹]/g,c=>String(c.charCodeAt(0)-(c.charCodeAt(0)>=0x06f0?0x06f0:0x0660))).replace('٫','.');
 const parts=/^(\d{1,15})(?:\.(\d{1,4}))?$/.exec(value);
 if(!parts)return null;
 const fraction=parts[2]?.replace(/0+$/,'')??'';
 if(!decimal&&fraction)return null;
 const whole=parts[1].replace(/^0+(?=\d)/,'');
 return fraction?whole+'.'+fraction:whole;
}
function asMinor(raw:string){
 const [whole,fraction='']=raw.split('.');
 return BigInt(whole)*10_000n+BigInt(fraction.padEnd(4,'0'));
}
export function cycleVariance(expected:Money, actual: string):string|null{
 const a=cycleQuantity(actual), e=cycleQuantity(String(expected));
 if(a===null||e===null)return null;
 const delta=asMinor(a)-asMinor(e), abs=delta<0n?-delta:delta;
 const scale=(abs%10_000n).toString().padStart(4,'0').replace(/0+$/,'');
 return (delta<0n?'-':'')+(abs/10_000n).toString()+(scale?'.'+scale:'');
}
@Component({selector:'app-cycle-desk',standalone:true,imports:[FormsModule],templateUrl:'./cycle-desk.html',styleUrl:'./cycle-desk.css'})
export class CycleDesk implements OnChanges,OnDestroy {
 readonly api=input.required<Api>();
 readonly language=input.required<'ar'|'en'>();
 readonly branchId=input.required<string>();
 readonly approver=input(false);
 readonly posted=output<void>();
 readonly catalog=signal<Product[]>([]);
 readonly picked=signal<Product[]>([]);
 readonly registry=signal<CycleCount[]>([]);
 readonly count=signal<CycleCount|null>(null);
 readonly edits=signal<Record<string,CountEdit>>({});
 readonly action=signal<'reject'|'approve'|null>(null);
 readonly approvedCheck=signal(false);
 readonly staleCount=signal<string|null>(null);
 readonly busy=signal(false);readonly inventoryBusy=signal(false); readonly historyBusy=signal(false);
 readonly error=signal(''); readonly inventoryError=signal(''); readonly historyError=signal(''); readonly notice=signal('');
 readonly filter=signal<'active'|'all'>('active');
 readonly visibleCounts=computed(()=>this.registry().filter(c=>this.filter()==='all'||c.status==='DRAFT'||c.status==='SUBMITTED'));
 readonly maxProducts=100;
 query=''; total=0; rejectReason='';
 private attempts=new Map<string,string>();
 private productMemory=new Map<string,Product>();
 private generation=0; private catalogSequence=0; private listSequence=0;
 private activeBranch='';
 private activeTenant='';
 private source:Api|undefined;
 ngOnChanges(changes:SimpleChanges){
   const branch=this.branchId(), api=this.api(), tenant=api.current()?.activeTenant?.tenantId??'';
   if(this.activeBranch!==branch||this.activeTenant!==tenant||this.source!==api){
      ++this.generation;++this.catalogSequence;++this.listSequence;
      this.activeBranch=branch;this.activeTenant=tenant;this.source=api;
      this.busy.set(false);this.inventoryBusy.set(false);this.historyBusy.set(false);
      this.error.set('');this.inventoryError.set('');this.historyError.set(''); this.notice.set('');
      this.catalog.set([]);this.picked.set([]);this.registry.set([]);this.count.set(null);this.edits.set({});
      this.action.set(null);this.approvedCheck.set(false);this.staleCount.set(null);this.rejectReason='';
      this.filter.set('active');this.query='';this.total=0;this.attempts.clear();this.productMemory.clear();
      if(branch){void this.search();void this.refresh();}
   } else if(changes['approver']&&!this.approver()){
      this.action.set(null); this.approvedCheck.set(false); this.rejectReason='';
   }
 }
 ngOnDestroy(){++this.generation;++this.catalogSequence;++this.listSequence;this.attempts.clear();this.productMemory.clear();}
 t(ar:string,en:string){return this.language()==='ar'?ar:en;}
 get branchLabel(){
  const branch=this.api().current()?.accessibleBranches?.find(b=>b.id===this.branchId());
  return branch?(this.language()==='ar'?branch.nameAr||branch.nameEn:branch.nameEn||branch.nameAr)||branch.code:this.t('الفرع المحدد','Selected branch');
 }
 productLabel(p:Product){return (this.language()==='ar'?p.nameAr||p.nameEn:p.nameEn||p.nameAr)||p.sku;}
 name(line:CycleLine){const item=this.productMemory.get(line.productId);return item?this.productLabel(item):line.productName;}
 sku(line:CycleLine){return line.sku??this.productMemory.get(line.productId)?.sku;}
 state(status:CycleState){const labels:Record<CycleState,[string,string]>={DRAFT:['مسودة','Draft'],SUBMITTED:['بانتظار الاعتماد','Awaiting approval'],APPROVED:['معتمد','Approved'],REJECTED:['مرفوض','Rejected']};return labels[status]?this.t(...labels[status]):this.t('غير معروف','Unknown');}
 nonzero(value:Money|null){return value!==null&&Number(value)!==0;}
 qty(value:Money|null|undefined){if(value==null)return '—';const n=Number(value);return Number.isFinite(n)?new Intl.NumberFormat(this.t('ar-EG','en-EG'),{maximumFractionDigits:4}).format(n):'—';}
 when(value:string|null){if(!value)return '—';const d=new Date(value.length===10?value+'T12:00:00Z':value);return Number.isNaN(d.valueOf())?'—':new Intl.DateTimeFormat(this.t('ar-EG','en-GB'),{timeZone:'Africa/Cairo',dateStyle:'medium',...(value.length>10?{timeStyle:'short'}:{})}).format(d);}
 private belongs(c:CycleCount){return c.branchId===this.branchId();}
 private explain(e:unknown){
   if(!(e instanceof ApiFailure))return this.t('تعذر إكمال العملية. حاول مرة أخرى.','Could not complete the action. Try again.');
   const code=e.fault.code;
   if(code==='STOCK_COUNT_STALE')return this.t('رصيد الصنف تغيّر بعد تسجيله. لم تُرحَّل أي تسوية. ارفض سجل الجرد ده وابدأ جردًا برصيد جديد.','Stock changed after the snapshot. No adjustment was posted. Reject this count and start again with a fresh snapshot.');
   if(code==='STOCK_COUNT_STATE'||code==='INVALID_COUNT_STATUS'||code==='INVALID_STATE')
     return this.t('حالة الجرد اتغيرت. حدّث القائمة وافتح السجل مرة أخرى.','This count changed state. Refresh the list and reopen it.');
   if(code==='DECIMAL_QUANTITY_NOT_ALLOWED')return this.t('فيه صنف لا يقبل كسور الكمية. اكتب عددًا صحيحًا للصنف ده.','One product does not allow fractional quantities. Enter whole units for that item.');
   if(code==='STOCK_COUNT_REASON_REQUIRED')return this.t('اكتب سببًا لكل فرق في العد.','Enter a reason for every variance.');
   if(e.status===401)return this.t('الجلسة انتهت. سجّل دخولك تاني.','Your session expired. Sign in again.');
   if(e.status===403)return this.t('حسابك غير مصرح له بالإجراء ده في الفرع المحدد.','Your account cannot perform this action for the selected branch.');
   if(e.status===404)return this.t('سجل الجرد أو الصنف مش موجود في الفرع ده.','This count or product was not found in the selected branch.');
   if(e.status===409)return this.t('العملية تتعارض مع تعديل أحدث. حدّث الجرد وراجع الرصيد قبل إعادة المحاولة.','A newer change conflicts with this action. Refresh the count and check stock before retrying.');
   if(e.status===0)return this.t('تعذر الاتصال بالخادم. أعد المحاولة بدون تغيير البيانات.','Could not reach the server. Retry without changing the values.');
   if(e.status===400||e.status===422)return this.t('راجع عدد الأصناف والكميات المطلوبة وسبب أي فرق.','Check the product selection, all counts and reasons for any variance.');
   return this.t('لم يكتمل الإجراء. راجع الحالة قبل إعادة المحاولة.','The action did not finish. Check the count status before retrying.');
 }
 private async operate(run:(active:()=>boolean)=>Promise<void>){
   if(this.busy()||!this.branchId())return;
   const epoch=this.generation, active=()=>epoch===this.generation;
   this.busy.set(true);this.error.set('');this.notice.set('');
   try{await run(active);}
   catch(e){
     if(active()){
       if(e instanceof ApiFailure&&e.fault.code==='STOCK_COUNT_STALE')this.staleCount.set(this.count()?.id??null);
       this.error.set(this.explain(e));
       requestAnimationFrame(()=>{if(active())document.getElementById('cycle-action-error')?.focus();});
     }
   }finally{if(active())this.busy.set(false);}
 }
 private write(path:string,body?:object){
   const signature=path+' '+JSON.stringify(body??null);
   if(!this.attempts.has(signature))this.attempts.set(signature,key());
   const token=this.attempts.get(signature)!;
   return this.api().call<CycleCount>(path,body,'POST',token).then(result=>{if(this.attempts.get(signature)===token)this.attempts.delete(signature);return result;});
 }
 private upsert(c:CycleCount){this.registry.update(rows=>{const found=rows.some(row=>row.id===c.id);return (found?rows.map(row=>row.id===c.id?c:row):[c,...rows]).slice(0,30);});}
 async search(){
   const branch=this.branchId(); if(!branch)return;
   const epoch=this.generation,i=++this.catalogSequence;this.inventoryBusy.set(true);this.inventoryError.set('');
   try{
     const query=new URLSearchParams({activeOnly:'true',page:'0',size:'30',query:this.query.trim()});
     const data=await this.api().call<Page<Product>>('/products?'+query);
     if(epoch===this.generation&&i===this.catalogSequence){this.catalog.set(data.items.filter(p=>p.active));this.total=data.totalElements;for(const product of data.items){if(this.productMemory.size>=600&&!this.productMemory.has(product.id))this.productMemory.delete(this.productMemory.keys().next().value!);this.productMemory.set(product.id,product);}}
   }catch(e){if(epoch===this.generation&&i===this.catalogSequence){this.inventoryError.set(this.explain(e));this.catalog.set([]);this.total=0;}}
   finally{if(epoch===this.generation&&i===this.catalogSequence)this.inventoryBusy.set(false);}
 }
 async refresh(){
   const branch=this.branchId();if(!branch)return;
   const epoch=this.generation,i=++this.listSequence;this.historyBusy.set(true);this.historyError.set('');
   try{
      const list=await this.api().call<CycleCount[]>(base+'?'+new URLSearchParams({branchId:branch,limit:'30'}));
      if(epoch===this.generation&&i===this.listSequence)this.registry.set(list.filter(c=>this.belongs(c)));
   }catch(e){if(epoch===this.generation&&i===this.listSequence)this.historyError.set(this.explain(e));}
   finally{if(epoch===this.generation&&i===this.listSequence)this.historyBusy.set(false);}
 }
 isPicked(p:Product){return this.picked().some(x=>x.id===p.id);}
 add(p:Product){if(this.busy()||!p.active||this.isPicked(p)||this.picked().length>=this.maxProducts)return;this.picked.update(list=>[...list,p]);}
 remove(id:string){if(!this.busy())this.picked.update(list=>list.filter(p=>p.id!==id));}
 private setCount(c:CycleCount){
    if(!this.belongs(c))return;
    this.count.set(c);this.upsert(c);this.action.set(null);this.approvedCheck.set(false);this.rejectReason='';
    this.edits.set(Object.fromEntries(c.lines.map(line=>[line.productId,{actual:line.actualQuantity==null?'':String(line.actualQuantity),reason:line.reason??''}])));
    if(this.staleCount()!==c.id||c.status!=='SUBMITTED')this.staleCount.set(null);
 }
 closeCount(){
  if(this.busy())return;
  this.count.set(null);this.edits.set({});this.action.set(null);this.approvedCheck.set(false);this.rejectReason='';this.error.set('');
 }
 async open(){
   const selection=this.picked();const productIds=selection.map(p=>p.id);if(productIds.length===0)return;
   selection.forEach(product=>this.productMemory.set(product.id,product));
   await this.operate(async active=>{
     const c=await this.write(base,{branchId:this.branchId(),productIds});
     if(active()&&this.belongs(c)){this.setCount(c);this.picked.set([]);this.notice.set(this.t('تم حفظ رصيد الدفاتر. سجّل العد الفعلي بعد مراجعته.','Book stock was saved. Enter the verified physical counts.'));this.focusDetail();}
   });
 }
 async inspect(id:string){
   if(this.busy())return;
   await this.operate(async active=>{
    const c=await this.api().call<CycleCount>(base+'/'+encodeURIComponent(id));
    if(active()&&this.belongs(c)){this.setCount(c);this.focusDetail();}
   });
 }
 private focusDetail(){requestAnimationFrame(()=>document.getElementById('cycle-detail-heading')?.focus({preventScroll:false}));}
 edit(line:CycleLine,field:keyof CountEdit,value:string){
   if(this.busy())return;
   this.edits.update(list=>({...list,[line.productId]:{...this.editOf(line),[field]:value}}));
 }
 editOf(line:CycleLine):CountEdit{return this.edits()[line.productId]??{actual:'',reason:''};}
 private decimal(line:CycleLine){return line.allowDecimalQty??this.productMemory.get(line.productId)?.allowDecimalQty??true;}
 validActual(line:CycleLine){return cycleQuantity(this.editOf(line).actual,this.decimal(line));}
 variance(line:CycleLine){const q=this.validActual(line);return q===null?null:cycleVariance(line.expectedQuantity,q);}
 needsReason(line:CycleLine){const d=this.variance(line);return d!==null&&d!=='0';}
 draftReady(){
   const c=this.count();
   return c?.status==='DRAFT'&&c.lines.length>0&&c.lines.every(l=>this.validActual(l)!==null&&(!this.needsReason(l)||!!this.editOf(l).reason.trim())&&this.editOf(l).reason.trim().length<=500);
 }
 async submit(){
   const c=this.count();if(!c||!this.draftReady())return;
   const lines=c.lines.map(l=>({productId:l.productId,actualQuantity:this.validActual(l),reason:this.editOf(l).reason.trim()||null}));
   await this.operate(async active=>{
     const result=await this.write(base+'/'+encodeURIComponent(c.id)+'/submit',{lines});
     if(active()&&this.belongs(result)){this.setCount(result);this.notice.set(this.t('اتسجّل العد للمراجعة. المخزون لسه ما اتغيّرش.','Count submitted for review. Inventory has not changed.'));this.focusDetail();}
   });
 }
 prepareReview(action:'approve'|'reject'){
    const c=this.count();if(!this.approver()||!c||this.busy())return;
    if(action==='approve'&&(c.status!=='SUBMITTED'||c.id===this.staleCount()))return;
    if(action==='reject'&&!['DRAFT','SUBMITTED'].includes(c.status))return;
    this.action.set(action);this.approvedCheck.set(false);this.rejectReason='';this.error.set('');
    requestAnimationFrame(()=>document.getElementById('cycle-review-heading')?.focus());
 }
 cancelReview(){if(!this.busy()){this.action.set(null);this.approvedCheck.set(false);this.rejectReason='';}}
 async review(){
   const c=this.count(), action=this.action();
   if(!this.approver()||!c||!action)return;
   if(action==='approve'&&(c.status!=='SUBMITTED'||!this.approvedCheck()||this.staleCount()===c.id))return;
   const reason=this.rejectReason.trim();
   if(action==='reject'&&(!['DRAFT','SUBMITTED'].includes(c.status)||!reason||reason.length>500))return;
   await this.operate(async active=>{
      const result=await this.write(base+'/'+encodeURIComponent(c.id)+'/'+action,action==='reject'?{reason}:undefined);
      if(!active()||!this.belongs(result))return;
      this.setCount(result);
      if(action==='approve'){
        this.notice.set(this.t('اتعمد الجرد واترحّلت فروق المخزون إن وُجدت.','Count approved. Any recorded variances were posted to inventory.'));
        this.posted.emit();
      }else{this.notice.set(this.t('اترفض سجل الجرد. المخزون ما اتغيّرش.','Count rejected. Inventory has not changed.'));}
      this.focusDetail();
   });
 }
}
