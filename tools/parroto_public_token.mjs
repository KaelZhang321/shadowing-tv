import { spawn } from 'node:child_process';
import fs from 'node:fs';
const PORT = 9240;
const sleep = ms => new Promise(r => setTimeout(r, ms));
const CHROME = process.env.CHROME_BIN || '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome';
const chrome = spawn(CHROME,
  ['--headless=new','--disable-gpu','--no-sandbox',`--remote-debugging-port=${PORT}`,'--user-data-dir=/tmp/chrome_parroto_tok','about:blank'], {stdio:'ignore'});
try {
  for (let i=0;i<50;i++){ try { const r=await fetch(`http://127.0.0.1:${PORT}/json/version`); if(r.ok) break; } catch(e){} await sleep(250); }
  const t = await (await fetch(`http://127.0.0.1:${PORT}/json/new?https://parroto.app/topics/ted`, {method:'PUT'})).json();
  const ws = new WebSocket(t.webSocketDebuggerUrl);
  let id=0; const pending=new Map(); let token='';
  ws.onmessage = ev => { const m=JSON.parse(ev.data); if(m.id&&pending.has(m.id)){pending.get(m.id)(m);pending.delete(m.id);}
    else if (m.method==='Network.requestWillBeSent' && /api\.parroto\.app\/api\/lessons\?/.test(m.params.request.url) && !token) {
      const hd=m.params.request.headers; token = hd.Authorization || hd.authorization || '';
    } };
  await new Promise(r => ws.onopen=r);
  const send=(method,params={})=>new Promise(res=>{const i=++id;pending.set(i,res);ws.send(JSON.stringify({id:i,method,params}));});
  await send('Network.enable');
  for (let i=0;i<80 && !token;i++) await sleep(150);
  if (!token) { console.error('no token'); process.exit(2); }
  process.stdout.write(token);
  ws.close();
} finally { chrome.kill('SIGKILL'); }
process.exit(0);
