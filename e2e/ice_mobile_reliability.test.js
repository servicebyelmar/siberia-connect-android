// Run from the repository root: node e2e/ice_mobile_reliability.test.js
// Requires Playwright + Chromium. All network and SCNative responses are local fixtures.
'use strict';
const fs = require('node:fs');
const assert = require('node:assert/strict');
const { chromium } = require('playwright');
const html = fs.readFileSync(process.argv[2] || 'V2rayNG/app/src/icetest/assets/ice/index.html', 'utf8');
const URL_BASE = 'https://mobile.invalid/sc-ice/';
const nodes = [
  {guid:'auto',auto:true,selected:true,name:'Автовыбор'},
  {guid:'nl',name:'🇳🇱 Буран · Основной',ping:65},
  {guid:'fi',name:'🇫🇮 Ледокол · Основной',ping:71},
  {guid:'kz',name:'🇰🇿 Ирбис · Южный',ping:18}
];
const tests = [];
function test(title, opts, run) { tests.push({title, opts, run}); }
function mock(init) {
  window.mock = init;
  const m = window.mock;
  m.calls = [];
  if (m.loggedIn) localStorage.setItem('sc_tok','local-fixture');
  window.SCNative = {
    account:()=>m.account, loggedIn:()=>m.loggedIn, hasSub:()=>m.nodes.length>0,
    servers:()=>m.badBody || JSON.stringify(m.nodes),
    subStatus:()=>JSON.stringify({state:m.loading?'loading':'idle'}),
    vpnState:()=>m.state, stats:()=>JSON.stringify({since:Date.now()-4000, now:Date.now()}),
    connect:()=>m.calls.push('connect'), disconnect:()=>m.calls.push('disconnect'),
    openCabinet:id=>m.calls.push('cab:'+id), retrySub:()=>m.calls.push('retry'),
    redeemDialog:()=>m.calls.push('redeem'), pingAll:()=>{}, haptic:()=>{},
    select:id=>{ m.calls.push('select:'+id); m.nodes.forEach(x=>{x.selected=x.guid===id;}); },
    subUrl:()=>m.hasKey?'local-fixture':'', setSub:()=>m.calls.push('update')
  };
}
async function event(p, ev) { await p.evaluate(e=>window.scNative(e), ev); }
const text = (p,id)=>p.locator('#'+id).textContent();
const calls = p=>p.evaluate(()=>window.mock.calls);
test('new login: both code and cabinet are actionable', {loggedIn:false,nodes:[]}, async p=>{
  await p.locator('[data-a="redeem"]:visible').tap();
  await p.locator('[data-a="cab-profile"]').tap();
  assert.deepEqual(await calls(p),['redeem','cab:profile']);
});
test('expired: subscription plans open, no charge', {account:'expired'}, async p=>{
  await p.locator('[data-a="cab-plans"]:visible').tap();
  await p.locator('#s-settings.on [data-a="pick"]').waitFor({state:'visible'});
  assert.deepEqual(await calls(p),[]);
});
test('single legitimate node remains usable; plans action works', {nodes:[nodes[3]]}, async p=>{
  await p.locator('#srvRow').tap();
  assert.match(await text(p,'s-servers'),/Ирбис – Южный/);
  await p.locator('[data-a="cab-plans"]:visible').tap();
  assert.equal(await p.locator('#s-settings.on h1').textContent(),'Тарифы и оплата');
});
test('denial: support action works; no background subscription retry', {account:'device_limit',hasKey:true}, async p=>{
  await event(p,{type:'state',state:'error',error:'Лимит устройств'});
  await p.clock.runFor(500);
  assert.deepEqual(await calls(p),[]);
  await p.locator('[data-a="cab-support"]').tap();
  assert.equal(await p.locator('#s-settings.on h1').textContent(),'Поддержка');
});
test('transient error retains account restriction and clears it only on a fresh active state', {account:'blocked'}, async p=>{
  await event(p,{type:'sub',ok:false,error:'503'});
  assert.match(await text(p,'notice'),/Доступ заблокирован/);
  await event(p,{type:'account',state:'active'});
  assert.equal(await text(p,'notice'),'');
});
test('loading → error → retry → receipt of the full list', {nodes:[],loading:true}, async p=>{
  await p.locator('#cta').tap();
  assert.deepEqual(await calls(p),[]);
  await event(p,{type:'subLoad',state:'error',error:'Ошибка связи'});
  await p.locator('[data-a=retrySub]').tap();
  assert.deepEqual(await calls(p),['retry']);
  await p.evaluate(ns=>{window.mock.nodes=ns;},nodes);
  await event(p,{type:'subLoad',state:'idle'});
  await p.locator('#srvRow').tap();
  const t=await text(p,'s-servers');
  for(const name of ['Нидерланды','Финляндия','Казахстан','Ирбис – Южный']) assert.ok(t.includes(name),name);
});
test('malformed bridge reply does not erase the last good list; explicit [] does', {}, async p=>{
  await p.evaluate(()=>{window.mock.badBody='{';});
  await event(p,{type:'pings'});
  assert.match(await text(p,'srvRow'),/Автовыбор/);
  await p.evaluate(()=>{window.mock.badBody='[]';});
  await event(p,{type:'pings'});
  assert.match(await text(p,'srvRow'),/Серверов пока нет/);
});
test('multiple nodes: switch within Kazakhstan by GUID, not country or list position', {
  nodes:[{...nodes[3],selected:true},{guid:'kz-backup',name:'🇰🇿 Ирбис · Резерв',ping:45},nodes[1]]
}, async p=>{
  await p.locator('#srvRow').tap();
  await p.locator('[data-grp="KZ"]').tap();
  const backup=p.locator('.nodes [data-pick="kz-backup"]');
  assert.match(await backup.textContent(),/Резерв/);
  await backup.press('Enter');
  assert.deepEqual(await calls(p),['select:kz-backup']);
  assert.match(await text(p,'srvRow'),/Резерв/);
  assert.ok(await p.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth));
});
test('reloading the entry point mid-connect does not immediately time out', {state:'connecting'}, async p=>{
  assert.ok(await p.evaluate(()=>window.__ice.S.connAt>0));
  await p.clock.runFor(2000);
  assert.equal(await text(p,'stTitle'),'Подключение…');
  await p.clock.runFor(45000);
  assert.equal(await text(p,'stTitle'),'Ошибка подключения');
});
test('switch: old running flag cannot confirm new node before a native success event', {
  state:'on',nodes:[{...nodes[1],selected:true,active:true},nodes[3]]
}, async p=>{
  await p.locator('#srvRow').tap();
  await p.locator('[data-pick="kz"]').tap();
  await p.clock.runFor(3000);
  assert.equal(await text(p,'stTitle'),'Переключаю узел…');
  await p.evaluate(()=>window.mock.nodes.forEach(x=>{x.active=x.guid==='kz';}));
  await event(p,{type:'state',state:'on'});
  assert.equal(await text(p,'stTitle'),'Подключено');
  assert.match(await text(p,'srvRow'),/Казахстан/);
  await p.locator('#cta').tap();
  assert.equal(await text(p,'stTitle'),'Отключено');
  assert.deepEqual(await calls(p),['select:kz','disconnect']);
});
test('resume while still connected picks up a different native active node', {
  state:'on',nodes:[{...nodes[1],selected:true,active:true},nodes[3]]
}, async p=>{
  await p.evaluate(()=>{
    window.mock.nodes.forEach(x=>{x.selected=x.active=x.guid==='kz';});
    window.dispatchEvent(new Event('focus'));
  });
  assert.match(await text(p,'srvRow'),/Казахстан/);
});
test('explicit rejection is not a valid server, is not silently retried and can recover', {nodes:[],hasKey:true}, async p=>{
  await event(p,{type:'sub',ok:false,denied:true});
  await event(p,{type:'state',state:'error',error:'Отказ'});
  await p.clock.runFor(500);
  assert.match(await text(p,'notice'),/Сервер не принял ключ/);
  assert.deepEqual(await calls(p),[]);
  await p.evaluate(ns=>{window.mock.nodes=ns;},nodes);
  await event(p,{type:'sub',ok:true,count:3});
  assert.equal(await text(p,'notice'),'');
  assert.match(await text(p,'srvRow'),/Автовыбор/);
});
test('single device restriction is not erased by a stale subscription success', {account:'device_locked'}, async p=>{
  await event(p,{type:'sub',ok:true,count:3});
  assert.match(await text(p,'notice'),/Ключ привязан/);
  await p.locator('[data-a="cab-support"]').tap();
  assert.equal(await p.locator('#s-settings.on h1').textContent(),'Поддержка');
});
test('switching from automatic mode to the same active GUID does not wait for a restart', {
  state:'on',nodes:[nodes[0],nodes[1],{...nodes[3],active:true}]
}, async p=>{
  await p.locator('#srvRow').tap();
  await p.locator('[data-pick="kz"]').tap();
  assert.equal(await text(p,'stTitle'),'Подключено');
  assert.match(await text(p,'srvRow'),/Ручной выбор/);
  assert.deepEqual(await calls(p),['select:kz']);
});
test('plan loading: server error → visible retry → recovered plans', {account:'expired'}, async p=>{
  await p.route('https://mobile.invalid/app/api/me', r=>r.fulfill({status:503,body:'{}'}), {times:1});
  await p.locator('[data-a="cab-plans"]:visible').tap();
  await p.locator('[data-a="retryPlans"]').tap();
  await p.locator('#s-settings.on [data-a="pick"]').waitFor({state:'visible'});
  assert.deepEqual(await calls(p),[]);
});
test('no account session: plans action delegates to the existing cabinet entry', {loggedIn:false,nodes:[nodes[1]]}, async p=>{
  await p.locator('#srvRow').tap();
  await p.locator('[data-a="cab-plans"]:visible').tap();
  assert.deepEqual(await calls(p),['cab:plans']);
});

