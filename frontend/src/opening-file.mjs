// Strict, read-only CSV preview. Input cells are never evaluated or rendered as HTML.
const titles={stock:['sku','quantity','unitcost'],receivables:['party','amount','reference','duedate'],payables:['party','amount','reference','duedate']};
const decimal=/^\d{1,10}(\.\d{1,4})?$/;
export function parseOpeningCsv(file,kind){
 const text=file.replace(/^\uFEFF/,'');
 if(text.length>1800000||!Object.hasOwn(titles,kind))throw Error('LIMIT');
 const delim=/;/.test(text.split(/\r?\n/,1)[0])&&!/,/.test(text.split(/\r?\n/,1)[0])?';':',';
 let val='',parts=[],row=1,first=1,state='plain';const records=[];
 const closeCell=()=>{parts.push(val.trim());val='';state='plain'};
 const closeRow=()=>{closeCell();if(parts.some(Boolean))records.push({line:first,parts});parts=[];first=row+1};
 for(let i=0;i<text.length;i++){
   const c=text[i];
   if(state==='quote'){
     if(c==='"'&&text[i+1]==='"'){val+='"';i++;continue}
     if(c==='"'){state='after';continue}
     val+=c;if(c==='\n')row++;continue;
   }
   if(c===delim){closeCell();continue;}
   if(c==='\r'&&text[i+1]==='\n')continue;
   if(c==='\n'){closeRow();row++;continue;}
   if(state==='after'){if(c===' '||c==='\t')continue;throw Error('CSV');}
   if(c==='"'){if(val.trim())throw Error('CSV');val='';state='quote';continue;}
   val+=c;
 }
 if(state==='quote')throw Error('CSV');if(val||parts.length||state==='after')closeRow();
 const got=records.shift()?.parts.map(x=>x.toLowerCase())??[];
 const want=titles[kind];if(got.length!==want.length||want.some(x=>got.filter(k=>k===x).length!==1))throw Error('HEADERS');
 if(!records.length||records.length>(kind==='stock'?5000:2000))throw Error('LIMIT');
 const seen=new Set();
 return records.map(({line,parts})=>{
   const field=key=>parts[got.indexOf(key)]??'';
   const issues=[];
   if(parts.length!==want.length)issues.push('COLUMNS');
   const party=field('party'),sku=field('sku'),reference=field('reference'),dueDate=field('duedate'),isStock=kind==='stock';
   const a=field(isStock?'quantity':'amount'),b=field('unitcost');
   if(!(isStock?sku:party)||(isStock?sku.length>64:party.length>255))issues.push('IDENTITY');
   if(!decimal.test(a)||Number(a)<=0||(!isStock&&a.split('.')[1]?.length>2))issues.push('AMOUNT');
   if(isStock&&(!decimal.test(b)||Number(b)<0))issues.push('COST');
   if(!isStock&&(!reference||reference.length>80))issues.push('REFERENCE');
   if(!isStock&&dueDate&&(!/^\d{4}-\d{2}-\d{2}$/.test(dueDate)||!validDate(dueDate)))issues.push('DATE');
   const key=(isStock?sku:party+'\u0000'+reference).toUpperCase();
   if(seen.has(key))issues.push('DUPLICATE');
   seen.add(key);
   return {line,sku,party,reference,dueDate,quantity:isStock?a:'',unitCost:b,amount:isStock?'':a,issues};
 });
}
function validDate(s){const date=new Date(s+'T00:00:00Z');return !Number.isNaN(date.valueOf())&&date.toISOString().slice(0,10)===s}
