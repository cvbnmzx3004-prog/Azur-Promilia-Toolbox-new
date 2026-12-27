/*
 * 注入 promilia.wiki 互动地图页的脚本：当前位置 + 100 米圈、迷雾、当天标记，以及两种版面：
 *   full = 游戏内全屏：左侧筛选栏改成抽屉，收起时地图占满，展开时盖在地图上；
 *   mini = 浮窗小地图：只留地图本身，按比例缩小，网页的栏目和按钮都不显示（筛选结果照旧）。
 * 版面只靠加 data-azp* 属性和一段样式实现，不删改网页内容，去掉属性就恢复原样；
 * 侧栏按「地图左边那一整列」的几何关系找，不写死网站的类名，网站改版也不容易失效。
 * 网页拿不到工具的任何接口（工具这边定时调 __azp.tick 取状态）。
 * 坐标一律是网站自己的 [lat, lng]（换算在 SiteMap.java）。
 *
 * 返回 'ok' = 装好了；'noL' = 网页还没加载好（或者不再用 Leaflet）。
 */
(function () {
  'use strict';
  if (window.__azp) return 'ok';
  var L = window.L;
  if (!L || !L.Map || !L.layerGroup) return 'noL';

  var A = window.__azp = {}, cur = null, best = 0, hooked = null, lastResize = 0;
  var follow = true, wantGo = false, wantAll = false, lastP = null, fix = 0, goAt = 0, events = [];
  var me = null, ring = null, fogLayer = null, markG = null;
  var data = { fog: null, marks: [] };

  function isMap(m) {
    try { return !!m && m instanceof L.Map && !!m._container && !!m._loaded && document.contains(m._container); }
    catch (e) { return false; }
  }

  // ---- 找网页自己的地图对象：先看全局变量，找不到再借 Leaflet 原型方法的 this 认出来

  function unhook() {
    if (hooked) for (var k in hooked) L.Map.prototype[k] = hooked[k];
    hooked = null;
  }

  function hook() {
    if (hooked) return;
    hooked = {};
    ['invalidateSize', 'getZoom', 'getCenter'].forEach(function (k) {
      var old = L.Map.prototype[k];
      hooked[k] = old;
      L.Map.prototype[k] = function () { seen(this); return old.apply(this, arguments); };
    });
  }

  function seen(m) {
    if (!isMap(m) || m === cur) return;
    var a = m._container.clientWidth * m._container.clientHeight;
    if (!isMap(cur) || a > best) { cur = m; best = a; }      // 有小地图控件时取大的那张
  }

  function find() {
    if (isMap(cur)) { if (hooked) unhook(); return cur; }
    cur = null; best = 0;
    try { if (typeof map !== 'undefined') seen(map); } catch (e) { }
    if (!cur) Object.keys(window).forEach(function (k) { try { seen(window[k]); } catch (e) { } });
    if (!cur) {
      hook();
      if (Date.now() - lastResize > 1500) {                  // Leaflet 收到 resize 会调 invalidateSize
        lastResize = Date.now();
        try { window.dispatchEvent(new Event('resize')); } catch (e) { }
      }
    }
    return cur;
  }

  // ---- 图层

  function pane(m, name, z) {
    var p = m.getPane(name) || m.createPane(name);
    p.style.zIndex = z;
    p.style.pointerEvents = 'none';
  }

  function bind(m) {
    if (m.__azpBound) return;
    m.__azpBound = true;
    me = ring = fogLayer = markG = null;
    lastP = null;
    pane(m, 'azpFog', 450);                                   // 瓦片底图(200)、整图底图(400，夏露露村) 之上，网页的点位(600)之下
    pane(m, 'azpTop', 660);
    m.on('dragstart', function () { follow = false; });
    m.on('contextmenu', function (e) {                        // 长按
      var p = m.latLngToContainerPoint(e.latlng), q = m.containerPointToLatLng(L.point(p.x + 26, p.y));
      if (events.length < 8) events.push([e.latlng.lat.toFixed(2), e.latlng.lng.toFixed(2), Math.abs(q.lng - e.latlng.lng).toFixed(2)].join(','));
    });
    drawFog(m); drawMarks(m);
  }

  function drop(l) { try { if (l) l.remove(); } catch (e) { } return null; }

  function drawFog(m) {
    var f = data.fog;
    if (!f) { fogLayer = drop(fogLayer); return; }
    var b = [[f.n - f.side, 0], [f.n, f.side]];
    if (fogLayer) { fogLayer.setUrl(f.url); fogLayer.setBounds(L.latLngBounds(b)); }
    else fogLayer = L.imageOverlay(f.url, b, { pane: 'azpFog', interactive: false }).addTo(m);
  }

  function dot(size, css) {
    return L.divIcon({ className: '', iconSize: [size, size], iconAnchor: [size / 2, size / 2],
      html: '<div style="box-sizing:border-box;width:' + size + 'px;height:' + size + 'px;border-radius:50%;' + css + '"></div>' });
  }

  function put(g, p, icon, paneName) {
    L.marker(p, { icon: icon, pane: paneName, interactive: false, keyboard: false }).addTo(g);
  }

  function drawMarks(m) {
    markG = drop(markG);
    if (!data.marks.length) return;
    markG = L.layerGroup();
    var ic = dot(26, 'background:rgba(255,77,109,.3);border:3px solid #ff4d6d');
    data.marks.forEach(function (p) { put(markG, p, ic, 'azpTop'); });
    markG.addTo(m);
  }

  // 圆画成多边形：不管网页用哪种坐标系，大小都对
  function circle(p, r) {
    var a = [];
    for (var i = 0; i < 48; i++) a.push([p[0] + r * Math.sin(i * Math.PI / 24), p[1] + r * Math.cos(i * Math.PI / 24)]);
    return a;
  }

  function drawMe(m, p, r) {
    if (!me) {
      me = L.marker(p, { icon: dot(20, 'background:#ffc95e;border:3px solid #0a1325;box-shadow:0 0 0 2px #ffc95e'), pane: 'azpTop', interactive: false, keyboard: false }).addTo(m);
      ring = L.polygon(circle(p, r), { pane: 'azpTop', color: '#ffc95e', weight: 2, opacity: .9, fill: false, interactive: false }).addTo(m);
    } else { me.setLatLng(p); ring.setLatLngs(circle(p, r)); }
  }

  function hideAll() { me = drop(me); ring = drop(ring); fogLayer = drop(fogLayer); markG = drop(markG); }

  // ---- 版面：full（抽屉式筛选栏）/ mini（只留地图）

  var MINI_W = 280;                                           // 浮窗里按这么宽（CSS 像素）排版，再整体缩小
  var view = '', sideEl = null, boxEl = null, mainEl = null, sideTry = 0, marked = [], sized = '';
  var CSS = [
    'html[data-azp=mini],html[data-azp=mini] body{margin:0!important;padding:0!important;overflow:hidden!important;background:#0a1325!important}',
    'html[data-azp=mini] [data-azp-path]{position:fixed!important;left:0!important;top:0!important;right:auto!important;bottom:auto!important;' +
      'width:100%!important;height:100%!important;min-width:0!important;min-height:0!important;max-width:none!important;max-height:none!important;' +
      'margin:0!important;padding:0!important;border:0!important;border-radius:0!important;transform:none!important;filter:none!important;' +
      'contain:none!important;opacity:1!important;visibility:visible!important;display:block!important}',
    'html[data-azp=mini] [data-azp-path=up]>:not([data-azp-path]){display:none!important}',
    'html[data-azp=mini] [data-azp-path=map]{width:var(--azp-mw)!important;height:var(--azp-mh)!important;' +
      'transform:scale(var(--azp-ms))!important;transform-origin:0 0!important}',
    'html[data-azp=mini] .leaflet-control-container,html[data-azp=mini] .leaflet-popup-pane,html[data-azp=mini] .leaflet-tooltip-pane{display:none!important}',
    'html[data-azp=full] [data-azp-box]{grid-template-columns:minmax(0,1fr)!important;padding-left:0!important}',
    'html[data-azp=full] [data-azp-main]{grid-column:1/-1!important;margin-left:0!important;left:0!important;width:100%!important;' +
      'max-width:none!important;flex:1 1 100%!important}',
    'html[data-azp=full] [data-azp-main=fix]{position:fixed!important;right:0!important;top:var(--azp-top)!important;bottom:0!important;' +
      'width:auto!important;height:auto!important;max-height:none!important}',
    'html[data-azp=full] [data-azp-side]{position:fixed!important;left:0!important;top:0!important;bottom:0!important;right:auto!important;' +
      'width:var(--azp-w)!important;min-width:0!important;max-width:none!important;height:auto!important;max-height:none!important;margin:0!important;' +
      'box-sizing:border-box!important;overflow-x:hidden!important;overflow-y:auto!important;display:var(--azp-d)!important;z-index:2147483000!important;' +
      'border-top:var(--azp-pad) solid transparent!important;background-clip:border-box!important;' +
      'box-shadow:0 0 24px rgba(0,0,0,.45)!important;transform:none!important;transition:transform .2s ease,visibility .2s!important}',
    'html[data-azp=full] [data-azp-side=closed]{transform:translateX(-110%)!important;visibility:hidden!important;pointer-events:none!important}',
    '.azp-list{position:fixed;z-index:2147483600;overflow-y:auto;background:#fffdf8;color:#222;border:1px solid #b9a57d;border-radius:10px;' +
      'box-shadow:0 8px 28px rgba(0,0,0,.4);font:15px/1.4 sans-serif}',
    '.azp-list div{padding:11px 14px;border-bottom:1px solid #eee3cb}.azp-list div[data-on]{background:#ffe9b0;font-weight:700}.azp-list div[data-off]{color:#aaa}'
  ].join('\n');

  function mark(el, k, v) { if (el.getAttribute(k) !== v) el.setAttribute(k, v); if (marked.indexOf(el) < 0) marked.push(el); }

  function clearLayout() {
    marked.forEach(function (e) { ['data-azp-path', 'data-azp-side', 'data-azp-box', 'data-azp-main'].forEach(function (k) { e.removeAttribute(k); }); });
    marked = []; sideEl = boxEl = mainEl = null; sideTry = 0;
    document.documentElement.removeAttribute('data-azp');
    closeList();
  }

  /** 从地图往外一层层找：同一层里贴着左边、又窄又高、里面有勾选框 / 下拉 / 按钮的那一块就是筛选栏 */
  function findSide(m) {
    var W = innerWidth, H = innerHeight, k = m._container, bestE = null, bestA = 0;
    for (; k && k.parentElement && k !== document.body; k = k.parentElement) {
      var kids = k.parentElement.children;
      for (var i = 0; i < kids.length; i++) {
        var e = kids[i];
        if (e === k || e.contains(m._container)) continue;
        var q = e.getBoundingClientRect();
        if (q.width < 140 || q.width > W * .8 || q.height < H * .5 || q.left > 8 || q.right < 140) continue;
        if (!e.querySelector('input,select,button,[role=checkbox],[role=switch]')) continue;
        var a = q.width * q.height;
        if (a > bestA) { bestA = a; bestE = e; sideEl = e; boxEl = k.parentElement; mainEl = k; }
      }
    }
    return !!bestE;
  }

  function wide(el, h0) { var q = el.getBoundingClientRect(); return q.left <= 4 && q.right >= innerWidth - 4 && q.height >= h0 * .9; }

  /** 返回 1 = 筛选栏已经变成抽屉（或本来就不需要），0 = 没找到筛选栏 */
  function layout(m, s) {
    var v = s.v || '', root = document.documentElement;
    if (v !== view || (v === 'full' && sideEl && !document.contains(sideEl))) { clearLayout(); view = v; }
    if (!v) return 0;
    if (!document.getElementById('azp-css')) {
      var st = document.createElement('style');
      st.id = 'azp-css'; st.textContent = CSS;
      (document.head || root).appendChild(st);
    }
    var ok = 1;
    if (v === 'mini') {
      var k = m._container;
      mark(k, 'data-azp-path', 'map');
      for (k = k.parentElement; k && k !== root; k = k.parentElement) mark(k, 'data-azp-path', 'up');
      var z = Math.min(1, innerWidth / MINI_W);
      root.style.setProperty('--azp-ms', z);
      root.style.setProperty('--azp-mw', innerWidth / z + 'px');
      root.style.setProperty('--azp-mh', innerHeight / z + 'px');
      root.setAttribute('data-azp', 'mini');
    } else {
      if (!sideEl) {
        ok = 0;
        if (sideTry < 40) {                                   // 网页的栏目可能晚一点才生成，多看几眼
          sideTry++;
          if (findSide(m)) {
            var q = sideEl.getBoundingClientRect(), t = mainEl.getBoundingClientRect();
            root.style.setProperty('--azp-w', Math.min(q.width, innerWidth * .6) + 'px');
            root.style.setProperty('--azp-d', getComputedStyle(sideEl).display);
            root.style.setProperty('--azp-top', Math.max(0, t.top) + 'px');
            mark(boxEl, 'data-azp-box', '1');
            mark(mainEl, 'data-azp-main', '1');
            mark(sideEl, 'data-azp-side', s.side ? 'open' : 'closed');
            root.setAttribute('data-azp', 'full');
            if (!wide(mainEl, t.height)) mark(mainEl, 'data-azp-main', 'fix');   // 特殊排版：直接钉满
            ok = 1;
          }
        }
      }
      if (sideEl) {
        root.setAttribute('data-azp', 'full');
        root.style.setProperty('--azp-pad', Math.max(0, (s.pad || 0) / (window.devicePixelRatio || 1)) + 'px');
        mark(boxEl, 'data-azp-box', '1');
        mark(mainEl, 'data-azp-main', mainEl.getAttribute('data-azp-main') || '1');
        mark(sideEl, 'data-azp-side', s.side ? 'open' : 'closed');
        if (!s.side) closeList();
      }
    }
    var c = m._container, key = v + c.clientWidth + 'x' + c.clientHeight;
    if (key !== sized) {                                      // 版面变了：让地图按新尺寸重排，跟随时回到角色
      sized = key;
      m.invalidateSize({ animate: false, pan: false });
      lastP = null;
      if (follow && Date.now() - goAt < 4000) wantGo = true;  // 换窗口后网页尺寸晚一拍才变：缩放要按新尺寸重算
    }
    return ok;
  }

  // 悬浮窗里系统弹不出原生下拉框（没有 Activity，会报错），改在网页里弹一个列表
  var list = null;
  function closeList() { if (list) { list.remove(); list = null; } }
  function onSelect(e) {
    var t = e.target;
    if (list && !list.contains(t)) { closeList(); if (view === 'full') { e.preventDefault(); e.stopPropagation(); } return; }
    t = t && t.closest ? t.closest('select') : null;
    if (view !== 'full' || !t || t.disabled || t.multiple) return;
    e.preventDefault(); e.stopPropagation();
    if (e.type !== 'click') return;
    var q = t.getBoundingClientRect(), below = innerHeight - q.bottom;
    list = document.createElement('div');
    list.className = 'azp-list';
    list.style.left = q.left + 'px'; list.style.width = Math.max(q.width, 180) + 'px';
    if (below >= q.top) { list.style.top = q.bottom + 4 + 'px'; list.style.maxHeight = below - 12 + 'px'; }
    else { list.style.bottom = innerHeight - q.top + 4 + 'px'; list.style.maxHeight = q.top - 12 + 'px'; }
    [].forEach.call(t.options, function (o, i) {
      var d = document.createElement('div');
      d.textContent = o.text;
      if (o.disabled) d.setAttribute('data-off', '1');
      if (i === t.selectedIndex) d.setAttribute('data-on', '1');
      d.addEventListener('click', function (ev) {
        ev.stopPropagation();
        if (o.disabled) return;
        closeList();
        if (t.selectedIndex === i) return;
        t.selectedIndex = i;
        t.dispatchEvent(new Event('input', { bubbles: true }));
        t.dispatchEvent(new Event('change', { bubbles: true }));
      });
      list.appendChild(d);
    });
    document.body.appendChild(list);
  }
  ['mousedown', 'click'].forEach(function (k) { document.addEventListener(k, onSelect, true); });

  /** 网页此刻在看哪张图（从网址认；认不出返回空） */
  function pageMap() {
    var x = /[?&#\/]map=(tc-\d+)/.exec(location.href);
    return x ? x[1] : '';
  }

  // ---- 给工具调的

  A.go = function () { follow = true; wantGo = true; goAt = Date.now(); };
  A.all = function () { follow = false; wantAll = true; };
  A.setFog = function (f) { data.fog = f; if (isMap(cur) && cur.__azpBound && !A.away) drawFog(cur); };
  A.setMarks = function (list) { data.marks = list; if (isMap(cur) && cur.__azpBound && !A.away) drawMarks(cur); };
  A.off = function () { data = { fog: null, marks: [] }; hideAll(); };
  A.zoom = function (d) { if (isMap(cur)) { follow = true; cur.setZoom(cur.getZoom() + d, { animate: false }); lastP = null; } };
  A.info = function () {
    var m = cur;
    if (!isMap(m)) return 'nomap';
    var b = m.options.maxBounds, c = m.getCenter();
    return 'zoom ' + m.getZoom() + ' [' + m.getMinZoom() + ',' + m.getMaxZoom() + '] 中心 ' + c.lat.toFixed(0) + ',' + c.lng.toFixed(0)
      + ' 边界 ' + (b ? L.latLngBounds(b).toBBoxString() : '无') + ' ' + location.search;
  };

  /**
   * s = { id: 网站地图编号, n: 边长, p: [lat, lng] 或 null, r: 100 米圈半径, span: 「我的位置」要看多宽,
   *       v: 版面 'full' / 'mini' / ''（不动网页）, side: 筛选栏展开, pad: 筛选栏顶上让开多少物理像素, off: 缩放再加几级 }
   * 返回 "状态|跟随|网页在看哪张图|长按事件|筛选栏找到了没有"；状态：ok / nomap（还没找到地图对象）/ other（在看别的图）/ range（位置不在网页的边界里）
   */
  A.tick = function (s) {
    var m = find();
    if (!m) return 'nomap|' + (follow ? 1 : 0) + '|||0';
    bind(m);
    var sd = layout(m, s);
    var pm = pageMap(), st = 'ok';
    if (pm && pm !== s.id) {
      if (!A.away) { A.away = true; hideAll(); }
      events = [];
      return 'other|' + (follow ? 1 : 0) + '|' + pm + '||' + sd;
    }
    if (A.away) { A.away = false; drawFog(m); drawMarks(m); }
    if (wantAll) { wantAll = false; m.fitBounds([[0, 0], [s.n, s.n]], { animate: false }); }
    var p = s.p;
    if (p) {
      var b = m.options.maxBounds;
      if (p[0] < 0 || p[1] < 0 || p[0] > s.n || p[1] > s.n || (b && !L.latLngBounds(b).pad(.1).contains(p))) st = 'range';
      else {
        drawMe(m, p, s.r);
        if (wantGo) {
          wantGo = false;
          m.fitBounds([[p[0] - s.span / 2, p[1] - s.span / 2], [p[0] + s.span / 2, p[1] + s.span / 2]], { animate: false });
          if (s.off) m.setZoom(m.getZoom() + s.off, { animate: false });
          lastP = p; fix = 0;
        } else if (follow) {
          if (!lastP || lastP[0] !== p[0] || lastP[1] !== p[1]) { lastP = p; fix = 0; m.setView(p, m.getZoom(), { animate: false }); }
          // 换版面时 Leaflet 会自己启动一段「拉回边界」的平移，把视图带偏：核对一次，偏了就拉回来（位置靠近地图边缘时本来就居不了中，最多试 4 次）
          else if (fix < 4) {
            var o = m.latLngToContainerPoint(p).subtract(m.getSize().divideBy(2));
            if (Math.abs(o.x) + Math.abs(o.y) > 3) { fix++; m.setView(p, m.getZoom(), { animate: false }); }
          }
        }
      }
    }
    var ev = events.join(';');
    events = [];
    return st + '|' + (follow ? 1 : 0) + '|' + pm + '|' + ev + '|' + sd;
  };
  return 'ok';
})();
