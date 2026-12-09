// Модельный тест интерфейса CAMO (jsdom + заглушка SCNative): «Включить CAMO» → camoEnable у приложения → отказ без подписки /
// успех → строка CAMO-сервера → выбор. Не заменяет проверку на устройстве.  node e2e/ice_camo.test.js <index.html>
const { JSDOM } = require("/root/xss_tools/node_modules/jsdom");
const fs = require("fs");
const html = fs.readFileSync(process.argv[2], "utf8");
let calls = []; let nodes = [{ guid: "x", name: "E2E Xray", ping: 60, available: true, selected: true }];
const SCN = { servers: () => JSON.stringify(nodes), subStatus: () => JSON.stringify({ state: "idle", error: "" }), loggedIn: () => true, hasSub: () => true,
  account: () => "", vpnState: () => "off", isRunning: () => false, buildInfo: () => "{}", haptic: () => {}, pingAll: () => {}, deviceId: () => "t",
  subUrl: () => "", autoMode: () => false, camoReady: () => nodes.some(n => n.camo),
  camoEnable: () => calls.push("camoEnable"), select: g => calls.push("select:" + g), connect: () => calls.push("connect") };
const dom = new JSDOM(html, { runScripts: "dangerously", pretendToBeVisual: true, beforeParse(w) { w.SCNative = SCN; w.matchMedia = w.matchMedia || (() => ({ matches: false, addListener() {}, addEventListener() {} })); w.scrollTo = () => {}; } });
const w = dom.window, d = w.document; let fail = 0; w.addEventListener("error", e => { console.log("JSERR", e.message); fail++; });
const T = (n, ok, det) => { console.log((ok ? "PASS " : "FAIL ") + n + (det ? " — " + det : "")); if (!ok) fail++; };
const btn = () => [...d.querySelectorAll("button")].find(b => /Включить CAMO|Включаю/.test(b.textContent));
setTimeout(() => {
  d.querySelector("[data-t=\"servers\"]").click();
  T("в «Серверах» есть карточка CAMO с кнопкой «Включить CAMO»", !!btn() && /Включить CAMO/.test(btn().textContent));
  btn().click();
  T("нажатие вызывает camoEnable у приложения", calls.includes("camoEnable"), JSON.stringify(calls));
  T("пока ждём ответа — «Включаю…», кнопка неактивна", !!btn() && /Включаю/.test(btn().textContent) && btn().disabled);
  w.scNative({ type: "camo", ok: false, need_sub: true, error: "CAMO доступен при активной подписке" });
  T("отказ без подписки: сообщение сервера и снова кнопка «Включить CAMO»", /активной подписке/.test(d.getElementById("toast").textContent) && /Включить CAMO/.test(btn().textContent));
  nodes.push({ guid: "c1", name: "🛡 CAMO · 🇳🇱 E2E-CAMO", camo: true, ping: 0, available: true, selected: false });
  w.scNative({ type: "camo", ok: true, count: 1 });
  const row = d.querySelector("[data-pick=\"c1\"]");
  T("успех: строка CAMO-сервера в карточке, кнопки больше нет", !!row && /E2E-CAMO/.test(row.textContent) && !btn(), row ? row.textContent.trim() : "");
  T("CAMO-сервер не попал в группы стран", ![...d.querySelectorAll("[data-grp]")].some(g => /CAMO/.test(g.textContent)));
  calls = []; row.click();
  T("нажатие на строку выбирает CAMO-сервер", calls.includes("select:c1"), JSON.stringify(calls));
  console.log(fail ? "ИТОГ: ПАДЕНИЙ " + fail : "ИТОГ: всё пройдено"); process.exit(fail ? 1 : 0);
}, 400);
