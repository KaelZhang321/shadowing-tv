// usage: node resolve_video_ids.mjs <in.json> <out.json> [workers=4] [limit]
import { spawn } from 'node:child_process';
import fs from 'node:fs';
const [inFile, outFile, workersArg='4', limitArg='0'] = process.argv.slice(2);
const sleep = ms => new Promise(r => setTimeout(r, ms));
let items = JSON.parse(fs.readFileSync(inFile,'utf-8'));
if (+limitArg>0) items = items.slice(0, +limitArg);
const workers = Math.min(+workersArg, items.length);
let out = {};
if (fs.existsSync(outFile)) { try { out = JSON.parse(fs.readFileSync(outFile,'utf-8')); } catch(e){} }
const todo = items.filter(x => !out[x.slug] || !out[x.slug].videoId);
console.log('todo', todo.length, 'workers', workers);
let done = 0, t0 = Date.now();
const queue = todo.slice();
async function runWorker(wi){
  const PORT = 9250 + wi;
  const CHROME = process.env.CHROME_BIN || '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome';
  const chrome = spawn(CHROME,
    ['--headless=new','--disable-gpu','--no-sandbox',`--remote-debugging-port=${PORT}`,`--user-data-dir=/tmp/chrome_resolve_${wi}`,'--blink-settings=imagesEnabled=false','about:blank'], {stdio:'ignore'});
  try {
    for (let i=0;i<60;i++){ try { const r=await fetch(`http://127.0.0.1:${PORT}/json/version`); if(r.ok) break; } catch(e){} await sleep(250); }
    const t = await (await fetch(`http://127.0.0.1:${PORT}/json/new?about:blank`, {method:'PUT'})).json();
    const ws = new WebSocket(t.webSocketDebuggerUrl);
    let id=0; const pending=new Map();
    ws.onmessage = ev => { const m=JSON.parse(ev.data); if(m.id&&pending.has(m.id)){pending.get(m.id)(m);pending.delete(m.id);} };
    await new Promise(r=>ws.onopen=r);
    const send=(method,params={})=>new Promise(res=>{const i=++id;pending.set(i,res);ws.send(JSON.stringify({id:i,method,params}));});
    await send('Page.enable'); await send('Runtime.enable');
    await send('Network.enable');
    // 屏蔽重资源与广告（不屏蔽 youtube.com/iframe_api，否则不会创建播放器 iframe）
    await send('Network.setBlockedURLs',{urls:['*googleads*','*doubleclick*','*googlesyndication*','*googletagmanager*','*google-analytics*','*paddle*','*facebook*','*.png','*.jpg','*.jpeg','*.webp','*.gif','*.woff*','*.woff2*','*.mp4','*.mp3','*ytimg.com/*']});
    while (queue.length) {
      const it = queue.shift();
      if (!it) break;
      const slug = it.slug;
      let vid='', err='';
      try {
        const nav = await send('Page.navigate', {url:`https://parroto.app/lessons/shadowing/${slug}`});
        if (nav.result?.errorText) err = nav.result.errorText;
        for (let k=0;k<70;k++) {
          await sleep(100);
          const ev = await send('Runtime.evaluate',{expression:`(()=>{const f=document.querySelector('iframe[src*="youtube.com/embed/"]');if(f){return (f.src.match(/embed\\/([A-Za-z0-9_-]{11})/)||[])[1]||''}return document.title.indexOf('404')>=0?'__404__':''})()`,returnByValue:true});
          const v = ev.result?.result?.value || '';
          if (v === '__404__') { err='404'; break; }
          if (v) { vid = v; break; }
        }
      } catch(e) { err = String(e).slice(0,80); }
      out[slug] = {videoId: vid || null, error: err || (vid ? '' : 'timeout'), at: Date.now()};
      done++;
      if (done % 10 === 0 || done === todo.length) {
        fs.writeFileSync(outFile, JSON.stringify(out, null, 1));
        console.log(`[${done}/${todo.length}] ${Math.round((Date.now()-t0)/1000)}s last=${slug.slice(0,30)} -> ${vid||err||'timeout'}`);
      }
    }
    ws.close();
  } finally { chrome.kill('SIGKILL'); }
}
await Promise.all(Array.from({length:workers}, (_,i)=>runWorker(i)));
fs.writeFileSync(outFile, JSON.stringify(out, null, 1));
console.log('DONE', Object.keys(out).length, 'ok', Object.values(out).filter(x=>x.videoId).length, 'elapsed', Math.round((Date.now()-t0)/1000)+'s');
process.exit(0);
