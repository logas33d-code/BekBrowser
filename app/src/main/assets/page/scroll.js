/*
 * Прокрутка с пульта (PageScroller.java). Браузер присылает точку курсора и на сколько листать (в долях экрана),
 * а здесь решаем, что именно листать. Порядок:
 *   1) окно поверх страницы, у которого есть своя прокрутка;
 *   2) окно поверх страницы, которое не влезло и прокрутки не имеет, а под краем есть кнопки: листаем обрезанный
 *      блок или сдвигаем само окно;
 *   3) саму страницу;
 *   4) внутренний блок под курсором (почта, мессенджеры: страница стоит, листается часть).
 * Чужой фрейм (iframe) отсюда не достать — просим браузер прокрутить его колесом мыши.
 */
(() => {
  'use strict';
  let port = null, tries = 0, held = null;
  const shifts = new WeakMap(), clipped = new WeakSet();

  const root = () => document.scrollingElement || document.documentElement;
  const parent = el => el.assignedSlot || el.parentElement ||
    (el.getRootNode && el.getRootNode().host) || null;

  function hit(x, y) {
    let el = document.elementFromPoint(x, y);
    for (;;) {
      const sr = el && (el.openOrClosedShadowRoot || el.shadowRoot);
      const inner = sr && sr.elementFromPoint(x, y);
      if (!inner || inner === el) return el;
      el = inner;
    }
  }

  /** Есть ли куда листать по этой оси: 1 — да, 0 — уже край. */
  function room(el, dx, dy) {
    if (dy) return dy > 0 ? el.scrollHeight - el.clientHeight - el.scrollTop > 1 : el.scrollTop > 0;
    return dx > 0 ? el.scrollWidth - el.clientWidth - el.scrollLeft > 1 : el.scrollLeft > 0;
  }

  /** Блок с собственной прокруткой, в котором есть что прокручивать. */
  function scrollable(el, st, dx, dy) {
    const o = dy ? st.overflowY : st.overflowX;
    return (o === 'auto' || o === 'scroll') &&
      (dy ? el.scrollHeight - el.clientHeight : el.scrollWidth - el.clientWidth) > 1;
  }

  const CLICKABLE = 'a[href],button,input,select,textarea,[role=button],[onclick]';

  /** За краем (top…bottom) есть что нажать — значит, блок не влез, а не просто декоративный фон. */
  function hidesControl(el, dy, top, bottom) {
    for (const c of el.querySelectorAll(CLICKABLE)) {
      const r = c.getBoundingClientRect();
      if (r.width && r.height && (dy > 0 ? r.bottom > bottom + 1 : r.top < top - 1)) return true;
    }
    return false;
  }

  /** Что находится в точке: ближайшие прокручиваемые блоки, окно поверх страницы, фрейм. */
  function look(x, y, dx, dy) {
    const vw = innerWidth, vh = innerHeight, page = root();
    const res = { inner: null, popup: null, popupEnd: false, clip: null, tall: null, frame: null, over: false };
    const path = [];
    let first = hit(x, y), layer = null;
    // body прокручивается сам, только если у html задан свой overflow; обычно его прокрутка и есть прокрутка страницы
    const bodyOwn = getComputedStyle(document.documentElement).overflowY !== 'visible';
    for (let el = first; el && el !== document.documentElement && el !== page; el = parent(el)) {
      if (el === document.body && !bodyOwn) break;
      const st = getComputedStyle(el);
      path.push([el, st]);
      if (st.position === 'fixed') layer = el;
    }
    if (first && /^(IFRAME|FRAME)$/.test(first.tagName)) res.frame = first;
    res.over = !!layer;
    let inside = !!layer; // path идёт изнутри наружу: пока не дошли до layer, мы внутри окна
    for (const [el, st] of path) {
      if (scrollable(el, st, dx, dy)) {
        if (room(el, dx, dy)) {
          if (inside) res.popup = res.popup || el; else res.inner = res.inner || el;
        } else if (inside) res.popupEnd = true;
      }
      if (inside && dy) {
        const r = el.getBoundingClientRect();
        const off = shifts.get(el) || 0;
        // Уже листали это окно сами — на его краю останавливаемся, а не трогаем страницу под ним
        if (shifts.has(el) || clipped.has(el)) res.popupEnd = true;
        // Содержимое обрезано без прокрутки (overflow: hidden), а под обрезом кнопка — такой блок листается программно
        // (вверх — без условия: прокрутить его, кроме нас, было некому)
        if (!res.clip && st.overflowY === 'hidden' && room(el, 0, dy) &&
            (dy < 0 || hidesControl(el, dy, Math.max(0, r.top), Math.min(vh, r.bottom)))) res.clip = el;
        // Снаружи внутрь важнее: берём самый внешний блок, который торчит за край (или уже сдвинут нами)
        if ((dy > 0 ? r.bottom > vh + 1 : r.top < -1 || off < 0) && r.width > vw * .2 &&
            (off || hidesControl(el, dy, 0, vh))) res.tall = el;
      }
      if (el === layer) inside = false;
    }
    return res;
  }

  function choose(x, y, dx, dy, key) {
    const vw = innerWidth, vh = innerHeight;
    const here = [x, y];
    // Курсор стоит у самого края, а окно до края часто не доходит — смотрим и ближе к середине
    const inward = (v, size, k) => v + (size / 2 - v) * k;
    const points = key ? [here, [vw / 2, vh / 2]] : dy
      ? [here, [x, inward(y, vh, .25)], [x, inward(y, vh, .6)], [vw / 2, inward(y, vh, .3)], [vw / 2, vh / 2]]
      : [here, [inward(x, vw, .25), y], [inward(x, vw, .6), y], [vw / 2, vh / 2]];
    const seen = points.map(p => ({ p, r: look(p[0], p[1], dx, dy) }));

    if (key && seen[0].r.inner) return { el: seen[0].r.inner };
    for (const { r } of seen) if (r.popup) return { el: r.popup };
    for (const { r } of seen) if (r.clip) { clipped.add(r.clip); return { el: r.clip }; }
    for (const { r } of seen) if (r.tall) return { shift: r.tall };
    for (const { p, r } of seen) if (r.over && r.frame) return { wheel: p };

    const page = root();
    const lock = [document.documentElement, document.body].some(e => {
      const s = e && getComputedStyle(e);
      return s && (dy ? s.overflowY : s.overflowX) === 'hidden';
    });
    const canPage = room(page, dx, dy);
    if (canPage && !lock) return { el: page };
    // Страница под окном заперта, а само окно уже на краю — не листаем то, чего не видно
    if (lock && seen.some(({ r }) => r.over && r.popupEnd)) return {};
    for (const { r } of seen) if (r.inner) return { el: r.inner };
    for (const { p, r } of seen) if (r.frame) return { wheel: p };
    return canPage ? { el: page } : {};
  }

  function shift(el, dy) {
    const r = el.getBoundingClientRect(), gap = 12, off = shifts.get(el) || 0;
    const step = dy > 0 ? Math.min(dy, Math.max(0, r.bottom - innerHeight + gap))
      : -Math.min(-dy, Math.max(0, off < 0 ? -off : gap - r.top));
    if (!step) return;
    shifts.set(el, off - step);
    el.style.setProperty('transition', 'none', 'important');
    el.style.setProperty('translate', `0 ${off - step}px`, 'important');
  }

  function onMessage(m) {
    const v = window.visualViewport;
    const w = v ? v.width : innerWidth, h = v ? v.height : innerHeight;
    const x = Math.min(innerWidth - 1, (v ? v.offsetLeft : 0) + m.x * w);
    const y = Math.min(innerHeight - 1, (v ? v.offsetTop : 0) + m.y * h);
    const dx = m.dx * w, dy = m.dy * h, now = performance.now(), dir = `${Math.sign(dx)},${Math.sign(dy)}`;
    // Пока кнопку держат, цель не меняем: дошли до конца окна — не перескакиваем на страницу под ним
    if (!held || held.dir !== dir || now - held.at > 400 || m.key ||
        (held.t.el && !held.t.el.isConnected) || (held.t.shift && !held.t.shift.isConnected)) {
      held = { dir, t: Math.abs(dy) >= Math.abs(dx) ? choose(x, y, 0, dy, m.key) : choose(x, y, dx, 0, m.key) };
    }
    held.at = now;
    const t = held.t;
    if (t.el) t.el.scrollBy({ left: dx, top: dy, behavior: m.key ? 'smooth' : 'instant' });
    else if (t.shift) shift(t.shift, dy);
    else if (t.wheel && port) {
      port.postMessage({ wheel: true, x: (t.wheel[0] - (v ? v.offsetLeft : 0)) / w, y: (t.wheel[1] - (v ? v.offsetTop : 0)) / h });
    }
  }

  function connect() {
    if (port) return;
    try {
      port = browser.runtime.connectNative('bek');
      port.onMessage.addListener(onMessage);
      port.onDisconnect.addListener(() => {
        port = null;
        // Браузер мог ещё не быть готов (первая страница после запуска)
        if (tries++ < 5) setTimeout(connect, 1500);
      });
    } catch (e) { port = null; }
  }

  connect();
  // Вернулись на страницу кнопкой «Назад»: соединение было закрыто
  addEventListener('pageshow', e => { if (e.persisted) { tries = 0; port = null; connect(); } });
})();
