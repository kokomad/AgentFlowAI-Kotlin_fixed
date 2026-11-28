import express, { Request, Response, NextFunction } from 'express';
import { Queue } from 'bullmq';
import IORedis from 'ioredis';
import { Pool } from 'pg';
import { randomUUID, timingSafeEqual } from 'node:crypto';

const token = process.env.API_BEARER_TOKEN;
if (!token || token.length < 32) throw new Error('Set API_BEARER_TOKEN to a random secret of at least 32 characters');
const userId = process.env.SINGLE_USER_ID ?? 'local';
const redis = new IORedis(process.env.REDIS_URL ?? 'redis://127.0.0.1:6379', { maxRetriesPerRequest: null });
const db = new Pool({ connectionString: process.env.DATABASE_URL });
const queue = new Queue('agentflow', { connection: redis });
const app = express(); app.disable('x-powered-by'); app.use(express.json({ limit: '256kb' }));

function auth(req: Request, res: Response, next: NextFunction) {
  const supplied = Buffer.from((req.header('authorization') ?? '').replace(/^Bearer\s+/i, ''));
  const expected = Buffer.from(token!);
  if (supplied.length !== expected.length || !timingSafeEqual(supplied, expected)) { res.status(401).json({ error: 'Authentication required' }); return; }
  next();
}
app.use('/api', auth);
function httpsUrl(value: unknown): URL | null {
  try { const u = new URL(String(value)); return u.protocol === 'https:' && !u.username && !u.password ? u : null; } catch { return null; }
}
app.get('/api/health', async (_req, res) => {
  try { await db.query('SELECT 1'); await redis.ping(); res.json({ status: 'ok' }); }
  catch { res.status(503).json({ error: 'Backend dependencies unavailable' }); }
});
app.post('/api/tasks', async (req, res) => {
  const prompt = String(req.body?.prompt ?? '').trim();
  if (!prompt || prompt.length > 10000) { res.status(400).json({ error: 'prompt is required (max 10000 characters)' }); return; }
  const id = randomUUID();
  const plan = [
    { step: 'Analyze request and identify intent', status: 'Pending' },
    { step: 'Select a configured provider or tool', status: 'Pending' },
    { step: 'Execute an approved operation', status: 'Pending' },
    { step: 'Collect and summarize results', status: 'Pending' },
  ];
  try {
    await db.query('INSERT INTO tasks(id,user_id,name,prompt,status,plan) VALUES($1,$2,$3,$4,$5,$6)', [id,userId,prompt.slice(0,120),prompt,'Pending',JSON.stringify(plan)]);
    await queue.add('task', { id,userId,prompt }, { jobId: id, attempts: 3, backoff: {type:'exponential',delay:1500}, removeOnComplete: 100, removeOnFail: 100 });
    res.status(202).json({ id,status: 'Pending',plan });
  } catch { res.status(503).json({ error: 'Task queue unavailable' }); }
});
app.get('/api/tasks', async (_req,res) => {
  const r = await db.query('SELECT id,name,status,progress,plan,result,error_message,created_at,updated_at FROM tasks WHERE user_id=$1 ORDER BY created_at DESC LIMIT 100',[userId]);
  res.json(r.rows);
});
app.get('/api/tasks/:id', async (req,res) => {
  const r = await db.query('SELECT id,name,status,progress,plan,result,error_message,created_at,updated_at FROM tasks WHERE id=$1 AND user_id=$2',[req.params.id,userId]);
  if (!r.rowCount) { res.status(404).json({error:'Task not found'}); return; } res.json(r.rows[0]);
});
app.post('/api/tasks/:id/cancel', async (req,res) => {
  const r = await db.query("UPDATE tasks SET status='Cancelled',updated_at=now() WHERE id=$1 AND user_id=$2 AND status IN ('Pending','Planning','Running') RETURNING id,status",[req.params.id,userId]);
  if (!r.rowCount) { res.status(409).json({error:'Task is not cancellable'}); return; }
  const job = await queue.getJob(req.params.id);
  if (job) { const state=await job.getState(); if(state==='waiting' || state==='delayed' || state==='prioritized') await job.remove(); }
  res.json(r.rows[0]);
});
app.post('/api/tasks/:id/retry', async (req,res) => {
  const r = await db.query("UPDATE tasks SET status='Pending',progress=0,error_message=NULL,updated_at=now() WHERE id=$1 AND user_id=$2 AND status IN ('Failed','Cancelled') RETURNING id,prompt,task_type,tool_id",[req.params.id,userId]);
  if (!r.rowCount) { res.status(409).json({error:'Task cannot be retried'}); return; }
  const browserTask=r.rows[0].task_type==='browser-inspect';
  await queue.add(browserTask?'browser-inspect':'task',{id:r.rows[0].id,userId,prompt:r.rows[0].prompt,toolId:r.rows[0].tool_id},{jobId:`${r.rows[0].id}-${Date.now()}`,attempts:3,backoff:{type:'exponential',delay:1500}}); res.status(202).json({id:r.rows[0].id,status:'Pending'});
});
app.get('/api/tools', async (_req,res) => {
  const r = await db.query('SELECT id,name,type,website_url,capabilities,enabled,created_at FROM tools WHERE user_id=$1 ORDER BY created_at DESC',[userId]); res.json({tools:r.rows});
});
app.post('/api/tools', async (req,res) => {
  const {name,type,websiteUrl,capabilities=[]} = req.body ?? {}; const u = httpsUrl(websiteUrl);
  if (!u) { res.status(400).json({error:'Tool URL must be HTTPS and contain no credentials'}); return; }
  if (typeof name !== 'string' || !name.trim() || name.length>100) { res.status(400).json({error:'Tool name is required (max 100 characters)'}); return; }
  const r = await db.query('INSERT INTO tools(user_id,name,type,website_url,capabilities) VALUES($1,$2,$3,$4,$5) RETURNING id,name,type,website_url,capabilities,enabled,created_at',[userId,name.trim(),String(type??'website').slice(0,40),u.toString(),JSON.stringify(Array.isArray(capabilities)?capabilities.slice(0,20):[])]);
  res.status(201).json(r.rows[0]);
});
app.patch('/api/tools/:id', async (req,res) => {
  const enabled = Boolean(req.body?.enabled);
  const r = await db.query('UPDATE tools SET enabled=$1 WHERE id=$2 AND user_id=$3 RETURNING id,name,type,website_url,capabilities,enabled',[enabled,req.params.id,userId]);
  if (!r.rowCount) { res.status(404).json({error:'Tool not found'}); return; } res.json(r.rows[0]);
});
app.delete('/api/tools/:id', async (req,res) => {
  const r = await db.query('DELETE FROM tools WHERE id=$1 AND user_id=$2 RETURNING id',[req.params.id,userId]);
  if (!r.rowCount) { res.status(404).json({error:'Tool not found'}); return; } res.json({deleted:true,id:r.rows[0].id});
});
app.post('/api/tools/:id/inspect', async (req,res) => {
  const tool = await db.query('SELECT id,name,website_url FROM tools WHERE id=$1 AND user_id=$2 AND enabled=true',[req.params.id,userId]);
  if (!tool.rowCount) { res.status(404).json({error:'Enabled tool not found'}); return; }
  const site = httpsUrl(tool.rows[0].website_url); if (!site) { res.status(400).json({error:'Tool URL is no longer valid'}); return; }
  const id = randomUUID(), prompt = `Read-only public page inspection: ${tool.rows[0].name}`;
  await db.query("INSERT INTO tasks(id,user_id,name,prompt,status,plan,task_type,tool_id) VALUES($1,$2,$3,$4,'Pending',$5,'browser-inspect',$6)",[id,userId,prompt,prompt,JSON.stringify([{step:'Open approved HTTPS origin',status:'Pending'},{step:'Extract visible page text',status:'Pending'}]),tool.rows[0].id]);
  await queue.add('browser-inspect',{id,userId,toolId:tool.rows[0].id,url:site.toString()},{jobId:id,attempts:2,backoff:{type:'exponential',delay:2000},removeOnComplete:100,removeOnFail:100});
  res.status(202).json({id,status:'Pending',message:'Read-only public page inspection queued'});
});
app.get('/api/creations', async (_req,res) => {
  const r = await db.query('SELECT id,task_id,kind,title,mime_type,storage_url,created_at FROM creations WHERE user_id=$1 ORDER BY created_at DESC LIMIT 200',[userId]); res.json({creations:r.rows});
});

const port = Number(process.env.PORT ?? 8080);
app.listen(port,()=>console.log(`AgentFlow API listening on ${port}`));
