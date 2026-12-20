export interface Fault { code?: string; message?: string; details?: unknown; }
interface Envelope<T> { success: boolean; data: T; error?: Fault; }
export type Money = string | number;
export interface Page<T> { items: T[]; totalPages: number; totalElements: number; page: number; size: number; }
export interface Party { id:string; nameAr:string; nameEn?:string; phone?:string; currentBalance?:Money; active?:boolean; }
export interface Branch { id:string; code:string; nameAr:string; nameEn?:string; mainBranch:boolean; active:boolean; }
export interface Tenant { membershipId:string; tenantId:string; businessNameAr:string; businessNameEn?:string; currency:string; role:string; defaultBranchId:string; active:boolean; }
export interface Profile { id:string; fullName:string; }
export interface Auth {
 requiresTenantSelection:boolean; accessToken?:string; refreshToken?:string; selectionToken?:string;
 user:Profile; activeTenant?:Tenant; tenants:Tenant[]; accessibleBranches:Branch[];
}
export interface Product { id:string; sku:string; barcode?:string; nameAr:string; nameEn?:string; categoryNameAr?:string; categoryId?:string; defaultCostPrice:Money; sellingPrice:Money; unitOfMeasure:string; active:boolean; minStockThreshold?:Money; allowDecimalQty?:boolean; taxRate?:Money; taxInclusive?:boolean; }
export interface Balance { branchId:string; productId:string; sku:string; productNameAr:string; quantityOnHand:Money; minStockThreshold:Money; lowStock:boolean; weightedAvgCost:Money; }
export interface Movement { id:string; sku:string; productNameAr:string; movementType:string; quantityDelta:Money; balanceAfter:Money; createdAt:string; notes?:string; }
export interface PurchaseLine { id:string; productId:string; productName:string; quantity:Money; receivedQuantity:Money; unitCost:Money; }
export interface Purchase { id:string; branchId:string; supplierId:string; supplierName:string; orderNumber:string; status:string; orderedTotal:Money; receivedTotal:Money; createdAt:string; lines:PurchaseLine[]; receipts?:{id:string;invoiceNumber:string;totalAmount:Money;createdAt:string}[]; }
export interface SaleItem { id:string; productId:string; productName:string; quantity:Money; unitPrice:Money; lineTotal:Money; returnedQuantity:Money; }
export interface Sale { id:string; branchId:string; customerId:string; customerName:string; documentNumber:string; totalAmount:Money; paidAmount:Money; returnedAmount:Money; dueAmount:Money; createdAt:string; items:SaleItem[]; }
export class ApiFailure extends Error {
 readonly status:number; readonly fault:Fault;
 constructor(status:number, fault:Fault = {}) { super(fault.message || 'Request failed'); this.status=status; this.fault=fault; }
}
export class Api {
 private session?: Auth;
 private refreshCall?:Promise<Auth>;
 private epoch=0;
 setSession(a?:Auth) { ++this.epoch; this.refreshCall=undefined; this.session=a; }
 current() { return this.session; }
 private async request<T>(path:string, opt:RequestInit, token?:string):Promise<T> {
   const h=new Headers(opt.headers);
   h.set('Accept','application/json'); if(opt.body)h.set('Content-Type','application/json'); if(token)h.set('Authorization','Bearer '+token);
   let res:Response; try { res=await fetch('/api/v1'+path,{...opt,headers:h,cache:'no-store'}); }
   catch { throw new ApiFailure(0,{code:'NETWORK'}); }
   const body:Envelope<T>|null=await res.json().catch(()=>null);
   if(!res.ok||!body?.success)throw new ApiFailure(res.status,body?.error);
   return body.data;
 }
 async call<T>(path:string, data?:unknown, method=data===undefined?'GET':'POST', key?:string):Promise<T> {
   const opts={method,body:data===undefined?undefined:JSON.stringify(data),headers:key?{'X-Idempotency-Key':key}:undefined};
   const original=this.session, epoch=this.epoch; const token=original?.accessToken ?? original?.selectionToken;
   try { return await this.request<T>(path,opts,token); }
   catch(e) {
      if(!(e instanceof ApiFailure)||e.status!==401||!original?.refreshToken||path.startsWith('/auth/')|| this.epoch!==epoch)throw e;
      if(this.session?.accessToken && this.session.accessToken!==original.accessToken) return this.request<T>(path,opts,this.session.accessToken);
      if(!this.refreshCall) {
       const refresh=this.request<Auth>('/auth/refresh',{method:'POST',body:JSON.stringify({refreshToken:original.refreshToken})})
        .then(a=>{if(this.epoch!==epoch)throw new ApiFailure(401);this.session=a;return a;})
        .finally(()=>{if(this.refreshCall===refresh)this.refreshCall=undefined;});
       this.refreshCall=refresh;
      }
      const updated=await this.refreshCall;
      if(this.epoch!==epoch)throw new ApiFailure(401);
      return this.request<T>(path,opts,updated.accessToken);
   }
 }
}
