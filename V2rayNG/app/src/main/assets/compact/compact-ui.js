/* Siberia Connect для Windows 1.4.0: компактное окно 360×640 — «всё на одном экране».
   Скрипт добавляется к Bridge.js и перекраивает страницу кабинета только внутри приложения:
   своя верхняя полоса (перетаскивание + ×), нижняя навигация VPN / Настройки / Профиль,
   главный экран без прокрутки, вкладка «Настройки», реферальная карточка внутри «Профиля». */
(function () {
  var PLAT = "";
  try { PLAT = (typeof window.SCNative.platform === "function") ? String(window.SCNative.platform() || "") : String((window.SCNative && window.SCNative.platform) || ""); } catch (e) {}
  var ANDROID = PLAT === "android";
  /* native_v171: на Android не запускаем Windows-обвязку (sc-frost-pattern, sc-top, sc-nav — чужой прямоугольный слой),
     а даём свой компактный слой: фон #0B0D10, шапка 60 dp, низкая карточка сервера, кнопка в первом экране,
     сохранение флага сервера при loading/смене VPN state/перерисовке и сигнал uiReady для скрытия skeleton. */
  if (ANDROID && window.SCNative) {
    try {
      var ast = document.createElement("style");
      ast.id = "sc-android-native-css";
      ast.textContent = [
        'html.native,html.native body{background:#0B0D10!important}',
        'html.native .aurora,html.native .snow,html.native .nxstars,html.native .sc-frost-pattern,html.native .sc-top,html.native .sc-nav{display:none!important}',
        'html.native .wrap{background:#0B0D10!important;margin:0!important;padding:0 10px 86px!important;max-width:none!important}',
        'html.native #s-home{padding:0!important;margin:0!important;max-width:none!important}',
        'html.native #s-home .nxhero,html.native #s-home .nxpic{display:none!important}',
        'html.native #s-home .nxh{min-height:0!important;height:auto!important;padding-top:0!important}',
        'html.native #s-home .nxtop{min-height:60px!important;max-height:64px!important;align-items:center!important}',
        'html.native #s-home .nxbrand b{font-size:15px!important}',
        'html.native #s-home .nxbrand .nxwm{width:108px!important}',
        'html.native #s-home .nxstage{flex:0 0 auto!important;justify-content:flex-start!important;padding:4px 0 2px!important}',
        'html.native #s-home .nxf{width:min(48vw,190px)!important;aspect-ratio:1;margin:2px auto 6px!important}',
        'html.native #s-home .nxs{font-size:22px!important;line-height:1.15}',
        'html.native #s-home .nxsub{font-size:12px!important;margin-top:2px!important}',
        'html.native #s-home .nxstats{margin-top:4px!important;gap:6px!important;opacity:1!important}',
        'html.native #s-home .nxstats div{padding:7px 8px!important;border-radius:13px!important}',
        'html.native #s-home .nxstats small{font-size:9px!important}',
        'html.native #s-home .nxstats b{font-size:12px!important;margin-top:2px!important}',
        'html.native #s-home .nxsrv{min-height:50px!important;margin-top:6px!important;padding:8px 12px!important;border-radius:14px!important;gap:10px!important}',
        'html.native #s-home .nxflag{width:32px!important;height:32px!important;font-size:18px!important}',
        'html.native #s-home .nxcta{margin-top:10px!important;min-height:48px}',
        'html.native #s-home .nxft{margin:10px 0 2px!important}',
        'html.native .nav{bottom:8px!important;left:10px!important;right:10px!important;padding:6px!important}',
        'html.native .sc-x{display:none!important}'
      ].join('\n');
      (document.head || document.documentElement).appendChild(ast);
    } catch (e) {}
    var lastFlag = '';
    try { lastFlag = sessionStorage.getItem('sc_last_flag') || ''; } catch (e) {}
    function pickFlag() {
      try {
        var l = (typeof window.nvServers === 'function' ? window.nvServers() : []) || [];
        var x = l.filter(function (z) { return z && z.selected; })[0] || l[0];
        var m = x && String(x.name || '').match(/^\s*((?:[\u{1F1E6}-\u{1F1FF}]){2})/u);
        return m ? m[1] : '';
      } catch (e) { return ''; }
    }
    function fixFlag() {
      var el = document.getElementById('nxflag');
      var f = pickFlag();
      if (f) { lastFlag = f; try { sessionStorage.setItem('sc_last_flag', f); } catch (e) {} }
      if (!el) return;
      var cur = (el.textContent || '').trim();
      if ((!cur || cur === '🌍') && lastFlag) el.textContent = lastFlag;
      else if (!cur && f) el.textContent = f;
    }
    window.__scFixFlag = fixFlag;
    function hook() {
      try {
        if (typeof window.nxDraw === 'function' && !window.__scNxDrawHook) {
          var orig = window.nxDraw;
          window.nxDraw = function () { var r = orig.apply(this, arguments); fixFlag(); return r; };
          window.__scNxDrawHook = 1;
        }
      } catch (e) {}
      fixFlag();
    }
    function ready() {
      try { if (window.SCNative && window.SCNative.uiReady) window.SCNative.uiReady(); } catch (e) {}
    }
    function start() {
      hook();
      var timer = setInterval(function () { hook(); fixFlag(); }, 500);
      setTimeout(function () { clearInterval(timer); fixFlag(); }, 15000);
      try {
        new MutationObserver(function () { hook(); }).observe(document.body, { subtree: true, childList: true, characterData: true });
      } catch (e) {}
      window.addEventListener('resize', function () { setTimeout(fixFlag, 60); }, { passive: true });
      requestAnimationFrame(function () {
        requestAnimationFrame(function () {
          fixFlag();
          var t = document.querySelector('#s-home .nxsrv') || document.getElementById('s-home');
          if (t) t.getBoundingClientRect();
          setTimeout(ready, 60);
        });
      });
    }
    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start); else start();
    return;
  }
  if (window.top !== window || !window.SCNative || (PLAT !== 'windows' && PLAT !== 'android') || location.protocol !== 'https:') return;
  window.__scCompact = 1;
  try { if (localStorage.getItem('sc_snow') === '0') document.documentElement.classList.add('sc-nosnow'); } catch (e) {}
  window.__scReport = function (m) { try { window.chrome && window.chrome.webview && window.chrome.webview.postMessage(JSON.stringify({ cmd: 'uiError', args: [String(m)] })); } catch (e) {} };
  window.addEventListener('error', function (e) { window.__scReport('err: ' + (e.message || e.error) + ' @' + e.lineno + ':' + e.colno); });
  try { localStorage.setItem('win3', '0'); } catch (e) {}

  var CSS = [
    /* каркас окна */
    'html.win.scc,html.win.scc body{height:100vh;overflow:hidden!important;background:#060F2A}',
    'html.win.scc #wside,html.win.scc .nav,html.win.scc #apphead{display:none!important}',
    'html.win.scc .wrap{position:fixed;top:34px;bottom:58px;left:0;right:0;max-width:none;margin:0;padding:4px 14px 8px!important;overflow-x:hidden;overflow-y:auto;scrollbar-width:none}',
    'html.win.scc .wrap::-webkit-scrollbar{display:none}',
    'html.win.scc .wrap:has(#s-home.on),html.win.scc .wrap:has(#s-profile.on){overflow-y:hidden}',
    'html.win.scc.nonav .wrap{bottom:0;overflow-y:auto!important}',
    'html.win.scc .screen{max-width:none}',
    /* верхняя полоса: перетаскивание и × */
    '.sc-top{position:fixed;left:0;right:0;top:0;height:34px;z-index:10;display:flex;align-items:center;justify-content:center;padding:0 14px;-webkit-user-select:none;user-select:none}',
    '.sc-brand{font-style:normal;display:inline-flex;align-items:center;font-size:10.5px;letter-spacing:.08em;text-transform:none;color:#6F8DB0;font-weight:800}',
    '.sc-brand-mark{display:inline-grid;place-items:center;width:16px;height:16px;margin:0 1px;vertical-align:-3px;flex:none;border-radius:4px;overflow:hidden}',
    '.sc-brand-mark img{display:block;width:100%;height:100%;object-fit:cover}',
    '.sc-x{position:absolute;left:18px;top:8px;width:26px;height:26px;border:0;border-radius:50%;background:rgba(127,211,255,.08);color:#9FB8D6;font:inherit;font-size:18px;line-height:24px;text-align:center;cursor:pointer;padding:0;transition:background .2s,color .2s}',
    '.sc-x:hover{background:rgba(255,157,176,.22);color:#FF9DB0}',
    /* нижняя навигация */
    '.sc-nav{position:fixed;left:0;right:0;bottom:0;height:58px;z-index:10;display:grid;grid-template-columns:repeat(3,1fr);background:rgba(4,13,33,.97);border-top:1px solid rgba(159,184,214,.13)}',
    'html.win.nonav .sc-nav{display:none}',
    '.sc-nav button{display:flex;flex-direction:column;align-items:center;justify-content:center;gap:3px;border:0;background:transparent;color:#6F8DB0;font:inherit;font-size:11px;font-weight:650;cursor:pointer;padding:0;transition:color .2s}',
    '.sc-nav button svg{width:20px;height:20px}',
    '.sc-nav button:hover{color:#fff}',
    '.sc-nav button.on{color:#3DE0C2}',
    /* главный экран: ничего не прокручивается */
    'html.win.scc #s-home{max-width:none;height:100%}',
    'html.win.scc.nonav #s-home{height:auto;margin:0 auto;padding:18px}',
    'html.win.scc .wtop,html.win.scc .wdesc{display:none}',
    'html.win.scc #wupd:empty{display:none}',
    'html.win.scc #wupd{margin-bottom:6px}',
    'html.win.scc .wdash{display:flex;flex-direction:column;gap:0;height:100%}',
    'html.win.scc .wcenter{display:flex;flex-direction:column;align-items:stretch;flex:1 1 auto;min-height:0;text-align:center}',
    'html.win.scc .wcenter:before,html.win.scc .wcenter:after{content:"";flex:1 1 0;min-height:0}',
    'html.win.scc .wcenter:before{order:3}html.win.scc .wcenter:after{order:7}',
    'html.win.scc .wstats{order:1}html.win.scc .wsrv{order:2}html.win.scc .worbw{order:4}html.win.scc .wtitle{order:5}html.win.scc .wact{order:6}',
    /* три мини-плашки */
    'html.win.scc .wstats{max-width:none;gap:6px}',
    'html.win.scc .wstat{padding:8px 9px 9px;border-radius:12px;overflow:hidden}',
    'html.win.scc .wstat small{font-size:10px;gap:4px;overflow:hidden;white-space:nowrap}',
    'html.win.scc .wstat small svg{width:12px;height:12px;flex:none}',
    'html.win.scc .wstat:nth-child(1) small{font-size:0}',
    'html.win.scc .wstat:nth-child(1) small:after{content:"Время";font-size:10px}',
    'html.win.scc .wstat b{font-size:16px;margin-top:4px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}',
    'html.win.scc #wt2{font-size:0!important}',
    'html.win.scc #wt2:after{content:"∞";font-size:20px;line-height:16px;display:block}',
    /* выбор локации одной строкой */
    'html.win.scc .wsrv{max-width:none;margin-top:6px;padding:9px 12px;border-radius:13px;gap:10px}',
    'html.win.scc .wsrv small{display:none}',
    'html.win.scc .wsrv b{font-size:13px}',
    /* главная кнопка */
    'html.win.scc .worbw{width:min(250px,calc(100vh - 400px));height:min(250px,calc(100vh - 400px));aspect-ratio:auto;flex:none;margin:14px auto}',
    'html.win.scc .wtitle{font-size:22px;margin:0;line-height:1.2}',
    'html.win.scc .wact{margin:8px 0 0;min-height:0}',
    /* v-fix: «снежинка» не двигается при смене состояния (Connected/Connecting/Off).
       Кнопка жёстко центрируется внутри контейнера фиксированного размера (inset, а не flow/transform),
       место под заголовок и кнопки действий зарезервировано — высота группы не меняется,
       поэтому flex-распорки не сдвигают кнопку; полоса прокрутки не может «уехать» вбок. */
    'html.win.scc,html.win.scc body{overflow-x:hidden;scrollbar-gutter:stable both-edges}',
    'html.scc:has(#sc-auth.on:not(.hold)),html.scc:has(#sc-auth.on:not(.hold)) body{scrollbar-gutter:auto!important;background:#091729!important}',
    // Веб-кнопка Telegram остаётся доступна коду, но старый экран входа не рисуется.
    'html.win.scc #s-home:has(#lgbox){visibility:hidden}',
    'html.scc:has(#sc-auth.on:not(.hold)) :is(.sc-nav,#w3bar,.sc-upd){visibility:hidden}',
    /* корень бага: .wdash{align-items:start} + flex-колонка → .wcenter сжималась по ширине содержимого
       (заголовок/кнопки/таймер), и кнопка, центрированная в ней, «ехала» вправо при смене состояния */
    'html.win.scc .wdash{align-items:stretch;width:100%}',
    'html.win.scc .wcenter{align-items:center;align-self:stretch;width:100%;min-width:0}',
    'html.win.scc .wcenter>.wstats,html.win.scc .wcenter>.wsrv{align-self:stretch}',
    'html.win.scc .worbw{display:block;position:relative;align-self:center;margin-left:auto;margin-right:auto;contain:layout}',
    'html.win.scc .worb{position:absolute;inset:12%;width:auto;height:auto;margin:0;display:block}',
    'html.win.scc .worb>svg{position:absolute;inset:21%;width:58%;height:58%;transform-origin:50% 50%}',
    'html.win.scc .wtitle{height:27px;line-height:27px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;max-width:100%}',
    'html.win.scc .wact{height:40px;min-height:40px;margin:8px 0 0;align-items:center}',
    'html.win.scc .wact:empty{display:flex}',
    'html.win.scc .wact .wbtn{padding:9px 16px;font-size:13px}',
    /* «Мой IP» одной строкой под кнопкой */
    'html.win.scc .wright{display:block!important;padding:0!important;margin:0}',
    'html.win.scc .wright .wcard:not(:first-child){display:none}',
    'html.win.scc .wright .wcard{padding:9px 12px;border-radius:12px}',
    'html.win.scc .wright .wcard h4{display:none}',
    'html.win.scc .wip{margin:0;font-size:13px;font-weight:600;word-break:normal;display:flex;align-items:baseline;gap:6px;flex-wrap:wrap;justify-content:center}',
    'html.win.scc .wip small{display:inline!important;margin:0;font-size:12px;font-weight:500}',
    /* плашка «Доступно обновление» */
    '.sc-upd{display:none;position:fixed;left:14px;right:14px;top:38px;z-index:9;height:40px;align-items:center;gap:8px;padding:0 8px 0 12px;border:1px solid rgba(61,224,194,.35);border-radius:12px;background:linear-gradient(110deg,rgba(61,224,194,.16),rgba(127,211,255,.08));font-size:12.5px;font-weight:600}',
    '.sc-upd.on{display:flex}',
    '.sc-upd span{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}',
    '.sc-upd button{border:0;border-radius:9px;padding:6px 11px;font:inherit;font-weight:700;font-size:12px;cursor:pointer;color:#062138;background:#3DE0C2}',
    '.sc-upd button.g{background:transparent;color:#9FB8D6;font-weight:600;padding:6px 6px}',
    'html.win.scc.scu .wrap{top:84px}',
    'html.win.scc.scu .sc-set{top:84px}',
    /* вкладка «Настройки» */
    '.sc-set{display:none;position:fixed;left:0;right:0;top:34px;bottom:58px;z-index:8;padding:6px 14px 10px;overflow-y:auto;overflow-x:hidden;scrollbar-width:none;background:#060F2A}',
    '.sc-set::-webkit-scrollbar{display:none}',
    '.sc-set.on{display:block!important}',
    '.sc-set .scdis{opacity:.5;cursor:default}',
    '.sc-set .scft{margin-top:14px;text-align:center;font-size:11px;color:#6F8DB0}',
    /* «Профиль» на одном экране: карточка статуса и четыре плитки */
    'html.win.scc #s-profile{height:100%}',
    '.scp{height:100%;display:flex;flex-direction:column;gap:10px}',
    '.scp-top{padding:14px;border:1px solid rgba(127,211,255,.18);border-radius:18px;background:linear-gradient(145deg,rgba(21,46,86,.75),rgba(8,23,52,.8))}',
    '.scp-me{display:flex;align-items:center;gap:12px;min-width:0}',
    '.scp-me>div{min-width:0}',
    '.scp-ava{width:42px;height:42px;flex:none;border-radius:14px;display:grid;place-items:center;font-style:normal;font-weight:800;font-size:18px;color:#062138;background:linear-gradient(135deg,#3DE0C2,#7FD3FF)}',
    '.scp-me b{display:block;font-size:15px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}',
    '.scp-pill{display:inline-block;margin-top:3px;font-size:11px;font-weight:700;color:#3DE0C2}',
    '.scp-pill.bad{color:#FF9DB0}',
    '.scp-bar{height:6px;border-radius:6px;background:rgba(127,211,255,.12);overflow:hidden;margin:12px 0 6px}',
    '.scp-bar i{display:block;height:100%;background:linear-gradient(90deg,#3DE0C2,#7FD3FF)}',
    '.scp-until{display:flex;justify-content:space-between;gap:8px;font-size:12px;color:#9FB8D6}',
    '.scp-renew{width:100%;height:44px;margin-top:12px;border:0;border-radius:13px;font:inherit;font-weight:750;font-size:14.5px;color:#062138;background:linear-gradient(110deg,#3DE0C2,#8DEBD9);box-shadow:0 8px 24px rgba(61,224,194,.22);cursor:pointer}',
    '.scp-renew:hover{filter:brightness(1.06)}',
    '.scp-grid{flex:1;min-height:0;display:grid;grid-template-columns:1fr 1fr;grid-template-rows:1fr 1fr;gap:10px}',
    '.scp-tile{display:flex;flex-direction:column;justify-content:space-between;align-items:flex-start;padding:13px;border:1px solid rgba(159,184,214,.13);border-radius:16px;background:linear-gradient(145deg,rgba(17,39,78,.72),rgba(8,22,51,.72));color:#fff;font:inherit;text-align:left;cursor:pointer;min-width:0;overflow:hidden}',
    '.scp-tile:hover{border-color:rgba(127,211,255,.42)}',
    '.scp-tile.dis{opacity:.5;cursor:default}',
    '.scp-tile i{width:34px;height:34px;border-radius:11px;display:grid;place-items:center;background:rgba(127,211,255,.1);color:#7FD3FF}',
    '.scp-tile i svg{width:18px;height:18px}',
    '.scp-tile span{min-width:0;max-width:100%}',
    '.scp-tile b{display:block;font-size:14px}',
    '.scp-tile small{display:block;margin-top:2px;font-size:11.5px;color:#9FB8D6;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}',
    'html.win.scc,html.win.scc body{background:#1A1A1A!important;color:#F5F5F5!important}',
    'html.win.scc .sc-top{height:48px;padding:0 14px;background:#1A1A1A}',
    'html.win.scc:has(#sc-auth.on:not(.hold)) .sc-gear,html.win.scc:has(#sc-auth.on:not(.hold)) .sc-brand{display:none!important}',
    'html.win.scc:has(#sc-auth.on:not(.hold)) .sc-top{background:#1A1A1A!important}',
    'html.win.scc:has(#sc-auth.on:not(.hold)) .sc-x{display:block!important;left:12px;top:6px;width:34px;height:34px;background:transparent!important;color:#F5F5F5!important;font-size:30px;line-height:32px;font-weight:300}',
    'html.win.scc #sc-auth,html.win.scc #sc-auth.sc-login,html.win.scc #sc-auth.sc-win3-native-auth{background:#1A1A1A!important}',
    'html.win.scc .sc-brand{color:#fff;font-size:14px;letter-spacing:.01em;text-transform:none}',
    'html.win.scc .sc-nav{display:none!important}',
    'html.win.scc .wrap{top:48px;bottom:0;padding:8px 14px 14px!important}',
    'html.win.scc .sc-set{top:48px;bottom:0;background:#1b1b1b;padding:10px 14px 18px;z-index:12}',
    'html.win.scc #w3bar,html.win.scc #t3bg,html.win.scc #s-nodes,html.win.scc .aurora,html.win.scc .snow,html.win.scc .nxstars{display:none!important}',
    'html.win.scc .wsrv,html.win.scc .wstat,html.win.scc .wright .wcard{background:#2b2b2b;border:1px solid #363636;box-shadow:none}',
    'html.win.scc .wact .wbtn,html.win.scc .scp-renew{background:#7DD3FC;color:#171717;border:0;box-shadow:none}',
    'html.win.scc .sc-set .nxp,html.win.scc .sc-set .nxlist>div,html.win.scc .scp-tile{background:#242424;border-color:#303030;box-shadow:none}',
    'html.win.scc #sc-auth{top:48px;background:#1b1b1b}',
    '.sc-au-links{margin:14px 0 0;text-align:center;font-size:12.5px;font-weight:700;line-height:1.7;color:#AFC2D6}.sc-au-links a{color:#7DD3FC;text-decoration:none;font-weight:800}',
    '.sc-gear{position:absolute;right:16px;top:7px;width:28px;height:28px;border:0;background:transparent;color:#fff;font:inherit;font-size:20px;cursor:pointer;padding:2px}.sc-gear svg{width:22px;height:22px}',
    /* Sota-inspired compact home: the wolf is the only connect control. */
    'html.win.scc .wact{display:none!important}',
    'html.win.scc .worbw{cursor:pointer}',
    'html.win.scc .worbw:focus-within{filter:drop-shadow(0 0 8px rgba(56,189,248,.35))}',
    'html.win.scc .wtitle{font-size:15px;font-weight:600;letter-spacing:.01em;color:#A9A9A9}',
    'html.win.scc .wsrv b{font-size:15px;font-weight:750}',
    'html.win.scc .wsrv small{display:block;font-size:0;color:#A9A9A9}',
    'html.win.scc .wsrv small:after{content:"Текущий сервер";font-size:11px}',
    'html.win.scc .wsrv .sig,html.win.scc .wsrv .speed,html.win.scc .wsrv .latency{display:none!important}',
    'html.win.scc #s-profile{display:none!important}',
    'html.win.scc .sc-nav{display:none!important}',
    'html.win.scc .sc-top .sc-brand{position:absolute;left:50%;transform:translateX(-50%);font-size:14px;letter-spacing:.02em;text-transform:none;color:#fff}',
    'html.win.scc .sc-gear[aria-label]{display:grid;place-items:center}',
    'html.win.scc .worb{cursor:pointer}',
    /* главный экран: сервер сверху, волк и таймер по центру; без плашек и «Мой IP» */
    'html.win.scc .wstats,html.win.scc .wright{display:none!important}',
    'html.win.scc .t2-snowfield,html.win.scc .t2-flake,html.win.scc .nxsnow{display:none!important}',
    'html.win.scc #ny-snow,html.win.scc #ny-aurora,html.win.scc #ny-fab,html.win.scc #ny-hint{display:none!important}',
    'html.win.scc .sc-x{left:10px;top:7px;width:34px;height:34px;font-size:26px;line-height:32px;background:transparent!important;color:#C9C9C9}',
    'html.win.scc .sc-x:hover{color:#FF9DB0;background:rgba(255,157,176,.12)!important}',
    'html.win.scc .sc-gear{right:12px;top:10px;width:32px;height:32px}',
    'html.win.scc .wcenter:before{order:1}html.win.scc .wcenter:after{order:6}',
    'html.win.scc .wsrv{order:0;flex:none;margin-top:2px}',
    'html.win.scc .worbw{order:2;width:min(232px,calc(100vh - 350px));height:min(232px,calc(100vh - 350px));aspect-ratio:auto;flex:none;margin:10px auto 8px}',
    'html.win.scc .wtitle{order:3;height:22px;line-height:22px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;max-width:100%}',
    'html.win.scc .worb{position:absolute;inset:12%;width:auto;height:auto;margin:0;display:grid;place-items:center;border:2px solid #343434;border-radius:50%;background:radial-gradient(circle at 35% 26%,#2c2c2c,#171717 72%);box-shadow:inset 0 0 30px rgba(255,255,255,.04),0 18px 40px rgba(0,0,0,.45);filter:none;transition:border-color .3s,box-shadow .3s,background .3s}',
    'html.win.scc .worb:hover{transform:scale(1.02)}',
    'html.win.scc .worb:before{display:none}',
    'html.win.scc .worb>svg{display:block;position:absolute;inset:21%;width:58%;height:58%;transform-origin:50% 50%;filter:drop-shadow(0 0 10px rgba(56,189,248,.16));animation:none!important;transition:filter .35s}',
    'html.win.scc .worb>svg path:first-child{fill:#1d1d1d;stroke:#E9EDF2}',
    'html.win.scc .wtick,html.win.scc .wwave{display:none!important}',
    'html.win.scc .wzring2{inset:6px;border-color:rgba(255,255,255,.07)}',
    'html.win.scc .wst-off .wzring,html.win.scc .wst-dis .wzring{opacity:0}',
    'html.win.scc .wsrv em{color:#7DD3FC}',
    'html.win.scc .wst-off .worb{animation:none}',
    'html.win.scc .wst-on .worb{border-color:#7DD3FC;background:radial-gradient(circle at 35% 26%,#153A56,#0D1F30 72%);box-shadow:inset 0 0 46px rgba(56,189,248,.22),0 0 0 5px rgba(56,189,248,.12),0 0 56px rgba(56,189,248,.34)}',
    'html.win.scc .wst-on .worb>svg{filter:drop-shadow(0 0 14px rgba(56,189,248,.7))}',
    'html.win.scc .wst-on .wzring{background:conic-gradient(from -90deg,#7DD3FC,#BAE6FD,#7DD3FC);opacity:1}',
    'html.win.scc .wst-wait .worbw{pointer-events:none}',
    'html.win.scc .wst-wait .worb{border-color:rgba(56,189,248,.55);box-shadow:inset 0 0 30px rgba(56,189,248,.14),0 0 44px rgba(56,189,248,.2);animation:none}',
    'html.win.scc .wst-wait .wzring{background:conic-gradient(from 0deg,transparent 0 55%,#7DD3FC 74%,#BAE6FD 88%,transparent 100%);animation:wspin 1.1s linear infinite}',
    'html.win.scc .wst-err .worb{border-color:rgba(255,157,176,.55);box-shadow:0 0 44px rgba(255,157,176,.14)}',
    'html.win.scc .wst-err .wzring{background:conic-gradient(#FF9DB0,rgba(255,157,176,.1))}',
    'html.win.scc .wst-dis .worb{opacity:.45;filter:grayscale(.6)}',
    'html.win.scc .sc-timer{order:4;display:none;align-items:center;justify-content:center;height:48px;margin:2px 0 0;font-size:40px;font-weight:800;line-height:1;letter-spacing:.01em;font-variant-numeric:tabular-nums;color:#F5F5F5;text-shadow:0 0 26px rgba(56,189,248,.3)}',
    'html.win.scc .sc-timer.on{display:flex}',
    'html.win.scc .wflag{width:34px;height:34px;border-radius:50%;display:grid;place-items:center;overflow:hidden;background:#242424;border:1px solid #333;font-size:20px;line-height:1;box-shadow:none}',
    'html.win.scc .wflag{padding:0}',
    'html.win.scc .wflag svg{display:block;width:100%;height:100%}',
    'html.win.scc .wflag em{font-style:normal;display:block;line-height:1;font-family:"Segoe UI Emoji","Apple Color Emoji","Noto Color Emoji",sans-serif}',
    /* выбор локации в стиле Sota */
    'html.win.scc #wsheet .wshb{background:#161616;border-top:1px solid #2a2a2a;border-radius:22px 22px 0 0;padding:14px 14px calc(16px + env(safe-area-inset-bottom));max-height:88vh}',
    'html.win.scc .sc-pk-h{display:flex;align-items:center;gap:8px;margin:0 0 10px}',
    'html.win.scc .sc-pk-h b{flex:1;text-align:center;font-size:17px;font-weight:800;color:#fff;letter-spacing:.01em}',
    'html.win.scc .sc-pk-ic{width:36px;height:36px;flex:none;border:0;border-radius:50%;background:#222;color:#E8E8E8;display:grid;place-items:center;cursor:pointer;padding:0}',
    'html.win.scc .sc-pk-ic:hover{background:#2c2c2c}',
    'html.win.scc .sc-pk-ic svg{width:18px;height:18px}',
    'html.win.scc .sc-pk-list{display:flex;flex-direction:column;gap:8px}',
    'html.win.scc .sc-pk-row{position:relative;display:flex;align-items:center;gap:12px;padding:10px 10px 10px 12px;border-radius:16px;background:#212121;border:1px solid #2c2c2c;overflow:hidden}',
    'html.win.scc .sc-pk-row:hover{background:#262626;border-color:#3a3a3a}',
    'html.win.scc .sc-pk-best{background:linear-gradient(110deg,#242318,#1f1f1f 70%);border-color:#3a3720;cursor:pointer}',
    'html.win.scc .sc-pk-best:after{content:"";position:absolute;right:-18px;top:-22px;width:90px;height:90px;border-radius:50%;background:radial-gradient(circle,rgba(56,189,248,.16),transparent 70%);pointer-events:none}',
    'html.win.scc .sc-pk-k{flex:1;min-width:0;text-align:left;background:transparent;border:0;color:inherit;font:inherit;cursor:pointer;padding:0;display:block}',
    'html.win.scc .sc-pk-k b{display:block;font-size:15px;font-weight:750;color:#fff;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}',
    'html.win.scc .sc-pk-k small{display:block;margin-top:2px;font-size:11.5px;color:#9a9a9a;font-weight:500}',
    'html.win.scc .sc-pk-flag{width:38px;height:38px;flex:none;border-radius:50%;display:grid;place-items:center;overflow:hidden;padding:0;font-size:23px;line-height:1;background:#2a2a2a;border:1px solid #383838;font-family:"Segoe UI Emoji","Apple Color Emoji","Noto Color Emoji",sans-serif}',
    'html.win.scc .sc-pk-flag svg{display:block;width:100%;height:100%}',
    'html.win.scc .sc-pk-flag em{font-style:normal;font-size:12px;font-weight:800;color:#cfcfcf}',
    /* шапка настроек с кнопкой «Назад» */
    'html.win.scc .sc-set-h{position:sticky;top:0;z-index:2;display:flex;align-items:center;gap:8px;margin:-10px -14px 10px;padding:10px 14px;background:#1b1b1b}',
    'html.win.scc .sc-set-h b{flex:1;text-align:center;font-size:17px;font-weight:800;color:#fff;letter-spacing:.01em}',
    'html.win.scc .sc-set-h .sc-set-sp{width:36px;height:36px;flex:none}',
    'html.win.scc .sc-pk-best .sc-pk-flag{background:#7DD3FC;color:#171717;font-size:20px;border-color:#7DD3FC}',
    'html.win.scc .sc-pk-fav{width:34px;height:34px;flex:none;border:0;border-radius:50%;background:transparent;color:#8a8a8a;cursor:pointer;display:grid;place-items:center;padding:0}',
    'html.win.scc .sc-pk-fav:hover{background:#2e2e2e;color:#cfcfcf}',
    'html.win.scc .sc-pk-fav.on{color:#7DD3FC}',
    'html.win.scc .sc-pk-fav svg{width:19px;height:19px}',
    'html.win.scc .sc-pk-ch{width:26px;height:26px;flex:none;display:grid;place-items:center;color:#9a9a9a;cursor:pointer;transition:transform .2s}',
    'html.win.scc .sc-pk-ch svg{width:18px;height:18px}',
    'html.win.scc .sc-pk-row.open .sc-pk-ch{transform:rotate(180deg);color:#fff}',
    'html.win.scc .sc-pk-sub{display:flex;flex-direction:column;gap:2px;margin:-4px 0 4px 62px;padding:4px 0 2px}',
    'html.win.scc .sc-pk-srv{display:flex;align-items:center;gap:8px;padding:9px 10px;border:0;border-radius:11px;background:transparent;color:#d6d6d6;font:inherit;font-size:13.5px;font-weight:600;text-align:left;cursor:pointer;width:100%}',
    'html.win.scc .sc-pk-srv:hover{background:#232323;color:#fff}',
    'html.win.scc .sc-pk-srv i{width:16px;height:16px;flex:none;border-radius:50%;border:1.5px solid #555;display:grid;place-items:center}',
    'html.win.scc .sc-pk-srv.sel{color:#fff}',
    'html.win.scc .sc-pk-srv.sel i{border-color:#7DD3FC;background:#7DD3FC;box-shadow:0 0 10px rgba(56,189,248,.45)}',
    'html.win.scc .sc-pk-srv.sel i:after{content:"";width:6px;height:6px;border-radius:50%;background:#171717}',
    'html.win.scc,html.win.scc body{background:radial-gradient(circle at 50% 42%,rgba(28,78,100,.18),transparent 38%),linear-gradient(180deg,#0a1119 0%,#0e151d 52%,#0a1118 100%)!important;color:#F4F7FA!important}',
    'html.win.scc .sc-top{background:linear-gradient(180deg,#101923,#0b121a)!important;border-bottom:1px solid rgba(127,211,255,.10)}',
    'html.win.scc .sc-top .sc-brand{gap:4px;font-size:12px;letter-spacing:.01em;color:#F5F8FC}',
    'html.win.scc .sc-brand-word{display:inline-block}',
    'html.win.scc .sc-brand-mark{width:17px;height:17px;margin:0 1px;border-radius:5px;box-shadow:0 0 14px rgba(127,211,255,.24)}',
    'html.win.scc .wrap{background:linear-gradient(180deg,rgba(18,30,42,.35),transparent 28%)}',
    'html.win.scc .wsrv{position:relative;background:linear-gradient(135deg,rgba(42,52,61,.96),rgba(31,39,47,.96))!important;border:1px solid rgba(127,211,255,.18)!important;box-shadow:0 10px 24px rgba(0,0,0,.24),inset 0 1px 0 rgba(255,255,255,.04)!important}',
    'html.win.scc .wsrv:after{content:"";position:absolute;right:13px;top:50%;width:7px;height:7px;border-radius:50%;background:#54D7C2;box-shadow:0 0 12px rgba(84,215,194,.72);transform:translateY(-50%)}',
    'html.win.scc .wsrv b{padding-right:18px}',
    'html.win.scc .worbw{margin:34px auto 12px}',
    'html.win.scc .worb{background:radial-gradient(circle at 35% 24%,#26323a 0%,#151d24 66%,#10171d 100%);border-color:rgba(127,211,255,.22);box-shadow:inset 0 0 34px rgba(127,211,255,.08),0 18px 42px rgba(0,0,0,.42),0 0 0 1px rgba(127,211,255,.06)}',
    'html.win.scc .worb>svg path:first-child{fill:#16202A;stroke:#F2F7FA}',
    'html.win.scc .wtitle{display:inline-flex;align-items:center;justify-content:center;min-height:22px;padding:7px 14px;border:1px solid rgba(127,211,255,.12);border-radius:12px;background:rgba(17,29,39,.72);color:#B8C9D3;font-size:14px;box-shadow:0 8px 20px rgba(0,0,0,.14)}',
    'html.win.scc .wst-off .worb{box-shadow:inset 0 0 34px rgba(127,211,255,.10),0 18px 42px rgba(0,0,0,.42),0 0 0 1px rgba(127,211,255,.08)}',
    'html.win.scc .wst-on .worb{background:radial-gradient(circle at 35% 24%,#185070,#0D263B 72%)}',
    'html.win.scc,html.win.scc body{background:#11181f!important;color:#F4F7FA!important}',
    'html.win.scc .sc-top{background:#11181f!important;border-bottom:1px solid rgba(127,211,255,.10)}',
    'html.win.scc .wrap{background:#11181f!important}',
    'html.win.scc .wsrv{background:#252e36!important}',
    'html.win.scc .worb{background:#1b252c!important}',
    'html.win.scc .wst-on .worb{background:#12324A!important}',
    '@keyframes scWolfIdle{0%,100%{transform:translateY(0) scale(.985)}50%{transform:translateY(-4px) scale(1.01)}}@keyframes scWolfWait{0%,100%{transform:scale(.97) rotate(0)}50%{transform:scale(1.045) rotate(-1deg)}}@keyframes scWolfOn{0%,100%{transform:translateY(0) scale(1)}50%{transform:translateY(-3px) scale(1.025)}}',
    'html.win.scc .worb>svg{display:none!important}',
    'html.win.scc .worb .sc-wolf-hero{position:absolute;inset:10%;width:80%;height:80%;object-fit:cover;border-radius:50%;display:block;z-index:2;pointer-events:none;filter:drop-shadow(0 0 10px rgba(80,198,255,.55)) drop-shadow(0 8px 18px rgba(10,94,180,.30));animation:scWolfIdle 3.8s ease-in-out infinite}',
    'html.win.scc .wst-wait .worb .sc-wolf-hero{animation:scWolfWait 1.25s ease-in-out infinite;filter:drop-shadow(0 0 15px rgba(127,220,255,.88))}',
    'html.win.scc .wst-on .worb .sc-wolf-hero{animation:scWolfOn 3.2s ease-in-out infinite;filter:drop-shadow(0 0 16px rgba(67,205,255,.95)) drop-shadow(0 0 30px rgba(33,130,255,.5))}',
    'html.win.scc .wtick,html.win.scc .wwave{display:block!important;pointer-events:none}',
    'html.win.scc .wst-off .wzring{opacity:.55!important}',
    'html.win.scc .wst-off .worb{animation:wbreathe 3.6s ease-in-out infinite}',
    'html.win.scc .wtitle{display:none!important}',
    'html.win.scc .wflag{display:grid!important;visibility:visible!important;opacity:1!important}',
  ].join('\n');

  var ICON = {
    vpn: '<path d="M12 3 4.5 6v5.5c0 4.6 3.1 8.2 7.5 9.5 4.4-1.3 7.5-4.9 7.5-9.5V6z"/><path d="m9 12 2 2 4-4"/>',
    settings: '<circle cx="12" cy="12" r="3"/><path d="M19.4 15a1.7 1.7 0 0 0 .3 1.8l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.8-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.8.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.8 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.8l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.8.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.8-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.8V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z"/>',
    profile: '<circle cx="12" cy="8" r="3.5"/><path d="M5 20c.7-3.5 3.1-5.3 7-5.3s6.3 1.8 7 5.3"/>'
  };
  var NAMES = { vpn: 'Подключение', settings: 'Настройки', profile: 'Профиль' };

  function $(id) { return document.getElementById(id); }
  function send(cmd, args) { try { window.chrome.webview.postMessage(JSON.stringify({ cmd: cmd, args: args || [] })); } catch (e) {} }
  function svg(d) { return '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">' + d + '</svg>'; }
  function ico(n) { try { return typeof ic === 'function' ? ic(n) : ''; } catch (e) { return ''; } }

  try { document.documentElement.classList.add('scc'); } catch (e) {}

  /* ───── верхняя полоса и навигация ───── */
  var nav, set;

  function buildChrome() {
    var pattern = document.createElement('div');
    pattern.className = 'sc-frost-pattern';
    pattern.setAttribute('aria-hidden', 'true');
    pattern.innerHTML = "<svg viewBox=\"0 0 360 640\" preserveAspectRatio=\"xMidYMin slice\"><defs><linearGradient id=\"sc-snow-fade\" x1=\"0\" y1=\"0\" x2=\"0\" y2=\"1\"><stop offset=\"0\" stop-color=\"#fff\" stop-opacity=\"0\"/><stop offset=\".34\" stop-color=\"#fff\" stop-opacity=\"0\"/><stop offset=\".42\" stop-color=\"#fff\" stop-opacity=\".95\"/><stop offset=\".6\" stop-color=\"#fff\" stop-opacity=\".65\"/><stop offset=\".8\" stop-color=\"#fff\" stop-opacity=\"0\"/></linearGradient><mask id=\"sc-snow-mask\"><rect width=\"360\" height=\"640\" fill=\"url(#sc-snow-fade)\"/></mask><pattern id=\"sc-snow\" width=\"180\" height=\"180\" patternUnits=\"userSpaceOnUse\"><g fill=\"#CFEFFF\" font-family=\"Segoe UI Symbol, Segoe UI, sans-serif\" text-anchor=\"middle\"><text x=\"34\" y=\"52\" font-size=\"34\" opacity=\".95\">❄</text><text x=\"132\" y=\"34\" font-size=\"20\" opacity=\".65\">❅</text><text x=\"98\" y=\"118\" font-size=\"28\" opacity=\".8\">❄</text><text x=\"44\" y=\"164\" font-size=\"16\" opacity=\".55\">❆</text><text x=\"162\" y=\"150\" font-size=\"13\" opacity=\".45\">❅</text></g></pattern></defs><rect width=\"360\" height=\"640\" fill=\"url(#sc-snow)\" mask=\"url(#sc-snow-mask)\"/></svg>";
    document.body.appendChild(pattern);
    var top = document.createElement('div');
    top.className = 'sc-top';
    top.innerHTML = '<button class="sc-x" id="sc-x" type="button" aria-label="Свернуть в трей">×</button><i class="sc-brand" aria-label="Siberia Connect"><span class="sc-brand-word">Siberia</span><span class="sc-brand-mark" aria-hidden="true"><img src="https://sc-assets.local/wolf_first.jpg" alt=""></span><span class="sc-brand-word">Connect</span></i><div class="sc-head-actions"><button class="sc-bell" id="sc-bell" type="button" aria-label="Поддержка">' + svg('<path d="M18 8a6 6 0 0 0-12 0c0 7-3 7-3 9h18c0-2-3-2-3-9M10 21h4"/>') + '</button><button class="sc-gear" id="sc-gear" type="button" aria-label="Открыть настройки">' + svg(ICON.settings) + '</button></div>';
    top.addEventListener('mousedown', function (e) {
      if (e.button === 0 && !(e.target.closest && e.target.closest('button,a,input,select,textarea,.sc-x'))) send('drag');
    });
    top.querySelector('.sc-x').addEventListener('click', function () { send('hide'); });
    top.querySelector('.sc-bell').addEventListener('click', function () { try { if (typeof openPage === 'function') openPage('support', 'profile'); else window.SCNative.openExternal('https://t.me/SibirHelpBot'); } catch (e) {} });
    top.querySelector('.sc-gear').addEventListener('click', function () {
      if (set && set.classList.contains('on')) { hideSettings(); sync(); return; }
      hideSettings();
      drawSettings();
      set.classList.add('on');
      sync();
    });
    document.body.appendChild(top);

    var ub = document.createElement('div');
    ub.className = 'sc-upd';
    ub.id = 'sc-upd';
    document.body.appendChild(ub);

    nav = document.createElement('nav');
    nav.className = 'sc-nav';
    nav.innerHTML = ['vpn', 'settings', 'profile'].map(function (k) {
      return '<button type="button" data-k="' + k + '">' + svg(ICON[k]) + '<span>' + NAMES[k] + '</span></button>';
    }).join('');
    nav.addEventListener('click', function (e) {
      var b = e.target.closest && e.target.closest('button');
      if (!b) return;
      var k = b.getAttribute('data-k');
      if (k === 'settings') { drawSettings(); set.classList.add('on'); }
      else { hideSettings(); try { go(k === 'vpn' ? 'home' : 'profile'); } catch (x) {} }
      sync();
    });
    document.body.appendChild(nav);

    set = document.createElement('section');
    set.className = 'sc-set';
    set.id = 'sc-settings';
    document.body.appendChild(set);
  }

  function hideSettings() { if (set) set.classList.remove('on'); }
  window.scSetClose = function () { hideSettings(); sync(); };

  function sync() {
    unfreeze();
    if (!nav) return;
    var k = '';
    if (set.classList.contains('on')) k = 'settings';
    else if (document.querySelector('#s-profile.on')) k = 'profile';
    else if (document.querySelector('#s-home.on')) k = 'vpn';
    var bs = nav.querySelectorAll('button');
    for (var i = 0; i < bs.length; i++) bs[i].classList.toggle('on', bs[i].getAttribute('data-k') === k);
    updBar();
  }

  /* ───── плашка обновления: данные приходят из приложения (версия уже прошла проверку подписи) ───── */
  var upd = { stage: '', pct: 0, skip: '', note: '', manual: false };

  function updVer() {
    var v = '';
    try { v = window.SCNative.updateVersion ? String(window.SCNative.updateVersion() || '') : ''; } catch (e) {}
    return v.replace(/[^0-9A-Za-z._-]/g, '');
  }


  /* ───── блокирующее окно обновления при активном VPN (стиль Arctic) ───── */
  var updOv = null, updSig = '';
  function updIsOn() {
    var c = document.getElementById('wcenter');
    return !!c && c.classList.contains('wst-on');
  }
  function updLock(on) {
    document.documentElement.classList.toggle('sc-upd-lock', on);
    var kids = document.body.children;
    for (var i = 0; i < kids.length; i++) {
      var el = kids[i];
      if (el === updOv) continue;
      try { if (on) el.setAttribute('inert', ''); else el.removeAttribute('inert'); } catch (e) {}
    }
  }
  function updModal() {
    var v = updVer();
    var busy = upd.stage === 'download' || upd.stage === 'install' || upd.stage === 'ready';
    var avail = (upd.stage === 'available' || busy) && !!v && !document.documentElement.classList.contains('nonav');
    var show = avail && updIsOn();
    if (!updOv) {
      if (!show) return;
      updOv = document.createElement('div');
      updOv.id = 'sc-upd-ov';
      updOv.className = 'sc-upd-ov';
      updOv.setAttribute('role', 'dialog');
      updOv.setAttribute('aria-modal', 'true');
      updOv.setAttribute('aria-label', 'Обновление');
      document.body.appendChild(updOv);
    }
    if (!show) {
      if (updOv.classList.contains('on')) {
        updOv.classList.remove('on');
        updLock(false);
        updSig = '';
      }
      return;
    }
    var cur = '';
    try { cur = String(window.SCNative.version ? window.SCNative.version() : ''); } catch (e) {}
    var stage = upd.stage, pct = upd.pct | 0;
    var sig = [v, cur, stage, pct].join('|');
    if (sig !== updSig) {
      updSig = sig;
      var btn;
      if (stage === 'download' || stage === 'install') {
        var label = stage === 'install' ? 'Устанавливаю…' : ('Обновляю… ' + pct + '%');
        btn = '<button type="button" class="sc-upd-btn" id="sc-upd-go" disabled>' + label + '</button>';
      } else {
        btn = '<button type="button" class="sc-upd-btn" id="sc-upd-go">' + (stage === 'ready' ? 'Перезапустить' : 'Обновить') + '</button>';
      }
      var bar = stage === 'download' ? '<div class="sc-upd-bar"><i style="width:' + Math.max(0, Math.min(100, pct)) + '%"></i></div>' : '';
      updOv.innerHTML =
        '<div class="sc-upd-card">' +
          '<div class="sc-upd-h">Обновление</div>' +
          '<div class="sc-upd-sub">Доступно обновление</div>' +
          '<div class="sc-upd-ver">' + esc(v) + '</div>' +
          (cur && cur !== v ? '<div class="sc-upd-from">' + esc(cur) + ' &rarr; ' + esc(v) + '</div>' : '') +
          '<p class="sc-upd-txt">Вам нужно обновиться до последней версии для корректной работы клиента в условиях блокировок.</p>' +
          bar + btn +
        '</div>';
      var b = document.getElementById('sc-upd-go');
      if (b) b.addEventListener('click', function () { window.scUpdGo2(); });
    }
    if (!updOv.classList.contains('on')) {
      updOv.classList.add('on');
      updLock(true);
    }
  }

  function updBar() {
    var el = $('sc-upd');
    if (!el) return;
    var v = updVer(), show = !!v && upd.skip !== v && !document.documentElement.classList.contains('nonav'), html = '';
    if (show) {
      if (upd.stage === 'download') html = '<span>Скачиваю обновление v' + v + '… ' + upd.pct + '%</span>';
      else if (upd.stage === 'install') html = '<span>Устанавливаю v' + v + '…</span>';
      else if (upd.stage === 'ready') html = '<span>Обновление v' + v + ' готово</span><button type="button" onclick="scUpdGo2()">Перезапустить</button>';
      else html = '<span>Доступно обновление v' + v + '</span><button type="button" onclick="scUpdGo2()">Обновить</button><button class="g" type="button" onclick="scUpdLater2()">Позже</button>';
    }
    if (el.getAttribute('data-h') !== html) { el.setAttribute('data-h', html); el.innerHTML = html; }
    el.classList.toggle('on', show);
    document.documentElement.classList.toggle('scu', show);
    updModal();
  }

  function onUpd(ev) {
    var st = ev.stage;
    if (st === 'download') { upd.stage = 'download'; upd.pct = ev.pct | 0; }
    else if (st === 'ready' || st === 'install' || st === 'available') upd.stage = st;
    if (st === 'checking') upd.note = 'Сверяю версию с сервером…';
    else if (st === 'available') { upd.note = 'Доступна новая версия v' + (ev.version || updVer()); if (upd.manual) { upd.manual = false; try { toast(upd.note); } catch (e) {} } }
    else if (st === 'ready') { upd.note = 'Обновление v' + (ev.version || updVer()) + ' готово к установке'; if (upd.manual) { upd.manual = false; try { toast(upd.note); } catch (e) {} } }
    else if (st === 'download') upd.note = 'Загрузка обновления… ' + upd.pct + '%';
    else if (st === 'error') { upd.stage = ''; upd.note = (ev.text || 'Нет связи с сервером') + ' · повторить'; if (upd.manual) { upd.manual = false; try { toast('⚠️ ' + (ev.text || 'Ошибка проверки')); } catch (e) {} } }
    else if (st === 'none') { upd.stage = ''; var cv = ''; try { cv = window.SCNative.version(); } catch (e) {} upd.note = 'Установлена последняя версия' + (cv ? ' v' + cv : '') + ' ✓'; if (upd.manual) { upd.manual = false; try { toast(upd.note); } catch (e) {} } }
    updBar(); var ss = $('sc-set'); if (ss && ss.classList.contains('on')) drawSettings();
  }

  window.scUpdGo2 = function () { upd.stage = 'download'; upd.pct = 0; updBar(); try { window.SCNative.installUpdate(); } catch (e) {} };
  window.scUpdLater2 = function () { upd.skip = updVer(); updBar(); };

  /* ───── вкладка «Настройки» ───── */
  function row(i, cls, title, sub, onclick, right, dis) {
    return '<div class="nxrow' + (dis ? ' scdis' : '') + '"' + (onclick ? ' onclick="' + onclick + '"' : '') + '><i class="nxi ' + cls + '">' + ico(i) + '</i>' +
      '<div><b>' + title + '</b>' + (sub ? '<small>' + sub + '</small>' : '') + '</div>' + (right || '') + '</div>';
  }
  function tg(on) { return '<i class="nxtg' + (on ? ' on' : '') + '"></i>'; }

  function drawSettings() {
    var S = window.SCNative, auto = false, tun = false, ver = '', au = true, sub = '';
    try { sub = S.subUrl ? String(S.subUrl() || '') : ''; } catch (e) {}
    try { au = !!S.autoUpdate(); } catch (e) {}
    try { auto = !!S.autoStart(); } catch (e) {}
    try { tun = !!S.tunMode(); } catch (e) {}
    try { ver = S.version(); } catch (e) {}
    var snowOn = true;
    try { snowOn = localStorage.getItem('sc_snow') !== '0'; } catch (e) {}
    var keyVal = sub ? (sub.length > 32 ? sub.slice(0, 29) + '…' : sub) : 'Ключ не задан';
    var keyRow = '<div class="nxrow sc-keyrow"><i class="nxi c4">' + ico('bolt') + '</i><div><b>Ключ доступа</b><small class="sc-keyval">' + esc(keyVal) + '</small></div>' +
      (sub ? '<button type="button" class="sc-keycopy" onclick="scCopyKey()" aria-label="Скопировать ключ">⧉</button>' : '') + '</div>';
    var checking = upd.stage === 'checking';
    set.innerHTML = '<div class="sc-set-h"><button type="button" class="sc-pk-ic" onclick="scSetClose()" aria-label="Назад">' + svg('<path d="M19 12H5M12 19l-7-7 7-7"/>') + '</button><b>Настройки</b><span class="sc-set-sp"></span></div>' +
      '<div class="sc-set-grp">Управление аккаунтом</div><div class="nxlist">' + keyRow + '</div>' +
      '<div class="sc-set-grp">Подключение</div><div class="nxlist">' +
      (S.tunMode ? row('shield', 'c2', 'Весь компьютер', tun ? 'VPN для всех программ' : 'сейчас — браузеры и большинство программ', 'scTun()', tg(tun)) : '') +
      row('phone', 'c2', 'Исключения', 'домены и приложения напрямую · скоро', '', '', true) +
      '</div>' +
      '<div class="sc-set-grp">Система</div><div class="nxlist">' +
      row('bolt', 'c4', ANDROID ? 'Запускать с Android' : 'Запускать с Windows', ANDROID ? 'включать VPN после перезагрузки' : 'сразу включать VPN', 'scSetAuto()', tg(auto)) +
      (ANDROID ? '' : row('bolt', 'c4', 'Автообновление', 'скачивать и ставить новые версии само', 'scSetAu()', tg(au))) +
      row('clock', 'c5', checking ? 'Проверяю обновления…' : 'Проверить обновления', upd.note || ('Версия v' + ver), checking ? '' : (updVer() ? 'scUpdGo2()' : 'scCheckUpd()'), '', checking) +
      row('gear', 'c5', 'Снег на главном экране', '', 'scSnow()', tg(snowOn)) +
      row('gear', 'c5', 'Отправить логи', 'архив ляжет на рабочий стол', 'SCNative.advanced()') +
      '</div>' +
      '<div class="sc-set-grp">Помощь и контакты</div><div class="nxlist">' +
      row('ticket', 'c3', 'Нужна помощь?', 'ответим в приложении', 'scOpenSupport()') +
      row('clock', 'c5', 'Сайт и личный кабинет', 'sibir-cloud-api.site', "SCNative.openExternal('https://sibir-cloud-api.site/account')") +
      row('user', 'c3', 'Telegram-бот', '@SibirConnectBot', "SCNative.openExternal('https://t.me/SibirConnectBot')") +
      row('gear', 'c5', 'Политика конфиденциальности', '', "SCNative.openExternal('https://sibir-cloud-api.site/privacy')") +
      '</div>' +
      '<div class="sc-set-foot">Siberia Connect' + (ver ? ' · v' + ver : '') + '</div>' +
      '<div class="nxlist">' + (typeof logout === 'function' ? row('user', 'c6', 'Выйти из аккаунта', '', 'logout()') : '') + '</div>';
  }

  window.scCopyKey = function () {
    try {
      var k = window.SCNative.subUrl();
      if (!k) return;
      navigator.clipboard.writeText(k).then(function () { toast('Ключ скопирован'); }, function () { toast('Не удалось скопировать'); });
    } catch (e) {}
  };
  window.scSnow = function () {
    var on = true;
    try { on = localStorage.getItem('sc_snow') === '0'; } catch (e) {}   // переключаем: было выключено → включить
    try { localStorage.setItem('sc_snow', on ? '1' : '0'); } catch (e) {}
    document.documentElement.classList.toggle('sc-nosnow', !on);
    toast(on ? 'Снег включён' : 'Снег выключен');
    setTimeout(function () { if (set.classList.contains('on')) drawSettings(); }, 120);
  };
  window.scOpenSupport = function () { try { hideSettings(); openPage('support', 'profile'); } catch (e) {} };


  window.scSetAuto = function () {
    var S = window.SCNative, on = !S.autoStart();
    try { S.setAutoStart(on); } catch (e) {}
    try { toast(on ? (ANDROID ? '✅ VPN будет включаться после перезагрузки' : '✅ Будет запускаться с Windows и включать VPN') : 'Автозапуск выключен'); } catch (e) {}
    setTimeout(function () { if (set.classList.contains('on')) drawSettings(); }, 150);
  };

  window.scSetAu = function () {
    var S = window.SCNative, on = !S.autoUpdate();
    try { S.setAutoUpdate(on); } catch (e) {}
    try { toast(on ? 'Автообновление включено' : 'Автообновление выключено'); } catch (e) {}
    setTimeout(function () { if (set.classList.contains('on')) drawSettings(); }, 150);
  };

  window.scCheckUpd = function () {
    if (upd.stage === 'checking') return;
    upd.manual = true; upd.stage = 'checking'; upd.note = 'Сверяю версию с сервером…';
    var ss = $('sc-set'); if (ss && ss.classList.contains('on')) drawSettings();
    try { window.SCNative.checkUpdate(); } catch (e) { upd.manual = false; upd.stage = ''; upd.note = 'Ошибка запуска проверки'; }
  };

  /* ───── 1.5.0: одно поле для ключа, кода и номера подписки (тип определяет сервер) ───── */
  var rdBusy = false;
  function esc(s) { return String(s || '').replace(/[&<>"']/g, function (c) { return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]; }); }
  function rdMsg(t, cls) { ['sc-rd-msg', 'sc-au-msg'].forEach(function (id) { var m = $(id); if (m) { m.textContent = t || ''; m.className = 'sc-rd-msg ' + (cls || ''); } }); }
  function rdState(b) {
    rdBusy = b;
    var g = $('sc-rd-go'), i = $('sc-rd-in');
    if (g) { g.disabled = b; g.textContent = b ? 'Проверяю…' : 'Войти'; }
    if (i) i.disabled = b;
    var g2 = $('sc-au-go'), i2 = $('sc-au-in');
    if (g2) { g2.disabled = b; g2.textContent = b ? 'Проверяю…' : 'Продолжить'; }
    if (i2) i2.disabled = b;
  }
  window.scRedeemOpen = function () {
    hideSettings();
    var html = '<div class="shi">🔑</div><b>Ключ, код или номер</b>' +
      '<p class="sc-rd-p">Вставь любое из этого — приложение само поймёт, что это:<br>' +
      '• ключ <code>vless://…</code> или ссылку подписки<br>• код <code>VPN-XXXX-XXXX</code> — из приглашения или с сайта<br>' +
      '• код восстановления <code>SC-XXXXX-XXXXX</code><br>• номер подписки <code>SC-12345</code> — вход подтвердишь в Telegram</p>' +
      '<input id="sc-rd-in" class="sc-rd-in" autocomplete="off" spellcheck="false" aria-label="Ключ, код или номер подписки" placeholder="Вставь сюда (Ctrl+V)">' +
      '<div id="sc-rd-msg" class="sc-rd-msg" role="status" aria-live="polite"></div>' +
      '<button class="btn" id="sc-rd-go" type="button" onclick="scRedeemGo()">Войти</button>' +
      '<button class="btn ghost" type="button" onclick="closeSheet()">Отмена</button>';
    try { sheet(html); } catch (e) { return; }
    rdState(false);
    var i = $('sc-rd-in');
    if (i) {
      i.addEventListener('keydown', function (e) { if (e.key === 'Enter') window.scRedeemGo(); });
      i.addEventListener('paste', function () { setTimeout(function () { i.value = i.value.trim(); }, 0); });
      setTimeout(function () { try { i.focus(); } catch (e) {} }, 50);
    }
  };
  window.scRedeemGo = function () {
    var i = $('sc-rd-in');
    if (!i || rdBusy) return;
    var v = i.value.replace(/[\u200B-\u200F\u2060\uFEFF]/g, '').trim();
    if (!v) { rdMsg('Вставь ключ, код или номер подписки', 'er'); i.focus(); return; }
    rdState(true); rdMsg('');
    try { window.SCNative.redeem(v); } catch (e) { rdState(false); rdMsg('Обнови приложение', 'er'); }
  };
  function onRedeem(ev) {
    if (ev.stage === 'busy') { rdState(true); return; }
    if (ev.stage === 'wait_tg') { rdMsg('📨 ' + (ev.message || 'Подтверди вход в Telegram — запрос уже в боте'), 'wt'); return; }
    rdState(false);
    if (ev.stage === 'ok') { try { closeSheet(); } catch (e) {} try { toast('✅ ' + (ev.message || 'Вход выполнен')); } catch (e) {} return; }
    rdMsg('❌ ' + (ev.message || 'Не получилось'), 'er');
  }
  /* ───── 1.6.0: ключ привязан к другому устройству (409 DEVICE_LOCKED / REBIND_AVAILABLE) ───── */
  var rbBusy = false;
  function rbMsg(t, cls) { var m = $('sc-rb-msg'); if (m) { m.textContent = t || ''; m.className = 'sc-rd-msg ' + (cls || ''); } }
  function rbState(b) {
    rbBusy = b;
    var g = $('sc-rb-go');
    if (g) { g.disabled = b; g.textContent = b ? 'Переношу…' : 'Перенести ключ на этот ПК'; }
  }
  function onLock(ev) {
    rbBusy = false;
    var can = ev.canRebind === true;
    var msg = ev.message || (can ? 'Ключ привязан к другому устройству. Его можно перенести на этот ПК.'
      : 'Ключ привязан к другому устройству. Перенос на этот ПК станет доступен позже');
    var html = '<div class="shi">🔒</div><b>Ключ привязан к другому устройству</b>' +
      '<p class="sc-rd-p">' + esc(msg) + '</p>' +
      (ev.deviceName ? '<p class="sc-rd-p">Сейчас он на устройстве: <b>' + esc(ev.deviceName) + '</b></p>' : '') +
      (can ? '<p class="sc-rd-p">После переноса на старом устройстве ключ перестанет работать.</p>' : '') +
      '<div id="sc-rb-msg" class="sc-rd-msg" role="status" aria-live="polite"></div>' +
      (can ? '<button class="btn" id="sc-rb-go" type="button" onclick="scRebindGo()">Перенести ключ на этот ПК</button>' : '') +
      '<button class="btn ghost" type="button" onclick="closeSheet()">' + (can ? 'Отмена' : 'Понятно') + '</button>';
    try { sheet(html); } catch (e) {}
  }
  function onExpired(ev) {
    var msg = (ev && ev.message) || 'У вас не осталось VPN-дней на этом аккаунте.';
    var html = '<div class="shi">🔒</div><b>Время истекло</b><p class="sc-rd-p">' + esc(msg) + '</p>' +
      '<p class="sc-rd-p">Продлите доступ в личном кабинете или Telegram-боте. После оплаты ключ останется тем же.</p>' +
      '<button class="btn" onclick="scOpenAuthLink(event,\'https://sibir-cloud-api.site/account\')">Сайт</button>' +
      '<button class="btn ghost" onclick="scOpenAuthLink(event,\'https://t.me/SibirConnectBot\')">Бот</button>' +
      '<button class="btn ghost" onclick="closeSheet()">Обновить статус</button>';
    try { sheet(html); } catch (e) {}
  }
  window.scRebindGo = function () {
    if (rbBusy) return;
    rbState(true); rbMsg('');
    try { window.SCNative.rebind(); } catch (e) { rbState(false); rbMsg('Обнови приложение', 'er'); }
  };
  function onRebind(ev) {
    if (ev.stage === 'busy') { rbState(true); return; }
    rbState(false);
    if (ev.stage === 'ok') { try { closeSheet(); } catch (e) {} try { toast('✅ ' + (ev.message || 'Ключ перенесён') + ' — подключаю'); } catch (e) {} return; }
    rbMsg('❌ ' + (ev.message || 'Не получилось'), 'er');
  }

  /* ───── 1.7.0: единый экран входа — QR / короткий код (device flow) + Мастер-ключ ─────
     Показывается поверх страницы, пока нет входа. Опрос /tv/pair/poll идёт только когда экран виден и окно не скрыто;
     при подтверждении токен кладётся в localStorage('sc_tok') — Bridge.js сам передаёт его приложению (AdoptToken). */
  var API = location.origin + '/app/api/v1/';
  var AU = { pair: null, ends: 0, timer: 0, phase: 'idle', lastTry: 0 };

  /* QR (байтовый режим, коррекция M, версии 1–6; ISO 18004). Возвращает матрицу true/false или null. */
  var QR = (function () {
    var EXP = [], LOG = [];
    (function () { var x = 1; for (var i = 0; i < 255; i++) { EXP[i] = x; LOG[x] = i; x <<= 1; if (x & 256) x ^= 0x11D; } })();
    function mul(a, b) { return a && b ? EXP[(LOG[a] + LOG[b]) % 255] : 0; }
    function rsGen(n) { var g = [1]; for (var i = 0; i < n; i++) { var r = new Array(g.length + 1).fill(0); for (var j = 0; j < g.length; j++) { r[j] ^= g[j]; r[j + 1] ^= mul(g[j], EXP[i]); } g = r; } return g; }
    function rsRem(data, n) { var g = rsGen(n), res = new Array(n).fill(0); data.forEach(function (b) { var f = b ^ res.shift(); res.push(0); for (var i = 0; i < n; i++) res[i] ^= mul(g[i + 1], f); }); return res; }
    /* версия → [блоков, данных в блоке, EC на блок] для уровня M */
    var T = { 1: [1, 16, 10], 2: [1, 28, 16], 3: [1, 44, 26], 4: [2, 32, 18], 5: [2, 43, 24], 6: [4, 27, 16] };
    var AL = { 1: [], 2: [6, 18], 3: [6, 22], 4: [6, 26], 5: [6, 30], 6: [6, 34] };
    function utf8(s) { return Array.prototype.slice.call(new TextEncoder().encode(s)); }
    function make(text) {
      var bytes = utf8(text), v = 0;
      for (var k = 1; k <= 6; k++) if (bytes.length <= T[k][0] * T[k][1] - 2) { v = k; break; }
      if (!v) return null;
      var nb = T[v][0], dl = T[v][1], ec = T[v][2], cap = nb * dl, bits = [];
      function put(val, len) { for (var i = len - 1; i >= 0; i--) bits.push((val >>> i) & 1); }
      put(4, 4); put(bytes.length, 8); bytes.forEach(function (b) { put(b, 8); });
      put(0, Math.min(4, cap * 8 - bits.length)); while (bits.length % 8) bits.push(0);
      var cw = []; for (var i = 0; i < bits.length; i += 8) { var b = 0; for (var j = 0; j < 8; j++) b = (b << 1) | bits[i + j]; cw.push(b); }
      for (var pad = 0xEC; cw.length < cap; pad ^= 0xEC ^ 0x11) cw.push(pad);
      var blocks = [], ecs = [];
      for (var q = 0; q < nb; q++) { var d = cw.slice(q * dl, (q + 1) * dl); blocks.push(d); ecs.push(rsRem(d, ec)); }
      var all = [];
      for (var c = 0; c < dl; c++) blocks.forEach(function (d) { all.push(d[c]); });
      for (var c2 = 0; c2 < ec; c2++) ecs.forEach(function (e) { all.push(e[c2]); });
      var n = 17 + 4 * v, M = [], F = [];
      for (var y = 0; y < n; y++) { M.push(new Array(n).fill(false)); F.push(new Array(n).fill(false)); }
      function fn(x, y2, dark) { M[y2][x] = !!dark; F[y2][x] = true; }
      function finder(cx, cy) { for (var dy = -4; dy <= 4; dy++) for (var dx = -4; dx <= 4; dx++) { var x = cx + dx, y2 = cy + dy; if (x < 0 || y2 < 0 || x >= n || y2 >= n) continue; var di = Math.max(Math.abs(dx), Math.abs(dy)); fn(x, y2, di !== 2 && di !== 4); } }
      finder(3, 3); finder(n - 4, 3); finder(3, n - 4);
      for (var t = 0; t < n; t++) { fn(6, t, t % 2 === 0); fn(t, 6, t % 2 === 0); }
      var ap = AL[v];
      ap.forEach(function (ay) { ap.forEach(function (ax) {
        if ((ax === 6 && ay === 6) || (ax === 6 && ay === ap[ap.length - 1]) || (ax === ap[ap.length - 1] && ay === 6)) return;
        for (var dy = -2; dy <= 2; dy++) for (var dx = -2; dx <= 2; dx++) fn(ax + dx, ay + dy, Math.max(Math.abs(dx), Math.abs(dy)) !== 1);
      }); });
      function fmt(mask) {
        var data = mask, rem = data;                              /* уровень M = 00, затем 3 бита маски */
        for (var i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        var b = ((data << 10) | rem) ^ 0x5412;
        function g(i2) { return ((b >>> i2) & 1) === 1; }
        for (var i3 = 0; i3 <= 5; i3++) fn(8, i3, g(i3));
        fn(8, 7, g(6)); fn(8, 8, g(7)); fn(7, 8, g(8));
        for (var i4 = 9; i4 < 15; i4++) fn(14 - i4, 8, g(i4));
        for (var i5 = 0; i5 < 8; i5++) fn(n - 1 - i5, 8, g(i5));
        for (var i6 = 8; i6 < 15; i6++) fn(8, n - 15 + i6, g(i6));
        fn(8, n - 8, true);
      }
      fmt(0);                                                     /* резервируем области формата */
      var p = 0;
      for (var right = n - 1; right >= 1; right -= 2) {
        if (right === 6) right = 5;
        for (var vert = 0; vert < n; vert++) for (var j2 = 0; j2 < 2; j2++) {
          var x2 = right - j2, up = ((right + 1) & 2) === 0, y3 = up ? n - 1 - vert : vert;
          if (!F[y3][x2] && p < all.length * 8) { M[y3][x2] = ((all[p >>> 3] >>> (7 - (p & 7))) & 1) === 1; p++; }
        }
      }
      var MASK = [function (x, y) { return (x + y) % 2 === 0; }, function (x, y) { return y % 2 === 0; }, function (x) { return x % 3 === 0; },
        function (x, y) { return (x + y) % 3 === 0; }, function (x, y) { return (Math.floor(x / 3) + Math.floor(y / 2)) % 2 === 0; },
        function (x, y) { return x * y % 2 + x * y % 3 === 0; }, function (x, y) { return (x * y % 2 + x * y % 3) % 2 === 0; },
        function (x, y) { return ((x + y) % 2 + x * y % 3) % 2 === 0; }];
      function applyMask(m) { for (var y4 = 0; y4 < n; y4++) for (var x3 = 0; x3 < n; x3++) if (!F[y4][x3] && MASK[m](x3, y4)) M[y4][x3] = !M[y4][x3]; }
      function penalty() {
        var pn = 0, dark = 0;
        for (var a = 0; a < n; a++) for (var dir = 0; dir < 2; dir++) {
          var run = 1;
          for (var b2 = 1; b2 < n; b2++) {
            var cur = dir ? M[b2][a] : M[a][b2], prev = dir ? M[b2 - 1][a] : M[a][b2 - 1];
            if (cur === prev) { run++; if (run === 5) pn += 3; else if (run > 5) pn++; } else run = 1;
          }
        }
        for (var y5 = 0; y5 < n; y5++) for (var x4 = 0; x4 < n; x4++) {
          if (M[y5][x4]) dark++;
          if (x4 + 1 < n && y5 + 1 < n && M[y5][x4] === M[y5][x4 + 1] && M[y5][x4] === M[y5 + 1][x4] && M[y5][x4] === M[y5 + 1][x4 + 1]) pn += 3;
        }
        return pn + Math.floor(Math.abs(dark * 20 - n * n * 10) / (n * n)) * 10;
      }
      var best = 0, bestP = 1e9;
      for (var m = 0; m < 8; m++) { applyMask(m); fmt(m); var sc = penalty(); if (sc < bestP) { bestP = sc; best = m; } applyMask(m); }
      applyMask(best); fmt(best);
      return M;
    }
    return { make: make };
  })();
  window.__scQr = QR.make;

  function qrSvg(text) {
    var M = QR.make(text);
    if (!M) return '';
    var n = M.length, q = 3, d = '';
    for (var y = 0; y < n; y++) for (var x = 0; x < n; x++) if (M[y][x]) d += 'M' + (x + q) + ' ' + (y + q) + 'h1v1h-1z';
    return '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ' + (n + 2 * q) + ' ' + (n + 2 * q) + '" shape-rendering="crispEdges" role="img" ' +
      'aria-label="QR-код для входа"><rect width="100%" height="100%" fill="#fff"/><path d="' + d + '" fill="#050D1A"/></svg>';
  }

  var EYE_ON = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M2.5 12S6 5.5 12 5.5 21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12Z"/><circle cx="12" cy="12" r="3"/></svg>';
  var EYE_OFF = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M3 3l18 18"/><path d="M10.6 6.1A10.7 10.7 0 0 1 12 6c6 0 9.5 6 9.5 6a17.5 17.5 0 0 1-3.2 4.1"/><path d="M6.3 7.6A17 17 0 0 0 2.5 12S6 18 12 18c1.4 0 2.7-.3 3.9-.8"/><path d="M9.9 9.9a3 3 0 0 0 4.2 4.2"/></svg>';
  var AU_CSS = '#sc-auth{position:fixed;left:0;right:0;top:34px;bottom:0;z-index:50;overflow-y:auto;background:#071321;padding:0;box-sizing:border-box;display:none;color:#F5F7FA;isolation:isolate;font-family:Inter,-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif}' +
    '#sc-auth.on{display:block}#sc-auth.hold{display:none}' +
    '#sc-auth .sc-au-transition{display:none}' +
    '#sc-auth.sc-au-finishing .sc-au-login{display:none}' +
    '#sc-auth.sc-au-finishing .sc-au-transition{display:grid;min-height:100%;place-content:center;text-align:center;color:#C9D1DA;font-size:15px;font-weight:600}' +
    '#sc-auth .sc-au-login{display:flex;flex-direction:column;min-height:100%;padding:26px 20px 22px;box-sizing:border-box;position:relative;overflow:hidden;background:radial-gradient(ellipse at 50% 20%,rgba(56,189,248,.16),transparent 42%),radial-gradient(ellipse at 50% 100%,rgba(14,165,233,.10),transparent 44%),linear-gradient(180deg,#0B1422 0%,#090E17 56%,#0A1320 100%)}' +
    '#sc-auth .sc-au-pattern{position:absolute;inset:0;width:100%;height:100%;opacity:.045;pointer-events:none;z-index:0}' +
    '#sc-auth .sc-au-body{flex:1 1 auto;display:flex;flex-direction:column;align-items:center;padding-top:3.5vh;position:relative;z-index:1}' +
    '#sc-auth .sc-au-login::before{content:"";position:absolute;inset:auto -28% 18% -28%;height:220px;background:radial-gradient(ellipse at 50% 50%,rgba(60,171,205,.12),transparent 66%);filter:blur(16px);pointer-events:none;z-index:0}' +
    '#sc-auth .sc-au-login::after{content:"";position:absolute;left:14%;right:14%;bottom:118px;height:1px;background:linear-gradient(90deg,transparent,rgba(132,214,231,.18),rgba(125,211,252,.18),transparent);pointer-events:none;z-index:0}' +
    '#sc-auth .sc-au-kicker{font-size:10px;letter-spacing:.18em;font-weight:800;color:#78C7DC;margin:0 0 14px;opacity:.88}#sc-auth .sc-au-kicker span{color:#BFE9FF;margin:0 4px}' +
    '#sc-auth .sc-au-logo{width:142px;height:142px;border-radius:50%;display:block;object-fit:cover;margin:0 0 20px;box-shadow:0 0 0 7px rgba(114,211,239,.08),0 16px 38px rgba(0,0,0,.42),0 0 38px rgba(79,192,226,.24);animation:scAuthWolf 4.2s ease-in-out infinite}' +
    '@keyframes scAuthWolf{0%,100%{transform:translateY(0) scale(.985)}50%{transform:translateY(-5px) scale(1.02)}}' +
    '#sc-auth h1{font-size:26px;line-height:1.18;font-weight:800;color:#F8FBFF;margin:0;text-align:center;letter-spacing:-.02em;text-shadow:0 2px 18px rgba(95,197,225,.12)}' +
    '#sc-auth .sc-au-sub{font-size:15px;line-height:1.45;font-weight:500;color:#A9BDCA;margin:10px 0 0;text-align:center;max-width:330px}' +
    '#sc-auth .sc-au-field{position:relative;width:100%;max-width:420px;margin:26px 0 0}' +
    '#sc-auth .sc-au-in{width:100%;box-sizing:border-box;min-height:58px;border-radius:16px;border:1px solid rgba(151,196,215,.24);background:rgba(7,16,27,.78);color:#FFFFFF;box-shadow:inset 0 1px 0 rgba(255,255,255,.04),0 12px 30px rgba(0,0,0,.14);font-family:inherit;font-size:16px;font-weight:500;padding:0 54px 0 18px}' +
    '#sc-auth .sc-au-in::placeholder{color:#8FA7B7;font-weight:500;opacity:1}' +
    '#sc-auth .sc-au-in:focus{outline:none;border-color:#7FD8F0;box-shadow:0 0 0 3px rgba(127,216,240,.18),inset 0 1px 0 rgba(255,255,255,.06)}' +
    '#sc-auth .sc-au-eye{position:absolute;right:6px;top:50%;transform:translateY(-50%);width:44px;height:44px;display:grid;place-items:center;border:0;background:transparent;color:#EDEDED;cursor:pointer;border-radius:10px;padding:0}' +
    '#sc-auth .sc-au-eye:hover{background:rgba(255,255,255,.06)}#sc-auth .sc-au-eye svg{width:24px;height:24px}' +
    '#sc-auth #sc-au-msg{width:100%;max-width:420px;box-sizing:border-box;text-align:center;font-size:13.5px;font-weight:600;line-height:1.4;margin:10px 0 0;min-height:0}' +
    '#sc-auth #sc-au-msg:empty{display:none}' +
    '#sc-auth .sc-au-consent{font-size:13.5px;line-height:1.5;font-weight:500;color:#91A8B6;text-align:center;margin:22px 0 0;max-width:360px}' +
    '#sc-auth .sc-au-consent a{color:#7DD3FC;font-weight:700;text-decoration:underline;text-underline-offset:2px}' +
    '#sc-auth .sc-au-hint{font-size:13.5px;line-height:1.55;font-weight:500;color:#91A8B6;text-align:center;margin:14px 0 0;max-width:360px}' +
    '#sc-auth .sc-au-hint a{color:#7DD3FC;font-weight:700;text-decoration:none}' +
    '#sc-auth .sc-au-help{margin:16px 0 0;border:0;background:transparent;color:#FFFFFF;font-family:inherit;font-size:15px;font-weight:700;cursor:pointer;padding:8px 12px}' +
    '#sc-auth .sc-au-help:hover{color:#7DD3FC}' +
    '#sc-auth .sc-au-trust{position:relative;z-index:1;display:flex;align-items:center;justify-content:center;gap:8px;margin:6px auto 0;color:#7FA7B7;font-size:11.5px;font-weight:700;letter-spacing:.01em;text-align:center}' +
    '#sc-auth .sc-au-trust span{color:#BFE9FF;font-size:13px;text-shadow:0 0 12px rgba(125,211,252,.45)}' +
    '#sc-auth .sc-au-actions{display:grid;gap:10px;width:100%;max-width:420px;margin:20px auto 0;padding-top:10px;position:relative;z-index:1}' +
    '.sc-au-b{min-height:54px;border-radius:16px;border:1px solid rgba(255,255,255,.06);background:rgba(255,255,255,.08);color:#FFFFFF;box-shadow:0 10px 24px rgba(0,0,0,.14);font-family:inherit;font-size:16px;font-weight:700;cursor:pointer;padding:0 16px;display:flex;align-items:center;justify-content:center;gap:9px}' +
    '.sc-au-b:hover{background:rgba(255,255,255,.13)}' +
    '.sc-au-b.p{background:linear-gradient(135deg,#00D2FF 0%,#0284C7 100%);color:#F7FCFF;font-weight:800;font-size:17px;border-color:rgba(186,230,253,.38);box-shadow:0 10px 26px rgba(14,165,233,.28)}' +
    '.sc-au-b.p:hover{filter:brightness(1.06);background:linear-gradient(135deg,#22D3EE 0%,#0369A1 100%)}' +
    '.sc-au-b.tg svg{width:19px;height:19px;fill:currentColor;flex:none}' +
    '.sc-au-b:disabled{opacity:.55;cursor:default}' +
    '.sc-au-b:focus-visible,.sc-au-in:focus-visible,.sc-au-eye:focus-visible{outline:2px solid #7DD3FC;outline-offset:2px}' +
    '#sc-auth #sc-au-msg.er{color:#FF9A9A}#sc-auth #sc-au-msg.wt{color:#9BDCF8}' +
    '#sc-au-help{position:fixed;left:0;right:0;top:0;bottom:0;z-index:60;background:rgba(0,0,0,.75);display:none;align-items:center;justify-content:center;padding:18px}' +
    '#sc-au-help.on{display:flex}#sc-au-help .box{background:#242424;border:1px solid #383838;border-radius:18px;padding:18px;max-width:420px;text-align:left;font-size:13.5px;line-height:1.6;color:#F5F5F5}' +
    '#sc-au-help .t{display:block;font-size:16px;font-weight:800;margin-bottom:8px}#sc-au-help p{margin:0 0 8px}';

  function auBuild() {
    var st = document.createElement('style'); st.id = 'scc-au-css'; st.textContent = AU_CSS;
    (document.head || document.documentElement).appendChild(st);
    var el = document.createElement('div'); el.id = 'sc-auth';
    el.innerHTML = '<div class="sc-au-login sc-au-sota"><svg class="sc-au-pattern" viewBox="0 0 360 640" preserveAspectRatio="none" aria-hidden="true"><defs><pattern id="sc-au-snow" width="120" height="120" patternUnits="userSpaceOnUse"><g fill="none" stroke="#7DD3FC" stroke-width="1"><path d="M60 18v84M18 60h84M30 30l60 60M90 30 30 90"/><path d="m60 18-7 12m7-12 7 12M60 102l-7-12m7 12 7-12M18 60l12-7m-12 7 12 7M102 60 90 53m12 7-12 7"/></g></pattern></defs><rect width="360" height="640" fill="url(#sc-au-snow)"/></svg>' +
      '<div class="sc-au-body">' +
      '<div class="sc-au-kicker">SIBERIA CONNECT <span>•</span> SECURE ACCESS</div>' +
      '<img class="sc-au-logo" src="https://sc-assets.local/wolf-howl.webp" alt="Siberia Connect — ледяной волк">' +
      '<h1 id="sc-au-h2">Вход по ключу доступа</h1>' +
      '<p class="sc-au-sub">Уникальный ключ, выданный вам для подключения</p>' +
      '<div class="sc-au-field"><input id="sc-au-in" class="sc-au-in" type="password" autocomplete="off" spellcheck="false" aria-label="Ключ доступа" placeholder="Введите ключ доступа">' +
      '<button type="button" class="sc-au-eye" id="sc-au-eye" aria-label="Показать ключ" aria-pressed="false">' + EYE_ON + '</button></div>' +
      '<div id="sc-au-msg" class="sc-rd-msg" role="status" aria-live="polite"></div>' +
      '<p class="sc-au-consent">Подтверждая вход, вы соглашаетесь с нашей <a href="https://sibir-cloud-api.site/privacy" onclick="scOpenAuthLink(event,this.href)">политикой конфиденциальности</a></p>' +
      '<p class="sc-au-hint">Ключ можно получить в личном кабинете <a href="https://sibir-cloud-api.site/account" onclick="scOpenAuthLink(event,this.href)">sibir-cloud-api.site</a> или в телеграм-боте <a href="https://t.me/SibirConnectBot" onclick="scOpenAuthLink(event,this.href)">@SibirConnectBot</a></p>' +
      '<button type="button" class="sc-au-help" id="sc-au-help">Нужна помощь?</button>' +
      '</div>' +
      '<div class="sc-au-trust"><span>✦</span> Защищённое подключение Siberia Connect</div>' +
      '<div class="sc-au-actions">' +
      '<button type="button" class="sc-au-b p" id="sc-au-go">Продолжить</button>' +
      '<button type="button" class="sc-au-b tg" id="sc-au-open"><svg viewBox="0 0 24 24" aria-hidden="true"><path d="M3 11.5 21 4l-4.8 16-5.2-4.3-3 2.8 1-5.1L17 8 3 11.5Z"/></svg>Войти через Telegram</button>' +
      '</div></div>' +
      '<div class="sc-au-transition" role="status">Открываем Siberia Connect…</div>';
    document.body.appendChild(el);
    var inp = $('sc-au-in');
    inp.addEventListener('keydown', function (e) { if (e.key === 'Enter') auGo(); });
    inp.addEventListener('paste', function () { setTimeout(function () { inp.value = inp.value.trim(); }, 0); });
    $('sc-au-go').addEventListener('click', auGo);
    $('sc-au-open').addEventListener('click', auTelegram);
    $('sc-au-eye').addEventListener('click', function () {
      var show = inp.type === 'password';
      inp.type = show ? 'text' : 'password';
      var eye = $('sc-au-eye');
      eye.innerHTML = show ? EYE_OFF : EYE_ON;
      eye.setAttribute('aria-label', show ? 'Скрыть ключ' : 'Показать ключ');
      eye.setAttribute('aria-pressed', show ? 'true' : 'false');
      inp.focus();
    });
    $('sc-au-help').addEventListener('click', function () { window.scOpenAuthLink(null, 'https://t.me/SibirHelpBot'); });
    return el;
  }
  window.scOpenAuthLink = function (e, url) { try { if (e) e.preventDefault(); window.SCNative.openExternal(url); } catch (x) { try { location.href = url; } catch (y) {} } };
  async function auTelegram() {
    var button = $('sc-au-open');
    if (!button || button.disabled || rdBusy) return;
    button.disabled = true;
    rdMsg('');
    try {
      // Кабинет уже обрабатывает login_start и login_poll. Запускаем его действующую кнопку.
      var link = $('lgbtn');
      var pending = typeof LG !== 'undefined' && LG && Date.now() < LG.until;
      if ((!link || !pending) && typeof showLogin === 'function') {
        await showLogin();
        link = $('lgbtn');
      }
      if (!link) {
        rdMsg('Не удалось подготовить вход через Telegram. Попробуйте ещё раз.', 'er');
        return;
      }
      if (!button.closest('#sc-auth.on:not(.hold)') || window.SCNative.loggedIn() || rdBusy) return;
      link.click();
      rdMsg('Подтвердите вход в Telegram.');
    } catch (e) {
      rdMsg('Не удалось открыть Telegram. Попробуйте ещё раз.', 'er');
    } finally {
      button.disabled = false;
    }
  }

  function auGo() {
    var i = $('sc-au-in');
    if (!i || rdBusy) return;
    var v = i.value.replace(/[\u200B-\u200F\u2060\uFEFF]/g, '').trim();
    i.value = v;
    if (!v) { rdMsg('Вставьте мастер-ключ', 'er'); i.focus(); return; }
    rdState(true); rdMsg('');
    try { window.SCNative.redeem(v); } catch (e) { rdState(false); rdMsg('Обновите приложение', 'er'); }
  }
  function auOv(txt, showBtn) {
    var q = $('sc-au-qr'); if (!q) return;
    q.classList.toggle('ov', !!txt);
    var t = $('sc-au-ovt'), b = $('sc-au-new');
    if (t) t.textContent = txt || '';
    if (b) b.style.display = showBtn ? '' : 'none';
    if (showBtn && b) { try { b.focus(); } catch (e) {} }
  }
  function auStop() { if (AU.timer) { clearTimeout(AU.timer); AU.timer = 0; } }
  function auPost(path, body) {
    return fetch(API + path, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body), cache: 'no-store' })
      .then(function (r) { return r.json().catch(function () { return {}; }); });
  }
  function auNew() {
    auStop(); AU.pair = null; AU.phase = 'loading'; AU.lastTry = Date.now();
    $('sc-au-img').innerHTML = ''; $('sc-au-code').textContent = ''; $('sc-au-cap').style.display = 'none'; $('sc-au-open').style.display = 'none';
    auOv('Готовим код…', false);
    var did = '';
    try { did = window.SCNative.deviceId() || ''; } catch (e) {}
    if (!did) { AU.phase = 'error'; auOv('Обновите приложение, чтобы войти по QR', false); return; }
    auPost('tv/pair/start', { did: did, device_name: (ANDROID ? 'Android · ' : 'Windows · ') + (window.SCNative.version ? 'Siberia Connect ' + window.SCNative.version() : 'ПК') }).then(function (d) {
      if (!d || !d.ok || !d.pair_id) { AU.phase = 'error'; auOv((d && d.error) || 'Не удалось получить код. Проверьте интернет.', true); return; }
      AU.pair = d; AU.ends = Date.now() + (d.expires_in || 600) * 1000; AU.phase = 'wait';
      $('sc-au-img').innerHTML = qrSvg(d.qr_url);
      $('sc-au-code').textContent = d.user_code || ''; $('sc-au-cap').style.display = ''; $('sc-au-open').style.display = '';
      auOv('', false); auSchedule();
    }).catch(function () { AU.phase = 'error'; auOv('Не удалось получить код. Проверьте интернет.', true); });
  }
  function auSchedule() {
    auStop();
    if (AU.phase !== 'wait' || !AU.pair) return;
    AU.timer = setTimeout(auPoll, Math.max(2, Math.min(10, AU.pair.interval || 3)) * 1000);
  }
  function auPoll() {
    AU.timer = 0;
    if (AU.phase !== 'wait' || !AU.pair) return;
    if (Date.now() >= AU.ends) { AU.phase = 'expired'; AU.pair = null; auOv('Время действия кода вышло', true); return; }
    var p = AU.pair;
    auPost('tv/pair/poll', { pair_id: p.pair_id, device_secret: p.device_secret }).then(function (d) {
      if (AU.pair !== p || AU.phase !== 'wait') return;                      // за время запроса экран закрыли / код обновили
      if (d && d.ok && d.state === 'approved' && d.token) {
        AU.phase = 'done'; AU.pair = null; auStop(); auOv('Подтверждено! Входим…', false);
        try { localStorage.setItem('sc_tok', String(d.token)); } catch (e) {}
        setTimeout(function () { location.reload(); }, 900);
        return;
      }
      if (d && d.ok && d.state && d.state !== 'pending') { AU.phase = 'expired'; AU.pair = null; auOv('Время действия кода вышло', true); return; }
      auSchedule();
    }).catch(function () { if (AU.pair === p) auSchedule(); });             // нет связи — повторим
  }
  /* Мост может получить токен раньше, чем кабинет заменит разметку входа главным экраном. */
  function authTick() {
    var need = false;
    try { need = !window.SCNative.loggedIn(); } catch (e) {}
    var finishing = !need && !!$('lgbox');
    var el = $('sc-auth') || (need || finishing ? auBuild() : null);
    if (!el) return;
    var sh = $('wsheet');
    el.classList.toggle('sc-au-finishing', finishing);
    el.classList.toggle('on', need || finishing);
    el.classList.toggle('hold', need && !!sh && sh.classList.contains('on'));
  }
  document.addEventListener('visibilitychange', function () { if (document.hidden) auStop(); else setTimeout(authTick, 0); });

  /* ───── 1.6.0: «снежинка» ─────
     1) Страница ставит html.paused (все анимации замирают), когда document.hidden, и снимает по visibilitychange. После сворачивания
        в трей / сна / смены окна WebView2 может не прислать обратное событие — кнопка так и остаётся «замороженной».
        Поэтому видимое окно само снимает паузу и перезапускает анимации кнопки (раз в 300 мс — вместе с sync, и по событиям).
     2) Кольца и волна лежат над/рядом с кнопкой: им нельзя ловить клики (иначе кольцо с анимацией перехватывает нажатие). */
  var FLAKE_CSS = 'html.win.scc .wzring,html.win.scc .wzring2,html.win.scc .wtick,html.win.scc .wwave{pointer-events:none}' +
    'html.win.scc .worb{z-index:1;touch-action:manipulation;-webkit-tap-highlight-color:transparent}' +
    'html.win.scc .worb:focus{outline:none}html.win.scc .worb:focus-visible{outline:2px solid #7FD3FF;outline-offset:6px}';
  function kickFlake() {
    var o = $('worb');
    if (!o) return;
    try {
      o.style.animation = 'none';
      var s = o.firstElementChild;
      if (s && s.style) s.style.animation = 'none';
      void o.offsetWidth;
      o.style.animation = '';
      if (s && s.style) s.style.animation = '';
    } catch (e) {}
  }
  function unfreeze() {
    var d = document.documentElement;
    if (!document.hidden && d.classList.contains('paused')) { d.classList.remove('paused'); kickFlake(); }
  }

  var RD_CSS = '.sc-rd-in{width:100%;box-sizing:border-box;min-height:48px;border-radius:14px;border:1px solid rgba(140,200,255,.3);' +
    'background:rgba(0,0,0,.25);color:#fff;font-size:15px;padding:0 14px;margin:6px 0 4px}.sc-rd-in:focus{outline:none;border-color:#7fd3ff;' +
    'box-shadow:0 0 0 3px rgba(127,211,255,.2)}.sc-rd-p{text-align:left;font-size:13px;line-height:1.55}.sc-rd-p code{font-size:12px}' +
    '.sc-rd-msg{min-height:20px;font-size:13px;margin:4px 0 8px}.sc-rd-msg.er{color:#ff8a8a}.sc-rd-msg.wt{color:#7fd3ff}' +
    '.sc-rd-fab{position:fixed;left:50%;transform:translateX(-50%);bottom:84px;z-index:60;border:1px solid rgba(127,211,255,.35);' +
    'background:rgba(10,30,70,.92);color:#cfeaff;border-radius:22px;padding:10px 18px;font-size:14px;cursor:pointer;display:none}' +
    '.sc-rd-fab.on{display:block}.sc-rd-fab:focus-visible{outline:2px solid #7fd3ff;outline-offset:2px}';
  function rdFab() {
    var f = $('sc-rd-fab');
    if (!f) {
      f = document.createElement('button');
      f.id = 'sc-rd-fab'; f.type = 'button'; f.className = 'sc-rd-fab'; f.textContent = '🔑 Ключ или код';
      f.addEventListener('click', function () { window.scRedeemOpen(); });
      document.body.appendChild(f);
    }
    var on = false;
    try { on = !window.SCNative.loggedIn() && !document.getElementById('wsheet')?.classList.contains('on'); } catch (e) {}
    f.classList.toggle('on', on);
  }

  /* ───── правки текстов и реферальная карточка ───── */
  var TITLE = { 'Защищено': 'Подключено', 'Нажми на снежинку': 'Отключено', 'Нажми на волка': 'Отключено' };

  /* ───── таймер подключения (компактно, под волком) ───── */
  function pad2(n) { return (n < 10 ? '0' : '') + n; }
  function timerTick() {
    var el = document.getElementById('sc-timer');
    if (!el) return;
    var c = document.getElementById('wcenter');
    var on = !!c && c.classList.contains('wst-on');
    if (!on) { if (el.classList.contains('on')) { el.classList.remove('on'); el.textContent = ''; } return; }
    var st = null;
    try { st = JSON.parse(window.SCNative.stats()); } catch (e) {}
    if (!st || !st.since) { el.classList.remove('on'); return; }
    var t = Math.max(0, Math.floor((Date.now() - st.since) / 1000));
    var txt = pad2(Math.floor(t / 3600)) + ':' + pad2(Math.floor(t % 3600 / 60)) + ':' + pad2(t % 60);
    if (el.textContent !== txt) el.textContent = txt;
    el.classList.add('on');
  }
  function ensureTimer() {
    var c = document.getElementById('wcenter');
    if (!c) return;
    if (!document.getElementById('sc-timer')) {
      var tm = document.createElement('div');
      tm.id = 'sc-timer'; tm.className = 'sc-timer'; tm.setAttribute('aria-label', 'Время подключения');
      var wt = document.getElementById('wtitle');
      if (wt && wt.parentNode === c) c.insertBefore(tm, wt.nextSibling); else c.appendChild(tm);
    }
    timerTick();
  }

  function ensureQuickAccess() {
    var c = document.getElementById('wcenter');
    if (!c) return;
    var q = document.getElementById('sc-quick');
    if (!q) {
      q = document.createElement('section');
      q.id = 'sc-quick'; q.className = 'sc-quick';
      c.appendChild(q);
    }
    var all = pkList().filter(function (x) { return !x.auto; });
    var list = [], seen = {};
    for (var i = 0; i < all.length && list.length < 3; i++) {
      var key = ccOf(all[i].name) || all[i].name;
      if (seen[key]) continue;
      seen[key] = 1; list.push(all[i]);
    }
    var active = list.filter(function (x) { return x.selected; })[0] || list[0];
    var sig = list.map(function (s) { return s.guid + '|' + s.name; }).join('~') + '#' + (active ? active.guid : '');
    if (q.getAttribute('data-h') === sig) return;   // не пересобираем DOM на каждом sync — иначе MutationObserver зацикливается
    q.setAttribute('data-h', sig);
    q.innerHTML = '<div class="sc-quick-title"><span class="sc-quick-bolt">⚡</span> Лучшие сервера</div><div class="sc-quick-list">' +
      (list.length ? list.map(function (s) {
        var cc = ccOf(s.name), label = s.name.replace(/^\s*(?:[\uD83C][\uDDE6-\uDDFF]){2}\s*/, '').split('—')[0].trim() || countryOf(flagEmoji(s.name));
        return '<button type="button" class="sc-quick-item' + (active && active.guid === s.guid ? ' active' : '') + '" data-guid="' + esc(s.guid) + '" aria-label="Выбрать ' + esc(label) + '"><span class="sc-quick-icon">' + (flagSvg(cc) || '🌐') + '</span></button>';
      }).join('') : '<span class="sc-quick-empty">Серверы появятся после входа</span>') + '</div>' +
      (active ? '<div class="sc-quick-name">' + esc(active.name.replace(/^\s*(?:[\uD83C][\uDDE6-\uDDFF]){2}\s*/, '').split('—')[0].trim() || countryOf(flagEmoji(active.name)) || active.name) + '</div>' : '');
    q.querySelectorAll('[data-guid]').forEach(function (b) { b.addEventListener('click', function () { try { window.scPkSel(b.getAttribute('data-guid')); } catch (e) {} }); });
  }

  /* ───── выбор локации в стиле Sota: страны, флаги, избранное ───── */
  var CO = { FI: 'Финляндия', NL: 'Нидерланды', KZ: 'Казахстан', RU: 'Россия', DE: 'Германия', PL: 'Польша', SE: 'Швеция', LV: 'Латвия', LT: 'Литва', EE: 'Эстония', TH: 'Таиланд', TR: 'Турция', US: 'США', GB: 'Великобритания', FR: 'Франция', AR: 'Аргентина', KR: 'Южная Корея', JP: 'Япония', SG: 'Сингапур', HK: 'Гонконг', AE: 'ОАЭ', CH: 'Швейцария', AT: 'Австрия', CZ: 'Чехия', RO: 'Румыния', BG: 'Болгария', MD: 'Молдавия', UA: 'Украина', GE: 'Грузия', AM: 'Армения', UZ: 'Узбекистан', KG: 'Кыргызстан', IL: 'Израиль', CA: 'Канада', AU: 'Австралия', IN: 'Индия', BR: 'Бразилия', ES: 'Испания', IT: 'Италия', PT: 'Португалия', BE: 'Бельгия', DK: 'Дания', NO: 'Норвегия', IE: 'Ирландия', IS: 'Исландия', MX: 'Мексика', VN: 'Вьетнам', ID: 'Индонезия', MY: 'Малайзия', PH: 'Филиппины', TW: 'Тайвань' };
  function flagEmoji(name) { var m = String(name || '').match(/^\s*((?:[\uD83C][\uDDE6-\uDDFF]){2})/); return m ? m[1] : ''; }
  /* В Windows WebView2 флаги-эмодзи рисуются буквами (RU/FI), поэтому рисуем флаги SVG. */
  var FL = {
    RU: '<rect width="24" height="8" fill="#fff"/><rect y="8" width="24" height="8" fill="#0039A6"/><rect y="16" width="24" height="8" fill="#D52B1E"/>',
    FI: '<rect width="24" height="24" fill="#fff"/><rect x="7" width="4.5" height="24" fill="#003580"/><rect y="9.75" width="24" height="4.5" fill="#003580"/>',
    NL: '<rect width="24" height="8" fill="#AE1C28"/><rect y="8" width="24" height="8" fill="#fff"/><rect y="16" width="24" height="8" fill="#21468B"/>',
    KZ: '<rect width="24" height="24" fill="#00AFCA"/><circle cx="12" cy="12" r="4.2" fill="#FEC50C"/>',
    DE: '<rect width="24" height="8" fill="#111"/><rect y="8" width="24" height="8" fill="#DD0000"/><rect y="16" width="24" height="8" fill="#FFCE00"/>',
    PL: '<rect width="24" height="12" fill="#fff"/><rect y="12" width="24" height="12" fill="#DC143C"/>',
    FR: '<rect width="8" height="24" fill="#0055A4"/><rect x="8" width="8" height="24" fill="#fff"/><rect x="16" width="8" height="24" fill="#EF4135"/>',
    SE: '<rect width="24" height="24" fill="#006AA7"/><rect x="7" width="4.5" height="24" fill="#FECC00"/><rect y="9.75" width="24" height="4.5" fill="#FECC00"/>',
    UA: '<rect width="24" height="12" fill="#0057B7"/><rect y="12" width="24" height="12" fill="#FFD700"/>',
    LV: '<rect width="24" height="24" fill="#7B1E2B"/><rect y="9.5" width="24" height="5" fill="#fff"/>',
    LT: '<rect width="24" height="8" fill="#FDB913"/><rect y="8" width="24" height="8" fill="#006A44"/><rect y="16" width="24" height="8" fill="#C1272D"/>',
    EE: '<rect width="24" height="8" fill="#0072CE"/><rect y="8" width="24" height="8" fill="#111"/><rect y="16" width="24" height="8" fill="#fff"/>',
    US: '<rect width="24" height="24" fill="#fff"/><rect width="24" height="3.4" fill="#B22234"/><rect y="6.8" width="24" height="3.4" fill="#B22234"/><rect y="13.6" width="24" height="3.4" fill="#B22234"/><rect y="20.4" width="24" height="3.6" fill="#B22234"/><rect width="11" height="11" fill="#3C3B6E"/>',
    GB: '<rect width="24" height="24" fill="#012169"/><path d="M0 0l24 24M24 0L0 24" stroke="#fff" stroke-width="4.5"/><path d="M0 0l24 24M24 0L0 24" stroke="#C8102E" stroke-width="2.2"/><path d="M12 0v24M0 12h24" stroke="#fff" stroke-width="7"/><path d="M12 0v24M0 12h24" stroke="#C8102E" stroke-width="4"/>',
    TR: '<rect width="24" height="24" fill="#E30A17"/><circle cx="9" cy="12" r="5.5" fill="#fff"/><circle cx="10.6" cy="12" r="4.4" fill="#E30A17"/><circle cx="15" cy="12" r="1.6" fill="#fff"/>'
  };
  function ccOf(name) {
    var m = String(name || '').match(/^\s*((?:[\uD83C][\uDDE6-\uDDFF]){2})/);
    if (!m) return '';
    var a = m[1].codePointAt(0) - 0x1F1E6, b = m[1].codePointAt(2) - 0x1F1E6;
    if (a < 0 || a > 25 || b < 0 || b > 25) return '';
    return String.fromCharCode(65 + a) + String.fromCharCode(65 + b);
  }
  function flagSvg(cc) { var f = FL[cc]; return f ? '<svg viewBox="0 0 24 24" preserveAspectRatio="xMidYMid slice" aria-hidden="true">' + f + '</svg>' : ''; }
  function flagHtml(flag, cc) { var s = flagSvg(cc || ''); return s || '<em>' + esc(cc || '🌍') + '</em>'; }
  function countryOf(flag) {
    if (!flag || flag.length < 4) return 'Другие';
    var a = flag.codePointAt(0) - 0x1F1E6, b = flag.codePointAt(2) - 0x1F1E6;
    if (a < 0 || a > 25 || b < 0 || b > 25) return 'Другие';
    var cc = String.fromCharCode(65 + a) + String.fromCharCode(65 + b);
    return CO[cc] || cc;
  }
  function srvWord(n) { var m = n % 10, h = n % 100; return (m === 1 && h !== 11) ? 'сервер' : ((m >= 2 && m <= 4) && (h < 12 || h > 14)) ? 'сервера' : 'серверов'; }
  var PK = { open: null };
  function pkFavs() { try { var a = JSON.parse(localStorage.getItem('sc_fav_loc') || '[]'); return Array.isArray(a) ? a : []; } catch (e) { return []; } }
  function pkSave(a) { try { localStorage.setItem('sc_fav_loc', JSON.stringify(a)); } catch (e) {} }
  function pkList() { try { return JSON.parse(window.SCNative.servers()) || []; } catch (e) { return []; } }
  function pkHtml() {
    var l = pkList();
    var auto = l.filter(function (x) { return x.auto; })[0] || null;
    var rest = l.filter(function (x) { return !x.auto; });
    var groups = {}, order = [];
    rest.forEach(function (s) {
      var f = flagEmoji(s.name) || '🌍';
      if (!groups[f]) { groups[f] = { flag: f, cc: ccOf(s.name), name: countryOf(f), items: [] }; order.push(f); }
      groups[f].items.push(s);
    });
    var favs = pkFavs();
    order.sort(function (a, b) { var fa = favs.indexOf(a) >= 0, fb = favs.indexOf(b) >= 0; return fa !== fb ? (fa ? -1 : 1) : 0; });
    var star = '<path d="m12 3 2.7 5.6 6.1.8-4.5 4.3 1.1 6.1L12 16.9 6.6 19.8l1.1-6.1L3.2 9.4l6.1-.8z"';
    var chk = '<path d="m5 12 5 5 9-10"/>';
    var h = '<div class="sc-pk"><div class="sc-pk-h">' +
      '<button type="button" class="sc-pk-ic" onclick="closeSheet()" aria-label="Назад">' + svg('<path d="M19 12H5M12 19l-7-7 7-7"/>') + '</button>' +
      '<b>Выбор локации</b>' +
      '<button type="button" class="sc-pk-ic" onclick="scPkRefresh()" aria-label="Обновить список">' + svg('<path d="M20 11a8 8 0 1 0-2.3 5.7M20 5v6h-6"/>') + '</button>' +
      '</div><div class="sc-pk-list">';
    if (auto) {
      h += '<div class="sc-pk-row sc-pk-best" onclick="scPkSel(\'' + esc(auto.guid) + '\')">' +
        '<span class="sc-pk-flag">⚡</span>' +
        '<button type="button" class="sc-pk-k"><b>Лучший сервер</b><small>' + (auto.selected ? 'выбран сейчас' : 'подберу самый быстрый') + '</small></button>' +
        (auto.selected ? '<span class="sc-pk-ch" style="color:#7DD3FC;transform:none">' + svg(chk) + '</span>' : '') +
        '</div>';
    }
    h += order.map(function (f) {
      var g = groups[f], fav = favs.indexOf(f) >= 0, op = PK.open === f;
      return '<div class="sc-pk-row' + (op ? ' open' : '') + '">' +
        '<span class="sc-pk-flag">' + (g.cc ? flagHtml(f, g.cc) : '🌐') + '</span>' +
        '<button type="button" class="sc-pk-k" onclick="scPkOpen(\'' + esc(f) + '\')"><b>' + esc(g.name) + '</b><small>' + g.items.length + ' ' + srvWord(g.items.length) + '</small></button>' +
        '<button type="button" class="sc-pk-fav' + (fav ? ' on' : '') + '" onclick="scPkFav(\'' + esc(f) + '\',event)" aria-label="В избранное">' + svg(star + (fav ? ' fill="currentColor"' : '') + '/>') + '</button>' +
        '<span class="sc-pk-ch" onclick="scPkOpen(\'' + esc(f) + '\')">' + svg('<path d="m6 9 6 6 6-6"/>') + '</span>' +
        '</div>' +
        (op ? '<div class="sc-pk-sub">' + g.items.map(function (s) {
          var nm = s.name.replace(/^\s*(?:[\uD83C][\uDDE6-\uDDFF]){2}\s*/, '') || s.name;
          return '<button type="button" class="sc-pk-srv' + (s.selected ? ' sel' : '') + '" onclick="scPkSel(\'' + esc(s.guid) + '\')"><i></i>' + esc(nm) + '</button>';
        }).join('') + '</div>' : '');
    }).join('');
    h += '</div></div>';
    return h;
  }
  function pkRender() {
    var w = $('wsheet');
    if (!w) return;
    var b = w.querySelector('.wshb');
    if (b) b.innerHTML = pkHtml();
  }
  function pkPick() {
    var l = pkList();
    if (!l.length) {
      try { if (typeof D !== 'undefined' && D && D.link) window.SCNative.setSub(D.link); } catch (e) {}
      try { toast('Загружаю серверы…'); } catch (e) {}
      return;
    }
    PK.open = null;
    try { sheet(pkHtml()); } catch (e) {}
  }
  window.scPkOpen = function (f) { PK.open = PK.open === f ? null : f; pkRender(); };
  window.scPkFav = function (f, ev) {
    try { if (ev && ev.stopPropagation) ev.stopPropagation(); } catch (e) {}
    var a = pkFavs(), i = a.indexOf(f);
    if (i >= 0) a.splice(i, 1); else a.push(f);
    pkSave(a); pkRender();
  };
  window.scPkSel = function (g) {
    try { closeSheet(); } catch (e) {}
    try { window.SCNative.select(g); } catch (e) {}
  };
  window.scPkRefresh = function () {
    try { if (typeof D !== 'undefined' && D && D.link) window.SCNative.setSub(D.link); } catch (e) {}
    try { toast('Обновляю список серверов…'); } catch (e) {}
    try { closeSheet(); } catch (e) {}
  };

  function tidy() {
    var t = $('wtitle');
    if (t && TITLE[t.textContent]) t.textContent = TITLE[t.textContent];

    var wolf = $('worb');
    if (wolf) {
      wolf.setAttribute('role', 'button');
      wolf.setAttribute('tabindex', '0');
      wolf.setAttribute('aria-label', t && t.textContent === 'Подключено' ? 'Отключить VPN' : 'Подключить VPN');
      wolf.removeAttribute('title');
    }

    var ip = $('wip');
    if (ip && !ip.querySelector('.scip')) {
      var sm = ip.querySelector('small'), addr = '';
      for (var n = ip.firstChild; n; n = n.nextSibling) if (n.nodeType === 3) addr += n.textContent;
      addr = addr.trim() || '—';
      var tx = sm ? sm.textContent : '', ok = !!(sm && sm.classList.contains('ok'));
      var tag = ok ? 'Через VPN' : /настоящий/i.test(tx) ? 'Настоящий адрес' : /напрямую/i.test(tx) ? 'Напрямую' : /провер/i.test(tx) ? 'проверяю…' : tx;
      ip.textContent = '';
      var a = document.createElement('span'); a.className = 'scip'; a.appendChild(document.createTextNode('Мой IP: '));
      var b = document.createElement('b'); b.textContent = addr; a.appendChild(b);
      var s2 = document.createElement('small'); if (ok) s2.className = 'ok'; s2.textContent = '· ' + tag;
      ip.appendChild(a); ip.appendChild(s2);
    }

    var prof = $('s-profile');
    if (prof && prof.querySelector('.nxp')) compactProfile(prof);

    /* флаг страны в строке текущего сервера */
    var wf = $('wflag');
    if (wf) {
      var l0 = pkList(), cur0 = l0.filter(function (z) { return z.selected && !z.auto; })[0] || l0.filter(function (z) { return !z.auto; })[0] || l0[0];
      var cc0 = cur0 ? ccOf(cur0.name) : '', sv0 = flagSvg(cc0), fl = cur0 ? (flagEmoji(cur0.name) || '🌍') : '🌍';
      var fkey = sv0 ? 'svg:' + cc0 : fl;
      if (wf.getAttribute('data-f') !== fkey) {
        try { window.__scReport('setflag:' + fkey + ':' + cc0); } catch (e) {}
        wf.setAttribute('data-f', fkey);
        wf.innerHTML = sv0 || '<em>' + fl + '</em>';
      }
    }

    if (wolf) {
      var hero = wolf.querySelector('.sc-wolf-hero');
      if (!hero) { hero = document.createElement('img'); hero.className = 'sc-wolf-hero'; hero.alt = 'Siberia Connect'; hero.decoding = 'async'; wolf.appendChild(hero); }
      var connected = wolf.closest('.wcenter') && wolf.closest('.wcenter').classList.contains('wst-on');
      var wantWolf = connected ? 'https://sc-assets.local/wolf_last.jpg' : 'https://sc-assets.local/wolf_first.jpg';
      if (hero.getAttribute('src') !== wantWolf) hero.src = wantWolf;
    }
    if (wf && (!wf.getAttribute('data-f') || wf.getAttribute('data-f') === '🌍')) {
      var srvText = (wf.closest('.wsrv') || document.querySelector('.wsrv'))?.textContent || '';
      var fallback = /Тайга|Россия|RU/i.test(srvText) ? 'RU' : /Ледокол|Финляндия|FI/i.test(srvText) ? 'FI' : /Ирбис|Казахстан|KZ/i.test(srvText) ? 'KZ' : '';
      var fsvg = flagSvg(fallback);
      if (fsvg) { wf.setAttribute('data-f', 'svg:' + fallback); wf.innerHTML = fsvg; }
    }
    ensureTimer();
    ensureQuickAccess();
  }

  /* ───── «Профиль»: статус подписки и четыре плитки вместо длинного списка ───── */
  var SITE = 'https://sibir-cloud-api.site/account';
  var PI = {
    dev: '<rect x="6" y="3" width="12" height="18" rx="2.5"/><path d="M11 17h2"/>',
    gift: '<path d="M20 12v9H4v-9M2.5 7h19v5h-19zM12 7v14"/><path d="M12 7H7.5a2.5 2.5 0 1 1 2.4-3.2C10.4 5.4 12 7 12 7Zm0 0h4.5a2.5 2.5 0 1 0-2.4-3.2C13.6 5.4 12 7 12 7Z"/>',
    cab: '<rect x="3.5" y="5" width="17" height="14" rx="2.5"/><path d="M3.5 9.5h17M7 14h4"/>',
    sup: '<path d="M4 13v-2a8 8 0 0 1 16 0v2M4 12H3v5h4v-5H4Zm16 0h1v5h-4v-5h3ZM17 20h-5"/>'
  };
  function tile(k, title, sub, onclick, dis) {
    return '<button type="button" class="scp-tile' + (dis ? ' dis' : '') + '"' + (onclick && !dis ? ' onclick="' + onclick + '"' : '') + '><i>' + svg(PI[k]) + '</i>' +
      '<span><b>' + title + '</b><small>' + sub + '</small></span></button>';
  }
  function compactProfile(prof) {
    var d = null;
    try { d = D; } catch (e) {}
    if (!d) return;
    var act = d.status === 'active';
    var v = d.devices || {}, lim = v.limit || d.devices_std || 2;
    var pill = act ? '● Доступ активен' : d.status === 'expired' ? '● Доступ закончился' : d.status === 'blocked' ? '● Приостановлен' : '● Без подписки';
    var pct = act ? Math.max(4, Math.min(100, Math.round(d.days_left / (d.period || 30) * 100))) : 0;
    var until = String(d.until || '').split(' ')[0];
    var left = '';
    try { left = 'осталось ' + d.days_left + ' ' + dword(d.days_left); } catch (e) {}
    prof.innerHTML = '<div class="scp"><div class="scp-top">' +
      '<div class="scp-me"><i class="scp-ava">' + H((d.name || '❄').charAt(0).toUpperCase()) + '</i><div><b>' + H(d.name || 'Мой профиль') + '</b>' +
      '<span class="scp-pill' + (act ? '' : ' bad') + '">' + pill + '</span></div></div>' +
      (act ? '<div class="scp-bar"><i style="width:' + pct + '%"></i></div><div class="scp-until"><span>до ' + H(until) + '</span><span>' + left + '</span></div>' : '') +
      (d.status === 'blocked' ? '' : '<button class="scp-renew" type="button" onclick="scRenew()">' + (act ? 'Продлить подписку' : 'Выбрать тариф') + '</button>') +
      '</div><div class="scp-grid">' +
      tile('dev', 'Устройства', act ? (v.registered || 0) + ' из ' + lim : '—', 'nxDevices()', !act) +
      tile('gift', 'Пригласить друга', 'бонус, когда друг оплатит', 'scRef()') +
      tile('cab', 'Личный кабинет', 'sibir-cloud-api.site', 'scSite()') +
      tile('sup', 'Поддержка', 'ответим в приложении', "openPage('support','profile')") +
      '</div></div>';
  }

  window.scSite = window.scRenew = function () {
    try { openUrl(SITE); } catch (e) { try { window.SCNative.openExternal(SITE); } catch (x) {} }
  };

  window.scRef = async function () {
    var head = '<div class="shi">🎁</div><b>Пригласи друга</b>';
    try { sheet(head + '<div class="lwait"><i></i>Загружаю…</div>'); } catch (e) { return; }
    var r = null;
    try { r = await act('ref'); } catch (e) {}
    if (!r || !r.ok) {
      sheet(head + '<p>' + H((r && r.error) || 'Не удалось загрузить ссылку') + '</p><button class="btn ghost" onclick="closeSheet()">Закрыть</button>');
      return;
    }
    window.__scLink = r.link; window.__scShare = r.share;
    /* ref_v4 (19.11.2026): другу — пробный + бонус (по умолчанию 2 + 1 дня, лимит ГБ); тебе — дни ТОЛЬКО за первую оплату друга. Цифры — с сервера. */
    var pay = r.days_pay || r.bonus || 7;
    sheet(head + '<p>Другу — <b>' + r.friend_days + ' ' + dword(r.friend_days) + '</b> бесплатно' + (r.trial_gb ? ' (' + r.trial_gb + ' ГБ на тест)' : '') + '.<br>' +
      'Тебе — <b>+' + pay + ' ' + dword(pay) + '</b>, когда друг оформит первую подписку.</p>' +
      '<div class="keybox" onclick="copyText(__scLink,\'✅ Ссылка скопирована\')">' + H(r.link) + '</div>' +
      '<button class="btn" onclick="openTg(__scShare)">📤 Отправить другу</button>' +
      '<button class="btn ghost" onclick="closeSheet()">Закрыть</button>');
  };

  /* ───── 1.7.0: спокойный статус сбоя и «Написать в поддержку» с кодом обращения ─────
     Плашка появляется ТОЛЬКО когда сервер принял отчёт о реальном сбое (событие incident с кодом INC-XXXXXX).
     Никаких ручных кнопок диагностики: проверки идут в фоне, в приложении — одна короткая фраза и один выход. */
  var INC_CSS = '#sc-inc{position:fixed;left:12px;right:12px;bottom:66px;z-index:11;display:none;flex-wrap:wrap;align-items:center;gap:8px;padding:10px 34px 10px 12px;' +
    'border-radius:14px;background:rgba(14,32,72,.96);border:1px solid rgba(140,200,255,.22);color:#DCEBFF;font-size:12.5px;line-height:1.4}' +
    '#sc-inc.on{display:flex}#sc-inc span{flex:1 1 100%}#sc-inc button{border:0;border-radius:10px;padding:8px 12px;background:linear-gradient(90deg,#2563eb,#38bdf8);color:#fff;font:inherit;font-weight:700;cursor:pointer}' +
    '#sc-inc small{opacity:.6;font-size:11px}#sc-inc i{position:absolute;right:10px;top:8px;font-style:normal;cursor:pointer;opacity:.6;font-size:16px}#sc-inc i:hover{opacity:1}';
  var incT = 0;
  function incHide() { clearTimeout(incT); var b = $('sc-inc'); if (b) b.classList.remove('on'); }
  function onIncident(ev) {
    var code = String(ev && ev.code || '').replace(/[^A-Z0-9-]/g, '').slice(0, 12);
    if (!code) return;
    var b = $('sc-inc');
    if (!b) { b = document.createElement('div'); b.id = 'sc-inc'; b.setAttribute('role', 'status'); document.body.appendChild(b); }
    b.innerHTML = '<span>Не удалось подключиться. Попробуйте сменить локацию</span>' +
      '<button type="button" id="sc-inc-go">Написать в поддержку</button><small>Код обращения ' + code + '</small><i id="sc-inc-x" aria-label="Закрыть">×</i>';
    $('sc-inc-go').addEventListener('click', function () {
      try { navigator.clipboard.writeText(code); } catch (e) {}
      try { window.SCNative.openExternal('https://t.me/SibirHelpBot?start=' + code); } catch (e) {}
      try { toast('Код ' + code + ' скопирован — вставьте его в сообщение'); } catch (e) {}
    });
    $('sc-inc-x').addEventListener('click', incHide);
    b.classList.add('on');
    clearTimeout(incT); incT = setTimeout(incHide, 10 * 60 * 1000);
  }

  function boot() {
    try { var t = document.getElementById('sc-bot-theme'); if (t) t.remove(); } catch (e) {}
    try {
      var rt = document.documentElement;
      rt.classList.remove('win3', 'w3fit', 'w3dim', 't3tab');
      ['w3bar', 't3bg', 's-nodes'].forEach(function (id) { var n = document.getElementById(id); if (n && n.parentNode) n.parentNode.removeChild(n); });
    } catch (e) {}
    try {
      var bst = document.createElement('style'); bst.id = 'scc-brand-theme';
      bst.textContent = 'html.win.scc,html.win.scc body,.sc-set,.sc-top{background:#0B1017!important;background-image:none!important}' +
        'html.win.scc #sc-auth,html.win.scc #sc-auth.sc-login,html.win.scc #sc-auth.sc-win3-native-auth{background:#0B1017!important;background-image:none!important}' +
        'html.win.scc .aurora,html.win.scc .snow{display:none!important}';
      (document.head || document.documentElement).appendChild(bst);
    } catch (e) {}
    try {
      var ist = document.createElement('style');
      ist.id = 'scc-inc-css'; ist.textContent = INC_CSS;
      (document.head || document.documentElement).appendChild(ist);
      var st = document.createElement('style');
      st.id = 'scc-css'; st.textContent = CSS;
      (document.head || document.documentElement).appendChild(st);
      var dst = document.createElement('style');
      dst.id = 'scc-arctic-css';
      dst.textContent = [
        'html.win.scc,html.win.scc body,html.win.scc.sc-glass,html.sc-glass body{background:radial-gradient(circle at 50% 34%,#101827 0%,#090E17 72%)!important;background-attachment:fixed!important;color:#F4F8FC!important}',
        'html.win.scc .wrap{background:transparent!important;padding:8px 14px 12px!important}',
        'html.win.scc,html.win.scc body{scrollbar-gutter:auto!important}',
        '.sc-frost-pattern{position:fixed;inset:0;z-index:0;pointer-events:none;opacity:.34;mix-blend-mode:screen}',
        '.sc-frost-pattern svg{width:100%;height:100%;display:block}',
        '.sc-top,.sc-upd,.sc-nav,.wrap{z-index:1}',
        'html.win.scc .sc-top{height:58px;background:rgba(9,14,23,.72)!important;border-bottom:1px solid rgba(148,205,235,.10);backdrop-filter:blur(16px)}',
        'html.win.scc .sc-brand,html.win.scc .sc-top .sc-brand{font-size:17px!important;font-weight:800!important;letter-spacing:.005em!important;color:#F4F8FC;gap:5px}'
        ,'html.win.scc .sc-brand-mark{width:22px!important;height:22px!important}',
        'html.win.scc .sc-brand-mark{width:20px;height:20px;border-radius:50%;background:linear-gradient(145deg,#8DE8FF,#0876B8);color:#06121E;font-size:13px;box-shadow:0 0 16px rgba(56,189,248,.42)}',
        'html.win.scc .sc-x,html.win.scc .sc-gear,html.win.scc .sc-bell{background:transparent!important;color:#D9E7F2;border:0;box-shadow:none}',
        'html.win.scc .sc-x{left:16px;top:16px}',
        '.sc-head-actions{position:absolute;right:10px;top:13px;display:flex;align-items:center;gap:2px}',
        '.sc-head-actions button{position:static!important;width:36px!important;height:36px!important;padding:0!important;display:grid!important;place-items:center;cursor:pointer;border-radius:10px}',
        '.sc-head-actions button:hover{background:rgba(125,211,252,.10)!important;color:#7DD3FC}',
        '.sc-head-actions svg{width:23px;height:23px}',
        'html.win.scc .wdash{height:100%;padding-top:0}',
        'html.win.scc .wstats{display:none!important}',
        'html.win.scc .wsrv{position:relative;display:flex;align-items:center;min-height:58px;margin:4px 0 0!important;padding:10px 44px 10px 14px!important;border-radius:16px!important;background:rgba(255,255,255,.04)!important;border:1px solid rgba(56,189,248,.15)!important;box-shadow:inset 0 1px 0 rgba(255,255,255,.04),0 12px 30px rgba(0,0,0,.18)!important;cursor:pointer}',
        'html.win.scc .wsrv:after{content:"›";position:absolute;right:17px;top:50%;width:auto;height:auto;background:none!important;box-shadow:none!important;color:#D9E7F2;font-size:27px;font-weight:300;transform:translateY(-53%)}',
        'html.win.scc .wsrv em{display:none!important}',
        'html.win.scc .wsrv .wflag{width:34px;height:34px;border-radius:50%;display:grid!important;place-items:center;background:rgba(14,116,144,.18);border:1px solid rgba(125,211,252,.20);overflow:hidden}',
        'html.win.scc .wsrv .wflag svg{width:22px;height:22px;border-radius:50%}',
        'html.win.scc .wsrv b{font-size:14px;font-weight:750;color:#F3F8FC;padding:0!important}',
        'html.win.scc .wsrv small{display:block!important;font-size:11px!important;color:#8798A8!important;margin-top:3px}',
        'html.win.scc .worbw{width:min(220px,calc(100vh - 420px));height:min(220px,calc(100vh - 420px));margin:clamp(18px,4.5vh,44px) auto 6px!important;filter:none!important}',
        'html.win.scc .worbw:before{content:"";position:absolute;inset:-10px;border:1px solid rgba(125,211,252,.28);border-radius:50%;pointer-events:none}',
        'html.win.scc .worb{inset:12%;border:1px solid rgba(125,211,252,.34)!important;background:radial-gradient(circle at 35% 25%,#202D3A 0%,#111923 72%)!important;box-shadow:inset 0 0 32px rgba(125,211,252,.07),0 18px 42px rgba(0,0,0,.40)!important;transition:background .35s ease,box-shadow .35s ease,border-color .35s ease}',
        'html.win.scc .worb>svg{display:none!important}',
        'html.win.scc .sc-wolf-hero{display:block!important;position:absolute;inset:8%;width:84%;height:84%;object-fit:cover;border-radius:50%;z-index:2;pointer-events:none;filter:drop-shadow(0 0 14px rgba(56,189,248,.58)) drop-shadow(0 8px 18px rgba(10,94,180,.30));animation:scArcticWolf 4.2s ease-in-out infinite}',
        '@keyframes scArcticWolf{0%,100%{transform:translateY(0) scale(.985)}50%{transform:translateY(-4px) scale(1.015)}}',
        'html.win.scc .wst-wait .sc-wolf-hero{animation:scArcticWolfWait 1.15s ease-in-out infinite;filter:drop-shadow(0 0 20px rgba(125,220,255,.92))}',
        '@keyframes scArcticWolfWait{0%,100%{transform:scale(.97) rotate(0)}50%{transform:scale(1.045) rotate(-1deg)}}',
        'html.win.scc .wst-on .sc-wolf-hero{animation:scArcticWolfOn 3.2s ease-in-out infinite;filter:drop-shadow(0 0 18px rgba(67,205,255,.98)) drop-shadow(0 0 32px rgba(33,130,255,.55))}',
        'html.win.scc .sc-wolf-hero{animation:none!important}',
        '@keyframes scArcticWolfOn{0%,100%{transform:translateY(0) scale(1)}50%{transform:translateY(-3px) scale(1.025)}}',
        'html.win.scc .wst-on .worb{border-color:rgba(125,211,252,.62)!important;background:linear-gradient(145deg,#00D2FF,#0284C7)!important;box-shadow:inset 0 0 38px rgba(255,255,255,.18),0 0 0 7px rgba(56,189,248,.10),0 0 78px rgba(14,165,233,.42)!important}',
        'html.win.scc .wst-on .worb>svg path:first-child{stroke:#fff!important}',
        'html.win.scc .wtitle{display:block!important;height:auto;min-height:0;margin:8px 0 0!important;padding:0!important;border:0!important;background:none!important;box-shadow:none!important;color:#C6D6E4;font-size:15px!important;font-weight:600;letter-spacing:.01em}',
        'html.win.scc .wst-off .wtitle{color:#7F91A3}',
        'html.win.scc .sc-timer{display:none;order:7;height:48px;margin:6px 0 0;font-size:40px;font-weight:750;line-height:1;font-variant-numeric:tabular-nums;letter-spacing:.02em;color:#F4F8FC;text-shadow:0 0 24px rgba(125,211,252,.18)}',
        'html.win.scc .sc-timer.on{display:flex;align-items:center;justify-content:center}',
        'html.win.scc .wact{display:none!important}',
        'html.win.scc .sc-set{background:#090E17!important;padding:0 14px 26px!important}',
        'html.win.scc .sc-set .nxp,html.win.scc .sc-set .nxlist{background:transparent!important;border:0!important;padding:0!important}',
        'html.win.scc .nxrow{display:flex!important;align-items:center;gap:12px;background:rgba(255,255,255,.045)!important;border:1px solid rgba(125,211,252,.10)!important;border-radius:14px!important;margin:7px 0!important;padding:11px 12px!important}',
        'html.win.scc .nxrow b{font-size:14px!important;color:#F3F8FC}',
        'html.win.scc .nxrow small{font-size:11px!important;color:#8798A8;line-height:1.35}',
        '.sc-set-grp{margin:16px 4px 4px;font-size:12.5px;font-weight:800;color:#DCE9F5;letter-spacing:.02em}',
        '.sc-set-foot{margin:18px 0 4px;text-align:center;font-size:11px;color:#6F8496}',
        '.sc-keyrow .sc-keycopy{margin-left:auto;border:0;background:rgba(125,211,252,.10);color:#BFE9FF;border-radius:10px;width:34px;height:34px;font-size:16px;cursor:pointer}',
        'html.win.scc.sc-nosnow .sc-frost-pattern{display:none!important}',
        '.sc-quick{order:8;width:100%;margin:clamp(12px,2.6vh,26px) 0 0;text-align:center}',
        '.sc-quick-title{display:flex;align-items:center;justify-content:center;gap:7px;margin:0 0 10px;color:#FFFFFF;font-size:16px;font-weight:800;letter-spacing:-.01em}',
        '.sc-quick-bolt{font-size:15px;line-height:1}',
        '.sc-quick-list{display:flex;justify-content:center;align-items:center;gap:22px;min-height:58px}',
        '.sc-quick-item{display:grid;place-items:center;border:0;background:none;cursor:pointer;padding:0;font:inherit}',
        '.sc-quick-icon{display:grid;place-items:center;width:48px;height:48px;border-radius:50%;background:rgba(255,255,255,.05);border:1px solid rgba(125,211,252,.20);overflow:hidden;transition:width .2s,height .2s,border-color .2s,box-shadow .2s}',
        '.sc-quick-icon svg{width:100%;height:100%;border-radius:50%}',
        '.sc-quick-item:hover .sc-quick-icon{border-color:#7DD3FC}',
        '.sc-quick-item.active .sc-quick-icon{width:62px;height:62px;border:2px solid #7DD3FC;box-shadow:0 0 0 4px rgba(56,189,248,.12),0 0 22px rgba(56,189,248,.34)}',
        '.sc-quick-name{margin-top:8px;color:#F4F8FC;font-size:14px;font-weight:750;text-align:center}',
        '.sc-quick-empty{color:#7E91A3;font-size:11px}',
        'html.win.scc .wzring,html.win.scc .wtick,html.win.scc .wwave,html.win.scc .worbw:before{display:none!important}',
        'html.win.scc .sc-nav{display:none!important}'
      ].join('\n');
      (document.head || document.documentElement).appendChild(dst);
      document.documentElement.classList.add('scc');
      (function(){var ust=document.createElement('style');ust.id='scc-upd-css';ust.textContent=[
        'html.sc-upd-lock,html.sc-upd-lock body{overflow:hidden!important}',
        '.sc-upd-ov{position:fixed;left:0;right:0;top:0;bottom:0;z-index:99999;display:flex;align-items:flex-end;justify-content:center;padding:12px;background:rgba(4,9,16,.64);-webkit-backdrop-filter:blur(3px);backdrop-filter:blur(3px);opacity:0;pointer-events:none;transition:opacity .18s ease}',
        '.sc-upd-ov.on{opacity:1;pointer-events:auto}',
        '.sc-upd-card{width:100%;max-width:460px;padding:18px 18px 16px;border:1px solid rgba(125,211,252,.24);border-radius:22px;background:linear-gradient(180deg,#101C2A,#0A131E);box-shadow:0 -12px 46px rgba(0,0,0,.5),inset 0 1px 0 rgba(255,255,255,.04);color:#EAF4FC;text-align:center;font-family:inherit}',
        '.sc-upd-h{text-align:left;margin:0 0 10px;font-size:18px;font-weight:800;letter-spacing:-.01em;color:#FFFFFF}',
        '.sc-upd-sub{color:#9DB4C8;font-size:13px;font-weight:600}',
        '.sc-upd-ver{margin:4px 0 2px;font-size:42px;line-height:1.05;font-weight:850;letter-spacing:-.02em;color:#FFFFFF}',
        '.sc-upd-from{margin:0 0 10px;color:#8AA3B8;font-size:13px;font-weight:600}',
        '.sc-upd-txt{margin:8px auto 16px;max-width:340px;color:#B5C8D9;font-size:13px;line-height:1.5;font-weight:500}',
        '.sc-upd-bar{height:6px;margin:0 0 12px;border-radius:999px;background:rgba(125,211,252,.14);overflow:hidden}',
        '.sc-upd-bar i{display:block;height:100%;border-radius:999px;background:linear-gradient(90deg,#38BDF8,#7DD3FC)}',
        '.sc-upd-btn{display:block;width:100%;height:52px;border:0;border-radius:14px;font:inherit;font-size:15px;font-weight:800;letter-spacing:.01em;color:#062138;background:linear-gradient(135deg,#7DD3FC,#38BDF8);box-shadow:0 8px 22px rgba(56,189,248,.28);cursor:pointer}',
        '.sc-upd-btn:disabled{opacity:.72;cursor:default}'
      ].join('\n');(document.head||document.documentElement).appendChild(ust);})();
      buildChrome();
      if (typeof go === 'function') {
        var _go = go;
        go = function () { hideSettings(); var r = _go.apply(this, arguments); setTimeout(sync, 0); return r; };
      }
      window.nvPick = pkPick;
      setInterval(timerTick, 250);
      /* события обновления из приложения → плашка */
      var _sn = window.scNative;
      window.scNative = function (ev) {
        try { if (ev && ev.type === 'update') onUpd(ev); } catch (e) {}
        try { if (ev && ev.type === 'incident') { onIncident(ev); return; } } catch (e) {}
        try { if (ev && ev.type === 'state' && (ev.state === 'on' || ev.state === 'connecting')) incHide(); } catch (e) {}
        try { if (ev && ev.type === 'redeem') { onRedeem(ev); return; } } catch (e) {}
        try { if (ev && ev.type === 'rebind') { onRebind(ev); return; } } catch (e) {}
        try { if (ev && ev.type === 'account' && ev.state === 'device_locked') onLock(ev); } catch (e) {}
        try { if (ev && ev.type === 'account' && ev.state === 'expired') onExpired(ev); } catch (e) {}
        return _sn ? _sn.apply(this, arguments) : undefined;
      };
      var rst = document.createElement('style');
      rst.id = 'scc-rd-css'; rst.textContent = RD_CSS;
      (document.head || document.documentElement).appendChild(rst);
      setInterval(authTick, 500); authTick();
      var fst = document.createElement('style');
      fst.id = 'scc-flake-css'; fst.textContent = FLAKE_CSS;
      (document.head || document.documentElement).appendChild(fst);
      ['visibilitychange', 'focus', 'resize', 'pageshow'].forEach(function (n) {
        (n === 'visibilitychange' ? document : window).addEventListener(n, function () { setTimeout(unfreeze, 50); });
      });
      /* окно «Новая версия» самой страницы заменено плашкой; принудительное обновление (min.json) по-прежнему блокирует экран */
      if (typeof nxUpdCheck === 'function') {
        var _nuc = nxUpdCheck;
        nxUpdCheck = async function () {
          try {
            var r = await fetch('dl/win.json?' + Date.now(), { cache: 'no-store' });
            var w = r.ok ? await r.json() : null;
            if (w && w.version) localStorage.setItem('upd_skip', JSON.stringify({ v: w.version, t: Date.now() }));
          } catch (e) {}
          return _nuc.apply(this, arguments);
        };
      }
      new MutationObserver(tidy).observe(document.body, { childList: true, subtree: true, characterData: true });
      document.addEventListener('keydown', function (e) {
        if (e.key === 'Escape' && set && set.classList.contains('on')) { hideSettings(); sync(); }
      });
      setInterval(sync, 300);
      tidy(); sync();
      try { window.chrome && window.chrome.webview && window.chrome.webview.postMessage(JSON.stringify({ cmd: 'uiReady', args: [window.innerWidth + 'x' + window.innerHeight + ' dpr=' + window.devicePixelRatio + ' body=' + document.body.clientWidth] })); } catch (e) {}
    } catch (e) { window.__scReport('boot: ' + (e && e.message || e) + ' | ' + (e && e.stack || '')); }
  }

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', boot); else boot();
})();

