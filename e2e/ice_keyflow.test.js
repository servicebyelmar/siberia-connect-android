// Модельный тест интерфейса key_flow_v1 (jsdom + заглушка SCNative): загрузка → ошибка → «Повторить» → список с «Ирбис – Южный». Не заменяет проверку на устройстве.
const { JSDOM } = require("/root/xss_tools/node_modules/jsdom");
const fs = require("fs");
const html = fs.readFileSync(process.argv[2], "utf8");
let calls = []; let nodes = []; let sub = {state: "idle", error: ""}; let hasSub = false;
const SCN = { servers: () => JSON.stringify(nodes), subStatus: () => JSON.stringify(sub), loggedIn: () => true, hasSub: () => hasSub, account: () => "", vpnState: () => "off", isRunning: () => false,
  buildInfo: () => "{}", haptic: () => {}, pingAll: () => {}, retrySub: () => calls.push("retrySub"), connect: () => calls.push("connect"), openCabinet: () => {}, deviceId: () => "t", subUrl: () => "", autoMode: () => true };
const dom = new JSDOM(html, { runScripts: "dangerously", pretendToBeVisual: true, beforeParse(w) { w.SCNative = SCN; w.matchMedia = w.matchMedia || (() => ({ matches: false, addListener() {}, addEventListener() {} })); w.scrollTo = () => {}; } });
const w = dom.window, d = w.document; let fail = 0; w.addEventListener('error', e => console.log('JSERR', e.message));
const T = (n, ok, det) => { console.log((ok ? "PASS " : "FAIL ") + n + (det ? " — " + det : "")); if (!ok) fail++; };
const txt = id => (d.getElementById(id) || {}).textContent || "";
function ev(o) { w.scNative(o); }
setTimeout(() => {
  // 1) загрузка
  sub = { state: "loading", error: "" }; ev({ type: "subLoad", state: "loading" });
  T("загрузка: на главной понятный статус", /Загружаю подписку и список серверов/.test(txt("notice")) && /Загружаю серверы/.test(txt("srvRow")), txt("notice").slice(0, 80));
  T("загрузка: нет сообщения «Серверов пока нет»", !/Серверов пока нет/.test(txt("srvRow")));
  // 2) ошибка
  ev({ type: "subLoad", state: "error", error: "Не удалось обновить список серверов" });
  T("ошибка: показан текст, ключ сохранён и кнопка «Повторить»", /Не удалось загрузить серверы/.test(txt("notice")) && /Ключ сохранён/.test(txt("notice")) && !!d.querySelector('[data-a="retrySub"]'), txt("notice").slice(0, 120));
  d.querySelector('[data-a="retrySub"]').click();
  T("«Повторить» вызывает retrySub у приложения", calls.includes("retrySub"), JSON.stringify(calls));
  T("после «Повторить» экран переходит в «загрузка»", /Загружаю подписку/.test(txt("notice")), txt("notice").slice(0,60));
  // 3) успех: серверы появляются сами
  nodes = [{ guid: "auto", auto: true, selected: true, name: "⚡ Автовыбор" },
    { guid: "a", name: "🇳🇱 Нидерланды · Амстердам", ping: 8, available: true }, { guid: "b", name: "🇫🇮 Финляндия · Хельсинки", ping: 14, available: true },
    { guid: "c", name: "🇰🇿 Ирбис · Южный", ping: 15, available: true }];
  hasSub = true; sub = { state: "idle", error: "" }; ev({ type: "subLoad", state: "idle" });
  T("успех: статус загрузки исчез", !/Загружаю подписку|Не удалось загрузить/.test(txt("notice")));
  w.document.querySelector('[data-t="servers"]') && w.document.querySelector('[data-t="servers"]').click();
  const srv = txt("s-servers");
  T("список: все 3 страны показаны сразу", /Нидерланды/.test(srv) && /Финляндия/.test(srv) && /Казахстан/.test(srv), srv.replace(/\s+/g, " ").slice(0, 160));
  T("список: Казахстан показан как «Ирбис – Южный»", /Ирбис – Южный/.test(srv), (srv.match(/Ирбис[^·]*/) || [""])[0]);
  // 4) нажатие «Подключиться» во время загрузки не запускает подключение
  nodes = []; sub = { state: "loading", error: "" }; ev({ type: "subLoad", state: "loading" }); calls = [];
  d.getElementById("cta").click(); T("во время загрузки кнопка не запускает подключение", !calls.includes("connect"));
  console.log(fail ? "ИТОГ: ПАДЕНИЙ " + fail : "ИТОГ: всё пройдено"); process.exit(fail ? 1 : 0);
}, 400);
