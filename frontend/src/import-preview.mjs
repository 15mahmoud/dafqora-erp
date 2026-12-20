// Preview only: handles standard quoted CSV without persisting or executing any cell content.
export function previewCsv(input, existing=new Set()) {
 const text=input.replace(/^\uFEFF/,'');
 if (text.length>1_000_000) throw new Error('TOO_LARGE');
 const delimiter = /;/.test(text.split(/\r?\n/,1)[0])&&!/,/.test(text.split(/\r?\n/,1)[0]) ? ';' : ',';
 const records=[]; let value='', row=[], quoted=false, line=1, start=1;
 for(let i=0;i<text.length;i++){
  const c=text[i];
  if(c==='"'){
   if(quoted && text[i+1]==='"'){value+='"';++i;} else quoted=!quoted;
  } else if(c===delimiter&&!quoted){row.push(value);value='';}
  else if(c==='\n'&&!quoted){row.push(value.replace(/\r$/,''));records.push({line:start,row});row=[];value='';start=++line;}
  else {value+=c;if(c==='\n')++line;}
 }
 if(quoted)throw new Error('INVALID_CSV');
 if(value||row.length)records.push({line:start,row:[...row,value.replace(/\r$/,'')]});
 const headers=(records.shift()?.row??[]).map(x=>x.trim().toLowerCase());
 const idx=Object.fromEntries(['sku','namear','defaultcostprice','sellingprice','unitofmeasure'].map(k=>[k,headers.indexOf(k)]));
 if(Object.values(idx).some(i=>i<0))throw new Error('INVALID_HEADERS');
 const included=records.filter(r=>r.row.some(v=>v.trim()));
 if(included.length>500)throw new Error('TOO_MANY');
 const seen=new Set();
 return included.map(({line,row})=>{
  const at=k=>row[idx[k]]?.trim()??'';
  const sku=at('sku'), nameAr=at('namear'), cost=at('defaultcostprice'), price=at('sellingprice'), unit=at('unitofmeasure').toUpperCase();
  const issues=[];
  if(!sku||sku.length>64)issues.push('SKU_REQUIRED');
  if(!nameAr||nameAr.length>255)issues.push('NAME_REQUIRED');
  if(existing.has(sku.toUpperCase())||seen.has(sku.toUpperCase()))issues.push('DUPLICATE');
  if(sku)seen.add(sku.toUpperCase());
  if(!/^\d{1,10}(\.\d{1,4})?$/.test(cost))issues.push('INVALID_COST');
  if(!/^\d{1,10}(\.\d{1,4})?$/.test(price))issues.push('INVALID_PRICE');
  if(!['PIECE','KG','GRAM','LITER','ML','PACK','CARTON','BOX','METER'].includes(unit))issues.push('INVALID_UNIT');
  return {line,sku,nameAr,cost,price,unit,issues};
 });
}
