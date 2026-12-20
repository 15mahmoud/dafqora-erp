import {Component,input,signal,OnChanges,SimpleChanges} from '@angular/core';
import {FormsModule} from '@angular/forms';
import {Api,ApiFailure,Money,Page,Party,Product,Sale,SaleItem} from './api';
type Line={productId:string;quantity:string;unit:'PIECE'|'CARTON';unitPrice:string};
type DeliveryItem = SaleItem & {unit:'PIECE'|'CARTON';orderedUnits:Money;unitsPerCarton?:Money;deliveredQuantity:Money};
type Order=Omit<Sale,'items'>&{orderedAmount:Money;deliveryStatus:string;items:DeliveryItem[]};
const line=():Line=>({productId:'',quantity:'1',unit:'PIECE',unitPrice:''});
@Component({selector:'app-delivery-desk',standalone:true,imports:[FormsModule],templateUrl:'./delivery-desk.html'})
export class DeliveryDesk implements OnChanges{
 api=input.required<Api>(); branchId=input.required<string>(); language=input.required<'ar'|'en'>(); currency=input('EGP'); manager=input(false);owner=input(false);
 t(a:string,b:string){return this.language()==='ar'?a:b;}
 money(n:Money|null|undefined){return n==null?'—':new Intl.NumberFormat(this.t('ar-EG','en-EG'),{style:'currency',currency:this.currency()}).format(Number(n));}
 status(s:string){return s==='PENDING'?this.t('لم يُسلّم','Pending'):s==='PARTIAL'?this.t('تسليم جزئي','Partial'):s==='DELIVERED'?this.t('تم التسليم','Delivered'):s;}
 busy=signal(false); error=signal(''); done=signal(''); products=signal<Product[]>([]); customers=signal<Party[]>([]); orders=signal<Order[]>([]); active=signal<Order|null>(null);
 priceProduct=''; priceCustomer=''; perCarton=''; customerPrice=''; productQuery='';
 buyer=''; notes=''; overrideReason=''; creditLimit=''; creditExposure=signal<Money|null>(null); lines:Line[]=[line()]; quantities:Record<string,string>={};
 private gen=0; private keys=new Map<string,string>();
 ngOnChanges(changes:SimpleChanges){if(!changes['api']&&!changes['branchId']&&!changes['manager']&&!changes['owner'])return;++this.gen;this.keys.clear();this.busy.set(false);this.error.set('');this.done.set('');this.active.set(null);this.products.set([]);this.customers.set([]);this.orders.set([]);this.priceProduct='';this.priceCustomer='';this.perCarton='';this.customerPrice='';this.productQuery='';this.buyer='';this.notes='';this.overrideReason='';this.creditLimit='';this.creditExposure.set(null);this.lines=[line()];this.quantities={};if(this.branchId())void this.reload();}
 q(){return '?'+new URLSearchParams({branchId:this.branchId()});}
 add(){if(this.lines.length<30)this.lines=[...this.lines,line()];}
 remove(j:number){if(this.lines.length>1)this.lines=this.lines.filter((_,i)=>i!==j);}
 select(o:Order){this.active.set(o);this.quantities={};}
 remaining(l:DeliveryItem){const value=Math.round((Number(l.quantity)-Number(l.deliveredQuantity))*10000)/10000;return Math.max(0,value);}
 private async run(fn:(valid:()=>boolean)=>Promise<void>){
  if(this.busy())return;const g=this.gen,valid=()=>g===this.gen;this.busy.set(true);this.error.set('');this.done.set('');
  try{await fn(valid);}catch(e){if(valid())this.error.set((e instanceof ApiFailure&&this.language()==='ar'&&e.fault.message)||this.t('الطلب لم يكتمل. راجع الكمية والسعر وصلاحيتك ثم حاول تاني.','Request not completed. Check quantity, price and permissions.')+(e instanceof ApiFailure&&e.fault.code?' ('+e.fault.code+')':''));}
  finally{if(valid())this.busy.set(false);}
 }
 private async write<U>(path:string,data:object,method='POST'){
  const signature=path+' '+JSON.stringify(data);if(!this.keys.has(signature)){if(this.keys.size>64)this.keys.delete(this.keys.keys().next().value!);this.keys.set(signature,crypto.randomUUID());}
  const id=this.keys.get(signature); const value=await this.api().call<U>(path,data,method,id);
  if(this.keys.get(signature)===id)this.keys.delete(signature);
  return value;
 }
 async reload(){await this.run(async valid=>{
   const [catalog,customers,orders]=await Promise.all([this.api().call<Page<Product>>('/products?'+new URLSearchParams({size:'100',query:this.productQuery.trim()})),this.api().call<Party[]>('/sales/customers'),this.api().call<Order[]>('/sales'+this.q())]);
   if(valid()){const retained=[...this.products().filter(p=>!catalog.items.some(i=>i.id===p.id)),...catalog.items.filter(p=>p.active)];this.products.set(retained);this.customers.set(customers.filter(c=>c.active!==false));this.orders.set(orders.filter(s=>s.deliveryStatus==='PENDING'||s.deliveryStatus==='PARTIAL'));}});
 }
 async loadPrices(){await this.run(async valid=>{
  if(!this.priceProduct)return;const p=encodeURIComponent(this.priceProduct), c=encodeURIComponent(this.priceCustomer);
  const [pack,price]=await Promise.all([this.api().call<{unitsPerCarton?:Money}>('/sales/products/'+p+'/packaging'),c?this.api().call<{unitPrice:Money}>('/sales/customers/'+c+'/prices/'+p):Promise.resolve(null)]);
  if(valid()){this.perCarton=pack.unitsPerCarton==null?'':String(pack.unitsPerCarton);this.customerPrice=price?String(price.unitPrice):'';}
 });}
 creditPath(){return '/sales/customers/'+encodeURIComponent(this.buyer)+'/credit'+this.q();}
 async showCredit(){if(!this.buyer)return;await this.run(async valid=>{const c=await this.api().call<{creditLimit:Money|null;exposure:Money}>(this.creditPath());if(valid()){this.creditLimit=c.creditLimit==null?'':String(c.creditLimit);this.creditExposure.set(c.exposure);}});}
 async saveCredit(){if(!this.owner()||!this.buyer)return;await this.run(async valid=>{const c=await this.write<{creditLimit:Money|null;exposure:Money}>(this.creditPath(),{creditLimit:this.creditLimit.trim()||null},'PUT');if(valid()){this.creditLimit=c.creditLimit==null?'':String(c.creditLimit);this.creditExposure.set(c.exposure);this.done.set(this.t('اتحفظ حد الائتمان.','Credit limit saved.'));}});}
 async savePacking(){await this.run(async valid=>{await this.write('/sales/products/'+encodeURIComponent(this.priceProduct)+'/packaging',{unitsPerCarton:this.perCarton},'PUT');if(valid())this.done.set(this.t('اتحفظ عدد الوحدات في الكرتونة.','Carton size saved.'));});}
 async savePrice(){await this.run(async valid=>{await this.write('/sales/customers/'+encodeURIComponent(this.priceCustomer)+'/prices/'+encodeURIComponent(this.priceProduct),{unitPrice:this.customerPrice},'PUT');if(valid())this.done.set(this.t('اتحفظ سعر العميل للوحدة الأساسية.','Customer base-unit price saved.'));});}
 canOrder(){return !!this.buyer&&this.lines.every(l=>l.productId&&/^\d{1,10}(\.\d{1,4})?$/.test(l.quantity)&&Number(l.quantity)>0);}
 async create(){if(!this.canOrder())return;await this.run(async valid=>{
   const body={branchId:this.branchId(),customerId:this.buyer,notes:this.notes.trim()||null,fulfillment:'DEFERRED',creditOverrideReason:this.manager()?(this.overrideReason.trim()||null):null,items:this.lines.map(l=>({productId:l.productId,quantity:l.quantity,unit:l.unit,unitPrice:this.manager()&&l.unitPrice.trim()?l.unitPrice:null}))};
   const o=await this.write<Order>('/sales',body);if(valid()){this.orders.update(ls=>[o,...ls.filter(s=>s.id!==o.id)]);this.select(o);this.notes='';this.overrideReason='';this.creditExposure.set(null);this.lines=[line()];this.done.set(this.t('الأوردر اتسجّل. المخزون لسه ما اتخصمش.','Order saved. No stock has been issued.'));}
 });}
 canDeliver(o:Order){const entries=o.items.filter(l=>this.quantities[l.id]?.trim());return entries.length>0&&entries.every(l=>/^\d{1,10}(\.\d{1,4})?$/.test(this.quantities[l.id])&&Number(this.quantities[l.id])>0&&Number(this.quantities[l.id])<=this.remaining(l));}
 async deliver(o:Order){if(!this.manager()||!this.canDeliver(o))return;await this.run(async valid=>{
  const items=o.items.filter(l=>this.quantities[l.id]?.trim()).map(l=>({lineId:l.id,quantity:this.quantities[l.id]}));
  const updated=await this.write<Order>('/sales/'+encodeURIComponent(o.id)+'/deliveries',{items});if(valid()){this.orders.update(ls=>ls.map(s=>s.id===o.id?updated:s).filter(s=>s.deliveryStatus!=='DELIVERED'));this.select(updated);this.done.set(this.t('التسليم اتسجّل. للمبلغ المتاح للتحصيل افتح البيع والتحصيل.','Delivery posted. Go to Sales & collections to collect the amount due.'));}
 });}
}