test('relogin gives a new login action and no background update', {account:'relogin',hasKey:true}, async p=>{
  await p.clock.runFor(2800);
  assert.deepEqual(await calls(p),[]);
  assert.match(await text(p,'notice'),/Войти|Войдите|Вход/);
  assert.equal(await p.locator('#cta').getAttribute('aria-label'),'Войти');
  await p.locator('#cta').tap();
  assert.deepEqual(await calls(p),['redeem']);
});
test('expiry while connected suppresses stale active status and stops the connection', {state:'on',hasKey:true}, async p=>{
  await event(p,{type:'account',state:'expired'});
  await event(p,{type:'state',state:'on'});
  await p.clock.runFor(1100);
  assert.notEqual(await text(p,'stTitle'),'Подключено');
  assert.match(await text(p,'notice'),/Подписка закончилась/);
  assert.ok((await calls(p)).includes('disconnect'));
});
test('refused refresh while connected does not show both denial and success', {state:'on',hasKey:true}, async p=>{
  await p.evaluate(()=>{window.mock.nodes=[];});
  await event(p,{type:'subLoad',state:'error',error:'temporary'});
  await event(p,{type:'sub',ok:false,denied:true});
  await p.clock.runFor(1100);
  assert.notEqual(await text(p,'stTitle'),'Подключено');
  assert.match(await text(p,'notice'),/Сервер не принял ключ/);
  assert.ok((await calls(p)).includes('disconnect'));
});
test('late on, transient error and resume cannot override an explicit device restriction', {state:'on',hasKey:true}, async p=>{
  await event(p,{type:'account',state:'device_limit'});
  await event(p,{type:'account',state:'error'});
  await event(p,{type:'state',state:'connecting'});
  await p.evaluate(()=>window.dispatchEvent(new Event('focus')));
  await p.clock.runFor(2700);
  assert.equal(await text(p,'stTitle'),'Отключение…');
  assert.match(await text(p,'notice'),/лимит устройств/);
  assert.deepEqual(await calls(p),['disconnect']);
  await p.evaluate(()=>{window.mock.state='off';});
  await p.clock.runFor(1200);
  assert.equal(await text(p,'stTitle'),'Отключено');
  await event(p,{type:'account',state:'active'});
  await event(p,{type:'state',state:'on'});
  assert.equal(await text(p,'stTitle'),'Подключено');
  assert.equal(await text(p,'notice'),'');
});
test('reopening with a restricted account never renders success from a stale on flag', {account:'expired',state:'on'}, async p=>{
  assert.equal(await text(p,'stTitle'),'Отключение…');
  await p.clock.runFor(2100);
  assert.deepEqual(await calls(p),['disconnect']);
  assert.equal(await text(p,'timer'),'');
});
test('denial after a temporary account error wins over the previous running flag', {account:'error',state:'on'}, async p=>{
  await event(p,{type:'sub',ok:false,denied:true});
  assert.equal(await text(p,'stTitle'),'Отключение…');
  assert.match(await text(p,'notice'),/Сервер не принял ключ/);
  assert.deepEqual(await calls(p),['disconnect']);
});
test('active account survives a 503 without disconnect', {state:'on',hasKey:true}, async p=>{
  await event(p,{type:'sub',ok:false,error:'503'});
  await p.clock.runFor(1100);
  assert.equal(await text(p,'stTitle'),'Подключено');
  assert.deepEqual(await calls(p),[]);
});
(async()=>{
  const browser=await chromium.launch({executablePath:process.env.CHROMIUM || undefined});
  let failed=0;
  try {
    for(const {title,opts,run} of tests) {
      const p=await browser.newPage({viewport:{width:320,height:640},hasTouch:true,serviceWorkers:'block'});
      p.setDefaultTimeout(1800);
      const errors=[];
      p.on('pageerror',e=>errors.push(e.message));
      await p.route('**/*',route=>{
        const url=route.request().url();
        if(url===URL_BASE) return route.fulfill({contentType:'text/html; charset=utf-8',body:html});
        if(url==='https://mobile.invalid/app/api/me')
          return route.fulfill({json:{ok:true,status:'active',plans:[{code:'m',name:'Тест',days:30,rub:1}]}});
        if(url==='https://mobile.invalid/app/season.json') return route.fulfill({json:{on:false}});
        if(!url.startsWith(URL_BASE)) errors.push('unexpected non-asset request');
        return route.abort();
      });
      await p.clock.install({time:new Date('2026-01-01T00:00:00Z')});
      await p.clock.pauseAt(new Date('2026-01-01T00:01:00Z'));
      await p.addInitScript(mock,{nodes,loggedIn:true,account:'active',state:'off',...opts});
      try {
        await p.goto(URL_BASE);
        await run(p);
        assert.deepEqual(errors,[]);
        console.log('PASS',title);
      } catch(e) { ++failed; console.error('FAIL',title,e.message); }
      finally { await p.close(); }
    }
  } finally { await browser.close(); }
  console.log((tests.length-failed)+'/'+tests.length+' browser scenarios passed');
  if(failed) process.exitCode=1;
})().catch(err=>{ console.error(err); process.exitCode=1; });
