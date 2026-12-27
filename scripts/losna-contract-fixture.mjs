// Synthetic local integration fixture. Never loads deployment configuration or credentials.
import { existsSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { createServer } from 'node:http';
import { mkdtemp, writeFile, rm, mkdir, realpath } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
const repo = resolve(process.argv[2]);
const moduleAt = path => import(pathToFileURL(join(repo, path)).href);
const [{ Store }, { Memory }, { Runtime }, { loadConfig }, { handleProduct }, { Media }, { LifeClient }] = await Promise.all([
  moduleAt('src/store.js'), moduleAt('src/memory.js'), moduleAt('src/runtime.js'), moduleAt('src/config.js'), moduleAt('src/product-http.js'), moduleAt('src/media.js'), moduleAt('src/life-client.js'),
]);
const root = await realpath(await mkdtemp(join(tmpdir(), 'shadow-app-contract-')));
await writeFile(join(root, 'config.json'), JSON.stringify({ version: 1, stateDirectory: root, batchMs: 100,
  qq: { mode: 'disabled' }, general: { enabled: true }, memory: { autoLearn: false } }));
const config = loadConfig(join(root, 'config.json'), {});
if (['commitments','commitment-page'].includes(process.argv[4])) config.companionContinuity = { enabled: true };
if (process.argv[4] === 'mobile') {
  config.mobile = { enabled: true, voice: true };
  config.voice = { ...config.voice, enabled: true, command: '/synthetic/unused' };
}
if (process.argv[4] === 'growth') config.companionBehavior = { enabled: true };
let browserServer;
if (process.argv[4] === 'browser') {
  let writes=0;
  browserServer=createServer((req,res)=>{
    if(req.method==='POST'){writes++;req.resume();}
    res.setHeader('content-type','text/html; charset=utf-8');
    res.end(`<!doctype html><title>合成接手页面</title><p>已提交 ${writes} 次</p><form method="post"><label>验证码<input name="code" type="password"></label><button>提交合成记录</button></form>`);
  });
  await new Promise(resolve=>browserServer.listen(0,'127.0.0.1',resolve));
  const executablePath=[process.env.LOSNA_TEST_BROWSER,'/Applications/Google Chrome.app/Contents/MacOS/Google Chrome','/usr/bin/chromium','/usr/bin/chromium-browser'].find(p=>p&&existsSync(p));
  if(!executablePath)throw new Error('A local test browser is required');
  const {browserConfig}=await moduleAt('src/browser.js');
  config.browser=browserConfig({enabled:true,executablePath,allowedOrigins:[`http://127.0.0.1:${browserServer.address().port}`]},root);
}
let lifeServer, life;
if (process.argv[3]) {
  const food = { id: 'food_fixture', name: '合成米饭', food_ref_id: null, free_text: null, quantity: '1', unit: '碗',
    amount_g: null, energy_kcal: '210', protein_g: null, fat_g: null, carb_g: null, fiber_g: null, sodium_mg: null,
    consumed_fraction: null, provenance: null, grouping_origin: null, estimate: false, revision: 1 };
  lifeServer = createServer(async (req, res) => {
    if (req.headers.authorization !== 'Bearer synthetic-fixture') { res.writeHead(403); res.end(); return; }
    res.setHeader('content-type', 'application/json');
    const url = new URL(req.url, 'http://localhost');
    if (req.method === 'GET' && url.pathname === '/api/source') {
      const account = ['shadow-life-source-v1', 'https://id.example.com/oidc', 'journal-fixture', 'subject_fixture'];
      res.end(JSON.stringify({ scope: createHash('sha256').update(JSON.stringify(account)).digest('hex') }));
      return;
    }
    if (req.url === '/api/capabilities?include_schemas=true') {
      const properties = {
        'money.import_file_status': {file_id:{type:'string'}},
        'health.episodes': {id:{type:'string'},limit:{type:'integer'}},
        'travel.get_record': {id:{type:'string'},kind:{type:'string'},trip_id:{type:'string'}},
        'life.kitchen_record': { kind: { type: 'string' }, id: { type: 'string' } },
        'health.records': { id: { type: 'string' }, query:{type:'string'}, limit: { type: 'integer' } },
        'money.return_cases': { case_id: { type: 'string' }, limit: { type: 'integer' } },
        'life.owned_items': { id: { type: 'string' }, limit: { type: 'integer' } },
        'life.list_meals': { limit: { type: 'integer' }, cursor: { type: 'string' } },
        'life.get_record': { id: { type: 'string' }, sections: { type: 'array', items: { type: 'string' } } },
        'health.trend': { metric_key: { type: 'string' }, from: { type: 'string' }, to: { type: 'string' }, limit: { type: 'integer' } },
      };
      res.end(JSON.stringify({ capabilities: Object.entries(properties).map(([name, properties]) => ({ name, description: name,
        input_schema: { type: 'object', properties, additionalProperties: false } })) }));
      return;
    }
    if (req.method === 'GET' && url.pathname === '/api/money/import-files/file_fixture') {
      res.end(JSON.stringify({file_id:'file_fixture',asset_version_id:'asset_fixture',sha256:'0'.repeat(64),source_name:'十二月账单.csv',
        revision:1,status:'completed',total:1,confirmed:1,pending:0,ignored:0,pending_reasons:[],batches:[],created_at:'2026-12-01T00:00:00Z'}));
      return;
    }
    if (req.method === 'GET' && url.pathname === '/api/health/episodes' && url.searchParams.get('id') === 'episode_fixture') {
      res.end(JSON.stringify({items:[{id:'episode_fixture',revision:2,title:'晨间记录',started_on:'2026-11-30',time_zone:'Asia/Shanghai',
        started_at:null,ended_at:null,ended_on:null,points:[],note:null,duration_minutes:null}],next_offset:null}));
      return;
    }
    if (req.method === 'GET' && url.pathname === '/api/travel/records/day_plan/day_fixture' && url.searchParams.get('trip_id') === 'trip_fixture') {
      res.end(JSON.stringify({kind:'day_plan',trip_id:'trip_fixture',record:{id:'day_fixture',trip_id:'trip_fixture',
        plan_date:'2026-12-01',items:[],revision:2,created_at:'2026-11-30T00:00:00Z'}}));
      return;
    }
    if (req.method === 'GET' && url.pathname === '/api/life/kitchen-records/food_stock_lot/stock_fixture') {
      res.end(JSON.stringify({kind:'food_stock_lot',record:{id:'stock_fixture',name:'冰箱里的青豆',quantity:'0.75',unit:'kg',
        expires_on:'2026-12-03',note:null,revision:2}}));
      return;
    }
    if (req.method === 'GET' && url.pathname === '/api/health' && (
        url.searchParams.get('id') === 'plan_fixture' && url.searchParams.get('limit') === '1' ||
        url.searchParams.get('q') === 'workout_plan' && url.searchParams.get('limit') === '6')) {
      res.end(JSON.stringify({items:[{id:'plan_fixture',kind:'workout_plan',title:'周末训练',supporting:null,happened_on:null,
        state:'active',revision:1,record_id:null,amount:null,currency:null,workout_plan:{schedule:{},detail:null}}],
        next_cursor:null,as_of:'2026-11-30T00:00:00Z'}));
      return;
    }
    if (req.method === 'GET' && url.pathname === '/api/money/return-cases' && url.searchParams.get('case_id') === 'case_fixture' && url.searchParams.get('limit') === '1') {
      res.end(JSON.stringify({items:[{id:'case_fixture',purchase_item_id:'item_fixture',record_id:'record_fixture',name:'书包',
        revision:2,currency:'CNY',expected_amount:'30.00',received:'10.00',remaining:'20.00',returned_on:null,note:null,refunds:[]}],
        next_offset:null}));
      return;
    }
    if (req.method === 'GET' && url.pathname === '/api/life/owned-items' && url.searchParams.get('limit') === '1') {
      const stamp = '2026-11-24T00:00:00Z';
      const item = { id: 'owned_fixture', name: '相机', ownership_state: 'owned', location: null, location_path: null,
        started_on: null, warranty_ends_on: null, return_by: null, purchase_item_id: null, revision: 2, created_at: stamp,
        updated_at: stamp, purchase: null, documents: [], events: [{id:'event_fixture',event_kind:'repair',
          occurred_on:'2026-11-24',note:'已更换快门',revision:1,created_at:stamp,document_library_item_id:null,document_library_revision:null}] };
      res.end(JSON.stringify({items:url.searchParams.get('id') === item.id ? [item] : [], as_of:stamp}));
      return;
    }
    if (req.method === 'GET' && url.pathname === '/api/meals') {
      res.end(JSON.stringify({ items: [{ id: 'meal_fixture', occurred_on: '2026-01-01', occurred_at: null, time_zone: 'Asia/Shanghai',
        meal_type: 'lunch', note: null, revision: 1, items: [food], payments: [], source_ids: [] }],
        next_cursor: null, as_of: '2026-01-01T12:00:00Z' }));
      return;
    }
    if (req.method === 'GET' && url.pathname === '/api/life/records/meal_fixture' && url.searchParams.get('sections') === 'meal') {
      res.end(JSON.stringify({ kind: 'meal', meal_id: 'meal_fixture', occurred_on: '2026-01-01', meal_type: 'lunch',
        note: '午休时吃的合成午餐', items: [{ ...food, position: 0, meal_id: 'meal_fixture', evidence_note: null }], state: 'active' }));
      return;
    }
    if (req.method === 'GET' && url.pathname === '/api/health/trend' && url.searchParams.get('metric_key') === 'weight') {
      const from = url.searchParams.get('from'), to = url.searchParams.get('to');
      const points = [from, to].map((day, i) => ({ id: 'weight_fixture_' + i, occurred_on: day, occurred_at: null,
        value: i ? '62.5' : '63', unit: 'kg', source_kind: 'manual', revision: 1 }));
      res.end(JSON.stringify({ metric_key: 'weight', points, coverage: { from, to, points: 2, truncated: false }, as_of: new Date().toISOString() }));
      return;
    }
    if (req.method !== 'POST' || req.url !== '/api/assets') { res.writeHead(404); res.end(); return; }
    const chunks = []; for await (const chunk of req) chunks.push(Buffer.from(chunk));
    const bytes = Buffer.concat(chunks), sha256 = createHash('sha256').update(bytes).digest('hex');
    res.end(JSON.stringify({ protocol: 'shadow.asset', asset_id: `asset_${sha256.slice(0,24)}`, asset_version_id: `assetv_${sha256.slice(0,24)}`, sha256, bytes: bytes.length, media_type: req.headers['content-type'] }));
  });
  await new Promise(resolve => lifeServer.listen(0, '127.0.0.1', resolve));
  const file = join(root, 'life.json');
  await writeFile(file, JSON.stringify({ api: `http://127.0.0.1:${lifeServer.address().port}`, token: 'synthetic-fixture', mediaRoots: [join(root, 'media')] }));
  config.life = { command: join(resolve(process.argv[3]), 'skills/life-operator/scripts/life'), args: ['--config', file] };
  life = new LifeClient(config.life);
  await life.connect();
}
const store = new Store(join(root, 'state.sqlite'));
const runtime = new Runtime({ store, memory: new Memory(store), config,
  speech: process.argv[4] === 'mobile' ? () => ({ synthesize: async () => ({ bytes: Buffer.concat([Buffer.from('ID3'), Buffer.alloc(200)]), type: 'audio/mpeg' }) }) : undefined,
  driver: { availableTools: () => [], run: async (context, tools, _prompt, options) => {
    if (context.kind === 'chat') {
      const card = tools.find(tool => tool.name === 'companion_resource_card');
      if (card && context.sourceIds?.some(id => store.get('sources', id)?.text === '把我的训练计划发给我')) {
        const records = await card.execute({action:'list',kind:'life.workout_plan'});
        const match = records.items?.find(row => row.title === '周末训练');
        if (match) {
          const detail = await card.execute({action:'attach',choice:match.choice});
          if (detail.title) return {state:'completed',text:'这是计划：' + detail.title};
        }
      }
      if (card && context.sourceIds?.some(id => store.get('sources', id)?.resourceRef)) {
        const detail = await card.execute({ action: 'attach', choice: 1 });
        if (detail.title) return { state: 'completed', text: '已读到' + detail.title };
      }
      return { state: 'completed', text: 'synthetic Losna reply' };
    }
    await mkdir(options.workspace.directory, { recursive: true });
    await writeFile(join(options.workspace.directory, 'report.txt'), 'synthetic artifact content');
    await tools.find(tool => tool.name === 'companion_finish').execute({ state: 'completed', summary: 'synthetic work finished', artifacts: ['report.txt'] });
    return { state: 'completed', pendingJobs: [], steps: 1 };
  } },
  media: life ? new Media(join(root, 'media'), { saveImage: async () => ({ id: 'synthetic-model-image' }) }, []) : undefined,
  broker: { life: life ?? { connect: async () => [] }, close: async () => life?.close() }, qq: { close: async () => {} },
});
store.put('sources', { id: 'fixture-evidence', person: 'owner', text: 'synthetic work request', state: 'processed' });
if (process.argv[4] === 'agenda') {
  const now = Date.parse('2026-12-12T23:30:00+08:00');
  runtime.now = runtime.reminders.services.now = () => now;
  for (const [minutes, title] of [[5, '合成出行提醒'], [30, '次日提醒']]) {
    runtime.reminders.manage('owner', { action: 'create', title, text: '仅供日程协议测试',
      schedule: { kind: 'once', at: new Date(now + minutes * 60000).toISOString() } },
      { entryId: 'losna', sourceIds: ['fixture-evidence'] });
  }
}
if (life) {
  const garden = { person: 'owner', ...runtime.origin([], { entryId: 'losna' }), projectId: 'garden' };
  store.put('sources', { ...garden, id: 'garden-note', text: '把今天的旅行笔记整理成草稿', state: 'processed', receivedAt: 1 });
  store.put('work', { ...garden, id: 'garden-work', goal: '整理旅行笔记', result: '已归纳三段素材', state: 'completed', sourceIds: ['garden-note'] });
}
store.put('work', { id: 'fixture-work', person: 'owner', entryId: 'losna', domain: 'general', workspace: 'scratch',
  goal: 'synthetic report', state: 'waiting', paused: true, sourceIds: ['fixture-evidence'], plan: [{ content: 'write report', status: 'pending' }] });
if (process.argv[4] === 'browser') {
  const context={person:'owner',kind:'work',workId:'fixture-work'};
  const opened=await runtime.browser.command(context,{action:'open',url:config.browser.allowedOrigins[0],commandId:'fixture-open-page'});
  await runtime.browser.command(context,{action:'handoff',sessionId:opened.sessionId,commandId:'fixture-handoff-page'});
  runtime.memory.save('owner',{text:'合成浏览器来源'},['fixture-evidence']);
}
if (['commitments','commitment-page'].includes(process.argv[4])) {
  const source = store.get('sources', 'fixture-evidence');
  store.put('sources', { ...source, ...runtime.origin([], { entryId: 'losna' }), receivedAt: Date.now() });
  runtime.continuity.manage(runtime.context('owner', ['fixture-evidence'], 'chat'), {
    action: 'create', goal: '合成长期阅读目标', workId: 'fixture-work', completion: 'user_judgment',
  });
  runtime.memory.save('owner', { text: '合成持续事项来源' }, ['fixture-evidence']);
}
if (process.argv[4] === 'commitment-page') {
  const seed=store.all('commitments')[0];
  for(let i=0;i<123;i++)store.put('commitments',{...seed,id:`browse-${i}`,goal:`合成持续目标 ${i}`,result:'完整结果 100% _ +'});
}
if (process.argv[4] === 'mobile') {
  config.mobile = { enabled: true, voice: true };
  config.voice = { ...config.voice, enabled: true, command: '/synthetic/unused' };
}
if (process.argv[4] === 'growth') {
  const now = Date.now(), persona = runtime.personas.resolve('losna');
  const source = store.put('sources', { id: 'growth-habit-source', person: 'owner', ...runtime.origin([], { entryId: 'losna' }),
    text: '以后回复简短一点。', receivedAt: now, occurredAt: new Date(now).toISOString(), state: 'processed' });
  runtime.behavior.observe(source);
  store.put('sources', { ...source, id: 'growth-reading-source', text: '合成阅读依据' });
  const reading = { id: 'synthetic-reading', kind: 'reading', automatic: false, person: 'owner', entryId: 'losna', personaId: persona.id,
    basePersonaId: persona.baseId, sourceIds: ['growth-reading-source'], epoch: store.epoch('owner'),
    title: '合成现场录音', url: 'https://example.com/reading', text: '合成材料记下了一段现场留白。', summary: '合成阅读摘要',
    contentHash: 'synthetic-content', state: 'completed', createdAt: now };
  store.put('readings', reading);
  const { saveReadingView } = await moduleAt('src/reading-views.js');
  saveReadingView(store, runtime.memory, reading, { topic: '现场留白', opinion: '我更喜欢保留一小段留白', evidenceQuote: reading.text }, now);
  runtime.memory.save('owner', { text: '合成阅读来源' }, ['growth-reading-source']);
}
if (process.argv[4] === 'works') {
  runtime.memory.save('owner', { text: 'synthetic work evidence' }, ['fixture-evidence']);
  store.put('work', { id: 'question', person: 'owner', entryId: 'losna', goal: '选择日期', state: 'waiting',
    waitingReason: 'needs_input', wait: { kind: 'user_input', reason: '哪一天？' }, createdAt: 1,
    outcomeStatus: 'partial', nativeActivity: { jobs: { completed: 1 } }, sourceIds: ['fixture-evidence'] });
  store.put('work_runs', { id: 'question-run', workId: 'question', person: 'owner', requestRevision: 1,
    startedAt: 5, finishedAt: 105, steps: 2, state: 'waiting', outcomeStatus: 'partial', sourceIds: ['fixture-evidence'] });
  for (let n = 0; n < 123; n++) store.put('work', { id: `synthetic-work-${n}`, person: 'owner', entryId: 'losna',
    goal: `合成资料 ${n}`, result: '完整报告 100% _ +', state: 'completed', sourceIds: ['fixture-evidence'] });
}
if (process.argv[4] === 'memories') {
  for (let n = 0; n < 123; n++) {
    const id = `memory-source-${n}`;
    store.put('sources', { id, person: 'owner', text: `synthetic memory evidence ${n}`, state: 'processed' });
    runtime.memory.save('owner', { text: `合成茶饮偏好 ${n}`, kind: 'preference' }, [id]);
  }
}
let mobileHandler;
if (process.argv[4] === 'mobile') {
  store.put('outbox', { id: 'mobile-reply', person: 'owner', entryId: 'losna', sourceIds: [], state: 'sent', epoch: 0, text: 'synthetic spoken reply', sentAt: Date.now() });
  const { installAdmin } = await moduleAt('src/admin.js');
  const admit = req => {
    if (req.headers.authorization !== 'Bearer synthetic-owner') return { rejection: 401 };
    // Consume only the fixture owner credential. Losna validates device tokens itself.
    delete req.headers.authorization;
    return { peer: { principal: { kind: 'owner' } } };
  };
  installAdmin({ webServer: { register: route => { mobileHandler = route.handler; return () => {}; }, tapIndex: () => () => {} },
    connection: { admit, requestRejection: req => admit(req).rejection ?? null } }, runtime, {});
}
const server = createServer(async (req, res) => {
  try {
    if (mobileHandler) { await mobileHandler(req, res); return; }
    const url = new URL(req.url, 'http://localhost');
    if (!url.pathname.startsWith('/losna/agent/')) { res.writeHead(404); res.end(); return; }
    await handleProduct(runtime.product, req, res, url.pathname.slice('/losna'.length), url.searchParams);
    if (!['commitments','commitment-page','browser'].includes(process.argv[4]) && req.method === 'POST' && url.pathname.endsWith('/commands')) runtime.runWork('fixture-work').catch(() => {});
  } catch { res.writeHead(500); res.end(); }
});
server.listen(0, '127.0.0.1', () => process.stdout.write(`http://127.0.0.1:${server.address().port}/\n`));
let closing = false;
async function close() {
  if (closing) return; closing = true;
  server.close(); lifeServer?.close(); browserServer?.close(); await runtime.close(); store.close(); await rm(root, { recursive: true, force: true });
  process.exit(0);
}
process.on('SIGTERM', close);
process.stdin.resume(); process.stdin.on('end', close);
