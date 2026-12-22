import {readFileSync} from 'node:fs';
import {createServer} from 'node:net';
import {randomBytes} from 'node:crypto';
import {execFileSync} from 'node:child_process';
import {once} from 'node:events';

const [serial, config, confirmedOrigin] = process.argv.slice(2);
if (!serial || !config || !confirmedOrigin) throw Error('Usage: node xiaohe.mjs SERIAL CONFIG CONFIRMED_HTTPS_ORIGIN');
const values=Object.fromEntries([...readFileSync(config==='-' ? 0 : config,'utf8').matchAll(/^\s*(baseUrl|user_id|token)\s*=\s*(\S+)\s*$/gm)].map(m=>m.slice(1)));
const {token,user_id}=values;
const url=new URL(confirmedOrigin);
if (url.protocol!=='https:' || url.origin!==confirmedOrigin || values.baseUrl!==confirmedOrigin || !token || !user_id) throw Error('Confirm HTTPS origin and credentials');
const origin=url.origin;
async function checkService(){
  try {
    const r=await fetch(origin+'/health',{redirect:'error',signal:AbortSignal.timeout(8000)});
    if(!r.ok) return r.status;
    const data=await r.json();
    return data.status==='ok' && data.service==='smartbox-product' ? 200 : 503;
  } catch {return 503}
}
async function upstream(path, options) {
  const health=await checkService();
  if(health!==200) return {status:health,offline:true};
  const r=await fetch(origin+path,{...options,redirect:'error',signal:AbortSignal.timeout(55000)});
  if (!r.ok) return {status:r.status};
  const data=await r.json();
  if(data.data_mode==='mock' || data.reply?.startsWith('【模拟】')) return {status:503};
  return {status:200,data};
}
const health=await checkService();
if(health!==200) throw Error('Xiaohe health check failed: '+health+' (no credentials sent)');
const key=randomBytes(32).toString('hex');
const headers={Authorization:'Bearer '+token,'Content-Type':'application/json'};
let busy=false;
async function handle(input) {
  if(input.key!==key) return {status:401};
  if(busy) return {status:429};
  const sid=input.session_id;
  if(sid && !/^[\w-]{1,256}$/.test(sid)) return {status:422};
  busy=true;
  try {
    if(input.end && sid) return await upstream('/api/v1/sessions/'+sid,{method:'DELETE',headers});
    if(!input.message || !input.request_id) return {status:422};
    const body=JSON.stringify({user_id,session_id:sid||undefined,request_id:input.request_id,message:input.message});
    return await upstream('/api/v1/chat',{method:'POST',headers,body});
  } finally {busy=false}
}
const bridge=createServer(socket=>{
  let buf='';
  socket.setTimeout(65000,()=>socket.destroy());
  socket.on('error',()=>{});
  socket.setEncoding('utf8');
  socket.on('data',async chunk=>{
    buf+=chunk;
    if(buf.length>32768) return socket.destroy();
    if(!buf.includes('\n')) return;
    socket.pause();
    try { socket.end(JSON.stringify(await handle(JSON.parse(buf)))+'\n') }
    catch {socket.end('{"status":503}\n')}
  });
});
const port=18812;
bridge.listen(port,'127.0.0.1');
await once(bridge,'listening');
const adb=(args,input)=>execFileSync(process.env.ADB || 'adb',['-s',serial,...args],{input,windowsHide:true});
const target='localabstract:pillbox_xiaohe';
const app='com.pillbox.tablet';
adb(['reverse',target,'tcp:'+port]);
adb(['shell','-T','run-as',app,'sh','-c',"'mkdir -p files && cat > files/xiaohe.json'"],JSON.stringify({key,mode:'live'}));
console.log('Xiaohe ready','live',serial);
process.on('SIGINT',()=>{
  try {adb(['shell','run-as',app,'rm','-f','files/xiaohe.json']);adb(['reverse','--remove',target])}
  finally {process.exit()}
});
