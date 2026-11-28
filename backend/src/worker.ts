import { Worker, Job } from 'bullmq';
import IORedis from 'ioredis';
import { Pool } from 'pg';
import { chromium } from 'playwright';
import { lookup } from 'node:dns/promises';
import { isIP } from 'node:net';

const connection = new IORedis(process.env.REDIS_URL ?? 'redis://127.0.0.1:6379', { maxRetriesPerRequest: null });
const db = new Pool({ connectionString: process.env.DATABASE_URL });

function publicAddress(address: string): boolean {
  const ipType = isIP(address);
  if (ipType === 4) {
    const [a,b] = address.split('.').map(Number);
    return !(a===0 || a===10 || a===127 || a>=224 || (a===100 && b>=64 && b<=127) || (a===169 && b===254) || (a===172 && b>=16 && b<=31) || (a===192 && b===168) || (a===192 && b===0) || (a===198 && (b===18 || b===19)));
  }
  if (ipType === 6) {
    const v=address.toLowerCase();
    if(v.startsWith('::ffff:')) return false;
    const first=parseInt(v.split(':')[0]||'0',16);
    return first>=0x2000 && first<=0x3fff && !v.startsWith('2001:db8:') && !v.startsWith('2001:0000:') && !v.startsWith('2002:');
  }
  return false;
}
async function assertPublicHttps(raw: string): Promise<URL> {
  const url = new URL(raw);
  if (url.protocol !== 'https:' || url.username || url.password || url.port && url.port !== '443') throw new Error('Only public HTTPS websites on the standard port are allowed');
  const host=url.hostname.toLowerCase().replace(/^\[|\]$/g,'');
  if (host==='localhost' || host.endsWith('.localhost') || host.endsWith('.local') || host.endsWith('.internal')) throw new Error('Local and internal hostnames are blocked');
  const addresses = isIP(host) ? [{address:host}] : await lookup(host,{all:true,verbatim:true});
  if (!addresses.length || addresses.some(x=>!publicAddress(x.address))) throw new Error('Private or reserved network addresses are blocked');
  return url;
}
async function setStatus(id:string,userId:string,status:string,progress:number,result?:unknown,error?:string) {
  await db.query('UPDATE tasks SET status=$1,progress=$2,result=$3,error_message=$4,updated_at=now() WHERE id=$5 AND user_id=$6 AND status<>\'Cancelled\'', [status,progress,result?JSON.stringify(result):null,error??null,id,userId]);
}
async function inspectPage(job:Job) {
  const {id,userId,toolId,url}=job.data as {id:string;userId:string;toolId:string;url?:string};
  const saved=await db.query('SELECT website_url,enabled FROM tools WHERE id=$1 AND user_id=$2',[toolId,userId]);
  if (!saved.rowCount || !saved.rows[0].enabled) throw new Error('The tool was removed or disabled');
  const site=await assertPublicHttps(saved.rows[0].website_url);
  const target=url ? await assertPublicHttps(url) : site;
  if (target.origin!==site.origin) throw new Error('Requested website does not match the approved tool');
  const initialState=await db.query('SELECT status FROM tasks WHERE id=$1 AND user_id=$2',[id,userId]);
  if(!initialState.rowCount || initialState.rows[0].status==='Cancelled') return {cancelled:true};
  const browser=await chromium.launch({headless:true});
  let cancelled=false;
  const monitor=setInterval(async()=>{
    try { const state=await db.query('SELECT status FROM tasks WHERE id=$1 AND user_id=$2',[id,userId]);if(!state.rowCount || state.rows[0].status==='Cancelled')cancelled=true; }
    catch { /* a transient database read error does not authorize any new action */ }
  },500);
  try {
    const context=await browser.newContext({javaScriptEnabled:false,acceptDownloads:false,serviceWorkers:'block'});
    const page=await context.newPage(); page.setDefaultTimeout(10000); page.setDefaultNavigationTimeout(20000);
    await page.route('**/*',async route=>{
      if(cancelled) return route.abort();
      const target=route.request().url();
      try { const u=await assertPublicHttps(target); if(u.origin!==site.origin) return route.abort(); return route.continue(); }
      catch { return route.abort(); }
    });
    await page.goto(target.toString(),{waitUntil:'domcontentloaded'});
    if(cancelled) throw new Error('Task cancelled');
    await page.locator('body').waitFor({state:'visible'});
    const title=(await page.title()).slice(0,300);
    const text=(await page.locator('body').innerText()).slice(0,12000);
    await context.close();
    return {title,url:target.toString(),text,readOnly:true};
  } finally { clearInterval(monitor);await browser.close(); }
}

new Worker('agentflow', async (job) => {
  const {id,userId}=job.data as {id:string;userId:string};
  const existing=await db.query('SELECT status FROM tasks WHERE id=$1 AND user_id=$2',[id,userId]);
  if (!existing.rowCount || existing.rows[0].status==='Cancelled') return {cancelled:true};
  await setStatus(id,userId,'Running',20);
  try {
    if (job.name==='browser-inspect') {
      const result=await inspectPage(job);
      await setStatus(id,userId,'Completed',100,result);
      return result;
    }
    const {prompt}=job.data as {prompt:string};
    const result={summary:'Task accepted and planned. Add a provider-backed worker to execute non-browser tasks.',steps:['Analyze request','Choose an enabled tool or configured provider','Review requested actions','Collect and summarize results'],prompt};
    await setStatus(id,userId,'Completed',100,result);
    return result;
  } catch (e) {
    const safe=(e instanceof Error?e.message:'Task failed').slice(0,500);
    await setStatus(id,userId,'Failed',0,null,safe);
    throw e;
  }
},{connection,concurrency:2});

process.on('SIGTERM',async()=>{await db.end();await connection.quit();process.exit(0);});
