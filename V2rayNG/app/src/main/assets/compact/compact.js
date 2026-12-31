/* Siberia Connect Compact — расчёт масштаба под размер экрана Android WebView.
   Инжектится из APK вместе с compact.css после загрузки страницы. */
(function () {
  'use strict';
  var root = document.documentElement;
  if (!root) return;
  if (window.__scCompact) { if (typeof window.scCompactFit === 'function') window.scCompactFit(); return; }
  window.__scCompact = 1;
  root.classList.add('sc-cmp');

  var pending = 0;
  function setVar(name, value) {
    if (root.style.getPropertyValue(name) !== value) root.style.setProperty(name, value);
  }

  function measure() {
    pending = 0;
    var w = window.innerWidth || root.clientWidth || 390;
    var h = window.innerHeight || root.clientHeight || 844;
    var landscape = w > h;
    var short = h < 520;

    /* Ширина: вёрстка рассчитана на 390 px. */
    var zw = Math.min(w / 390, 1);
    zw = Math.max(0.72, zw);
    setVar('--sc-z', zw.toFixed(3));

    /* Главный экран: вписываем и по высоте (альбомная ориентация, компактные экраны). */
    var home = document.getElementById('s-home');
    var zf = zw;
    if (home && home.classList.contains('on')) {
      setVar('--sc-z-fit', '1');
      var r = home.getBoundingClientRect();
      var nav = document.querySelector('.nav');
      var navH = nav && getComputedStyle(nav).display !== 'none'
        ? Math.max(0, h - nav.getBoundingClientRect().top) : 0;
      var avail = h - Math.max(0, r.top) - navH;
      var need = Math.max(home.scrollHeight, r.height);
      if (need > 0 && avail > 0) zf = Math.min(zw, avail / need);
    }
    zf = Math.max(0.45, Math.min(1, zf));
    setVar('--sc-z-fit', zf.toFixed(3));

    root.classList.toggle('sc-cmp-land', landscape);
    root.classList.toggle('sc-cmp-short', short);
  }

  function schedule() {
    if (pending) return;
    pending = (window.requestAnimationFrame || function (fn) { return setTimeout(fn, 16); })(measure);
  }

  window.addEventListener('resize', schedule, { passive: true });
  window.addEventListener('orientationchange', function () { setTimeout(schedule, 120); }, { passive: true });
  document.addEventListener('visibilitychange', function () { if (!document.hidden) schedule(); });
  if (typeof ResizeObserver === 'function') {
    try { new ResizeObserver(schedule).observe(root); } catch (e) {}
  }
  /* экраны переключаются без перезагрузки (go('profile')…): ловим смену класса on у секции */
  if (typeof MutationObserver === 'function') {
    try {
      new MutationObserver(function (list) {
        for (var i = 0; i < list.length; i++) {
          var el = list[i].target;
          if (el && el.classList && el.classList.contains('screen')) { schedule(); return; }
        }
      }).observe(document.body, { subtree: true, attributes: true, attributeFilter: ['class'] });
    } catch (e) {}
  }
  window.scCompactFit = measure;
  measure();
  setTimeout(measure, 250);
  setTimeout(measure, 900);
})();
