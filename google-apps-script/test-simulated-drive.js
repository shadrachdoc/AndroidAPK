const fs=require('fs'); const vm=require('vm');
let ids=0;
let fids=0;
function mkFolder(name){ const fid='f'+(++fids); return {name, folders:[], files:[], getId:()=>fid, getName(){return this.name}, isTrashed:()=>false,
  getFolders(){ const a=this.folders; let i=0; return {hasNext:()=>i<a.length,next:()=>a[i++]}; },
  getFoldersByName(n){ const a=this.folders.filter(f=>f.name===n); let i=0; return {hasNext:()=>i<a.length,next:()=>a[i++]}; },
  createFolder(n){ const f=mkFolder(n); this.folders.push(f); return f; },
  getFilesByName(n){ const a=this.files.filter(f=>f.name===n); let i=0; return {hasNext:()=>i<a.length,next:()=>a[i++]}; },
  getFiles(){ const a=this.files; let i=0; return {hasNext:()=>i<a.length,next:()=>a[i++]}; },
  createFile(blob){ const id='id'+(++ids); const self=this; const f={id,name:blob.name,bytes:blob.bytes,trashed:false,parent:self,setName(n){this.name=n},moveTo(d){this.parent.files=this.parent.files.filter(x=>x!==this);d.files.push(this);this.parent=d},setSharing(){this.shared=true},getId:()=>id,getName(){return this.name},getSize(){return this.bytes.length},setTrashed(t){this.trashed=t},isTrashed(){return this.trashed},getBlob(){const b=this.bytes;return {getBytes:()=>b,getDataAsString:()=>Buffer.from(b).toString()}}}; this.files.push(f); all[id]=f; return f; } }; }
const all={}; const root=mkFolder('My Drive');
const ctx={ DriveApp:{getRootFolder:()=>root,getFileById:id=>all[id],Access:{ANYONE_WITH_LINK:1},Permission:{VIEW:1}},
  Utilities:{base64Decode:s=>[...Buffer.from(s,'base64')],base64Encode:b=>Buffer.from(b).toString('base64'),newBlob:(bytes,mime,name)=>({bytes,mime,name})},
  LockService:{getScriptLock:()=>({waitLock(){},releaseLock(){}})},
  Session:{getEffectiveUser:()=>({getEmail:()=>'corpv3.receipts@gmail.com'})},
  ContentService:{MimeType:{JSON:'json'},createTextOutput:t=>({setMimeType(){return JSON.parse(t)}})} };
vm.createContext(ctx); vm.runInContext(fs.readFileSync(process.argv[2],'utf8'),ctx);
const call=o=>ctx.doPost({postData:{contents:JSON.stringify(Object.assign({key:'CHANGE-ME-to-your-own-secret'},o))}});
const b64=s=>Buffer.from(s).toString('base64'); let ok=true; const eq=(a,b,m)=>{ if(JSON.stringify(a)!==JSON.stringify(b)){ok=false;console.log('FAIL',m,a,b)} else console.log('pass',m)};
eq(ctx.doPost({postData:{contents:JSON.stringify({key:'x',action:'ping'})}}).ok,false,'wrong key rejected');
eq(call({action:'ping'}).account,'corpv3.receipts@gmail.com','ping');
const n='2026-01-15_Tesco_10.65.pdf';
eq(call({action:'upload',path:['Scan','2026-01'],name:n,data:b64('AAA')}).name,n,'upload');
eq(call({action:'upload',path:['Scan','2026-01'],name:n,data:b64('AAA')}).name,n,'retry not duplicated');
eq(call({action:'upload',path:['Scan','2026-01'],name:n,data:b64('BBBB')}).name,'2026-01-15_Tesco_10.65_2.pdf','other phone same name -> _2');
eq(call({action:'upload',path:['Claim','2026-01'],name:n,data:b64('C')}).ok,true,'claim stream');
const l=call({action:'list',path:['Scan','2026-01']}); eq(l.files.length,2,'list month');
eq(call({action:'list',path:['Scan','2026-02']}).files.length,0,'empty month');
eq(Buffer.from(call({action:'get',id:l.files[1].id}).data,'base64').toString(),'BBBB','download');
call({action:'upload',path:['Reports'],name:'R.pdf',data:b64('1'),overwrite:true}); call({action:'upload',path:['Reports'],name:'R.pdf',data:b64('22'),overwrite:true});
eq(call({action:'list',path:['Reports']}).files.length,1,'report overwrite');
call({action:'trash',path:['Scan','2026-01'],name:n}); eq(call({action:'list',path:['Scan','2026-01']}).files.length,1,'trash');
eq(call({action:'upload',path:['Scan','2026-01'],name:n,data:b64('ZZZZZ')}).name,n,'re-upload after trash reuses name');
eq(call({action:'list',path:['Scan','2026-01']}).files.length,2,'list ignores bin');
eq(root.folders.length,1,'single root folder'); eq(root.folders[0].folders.map(f=>f.name),['Scan','Claim','Reports'],'folder layout');
// ---- v1.4 actions
call({action:'upload',path:['Home','2026-12'],name:'2026-12-26_Decathlon_74.97.pdf',data:b64('PDF')});
call({action:'upload',path:['Cards','Client'],name:'CARD-0001.json',mime:'application/json',data:b64('{"n":1}'),overwrite:true});
call({action:'upload',path:['Cards','Client'],name:'CARD-0001.json',mime:'application/json',data:b64('{"n":2}'),overwrite:true});
const t=call({action:'tree'}).files; const paths=t.map(f=>f.p).sort();
eq(paths.includes('Home/2026-12/2026-12-26_Decathlon_74.97.pdf'),true,'tree has receipt path');
eq(paths.some(p=>p.startsWith('Reports/')),false,'tree skips Reports');
eq(t.filter(f=>f.p==='Cards/Client/CARD-0001.json').map(f=>f.text),['{"n":2}'],'tree inlines latest card json once');
eq(call({action:'move',path:['Home','2026-12'],name:'2026-12-26_Decathlon_74.97.pdf',newPath:['Scan','2026-11'],newName:'2026-11-30_Decathlon_74.97.pdf'}).name,'2026-11-30_Decathlon_74.97.pdf','move+rename');
eq(call({action:'list',path:['Home','2026-12']}).files.length,0,'moved out of old folder');
eq(call({action:'list',path:['Scan','2026-11']}).files.map(f=>f.name),['2026-11-30_Decathlon_74.97.pdf'],'moved into new folder');
eq(call({action:'move',path:['Scan','2026-11'],name:'nope.pdf',newPath:['Scan'],newName:'x.pdf'}).ok,false,'move missing file fails cleanly');
eq(call({action:'appinfo'}).found,false,'no app yet');
call({action:'upload',path:['App'],name:'CorpV3-Receipts-v1.4-5.apk',data:b64('A')}); call({action:'upload',path:['App'],name:'CorpV3-Receipts-v1.10-12.apk',data:b64('B')});
const ai=call({action:'appinfo'}); eq([ai.code,ai.version],[12,'1.10'],'appinfo picks highest code'); eq(all[ai.id].shared,true,'apk shared by link');
process.exit(ok?0:1);
