// Kumo Browser media bridge
// Injected into every frame at document-start.
// 1) Background playback: always make the page look "visible" so it never pauses itself
// 2) Report media state to the native side (notification / PiP control)
// 3) Receive commands from native side (play / pause / next / seek / PiP layout)
(function () {
  'use strict';
  if (window.__kumoInjected) return;
  window.__kumoInjected = true;

  var BG = (window.__KUMO_BG__ !== false);
  var bridge = window.KumoBridge;
  // youtube.com (not Music) checks the page for modified browser functions and stops the stream when it
  // finds some. The WebView itself keeps the page visible (KumoWebView), so we touch as little as possible there.
  var STEALTH = /(^|\.)youtube\.com$/.test(location.hostname) && !/^music\./.test(location.hostname);

  // Wrap a native function with a Proxy: unlike a plain replacement, toString() etc. still look native.
  function hook(obj, name, fn) {
    try {
      var orig = obj[name];
      if (typeof orig !== 'function') return;
      obj[name] = new Proxy(orig, { apply: function (t, self, args) { return fn(t, self, args); } });
    } catch (e) { }
  }

  // ---------- 1. Disguise page visibility ----------
  if (BG && !STEALTH) {
    try {
      var def = function (name, value) {
        Object.defineProperty(Document.prototype, name, {
          configurable: true, enumerable: true,
          get: function () { return value; }
        });
      };
      def('hidden', false);
      def('webkitHidden', false);
      def('visibilityState', 'visible');
      def('webkitVisibilityState', 'visible');
      hook(Document.prototype, 'hasFocus', function () { return true; });
    } catch (e) { }
    var stop = function (e) { e.stopImmediatePropagation(); };
    ['visibilitychange', 'webkitvisibilitychange'].forEach(function (t) {
      window.addEventListener(t, stop, true);
      document.addEventListener(t, stop, true);
    });
    window.addEventListener('blur', function (e) {
      if (e.target === window) e.stopImmediatePropagation();
    }, true);
    window.addEventListener('pagehide', function (e) {
      if (!e.persisted) return;
      e.stopImmediatePropagation();
    }, true);
  }

  // ---------- 2. Media tracking ----------
  var current = null;
  var handlers = {};
  var lastJson = '';
  var bgMode = false;          // native side tells us when the app is in the background
  var commandedPause = false;  // pause requested by the user via notification / PiP
  var autoResumes = [];

  try {
    if (navigator.mediaSession && navigator.mediaSession.setActionHandler) {
      hook(MediaSession.prototype, 'setActionHandler', function (t, self, args) {
        handlers[args[0]] = args[1];
        return Reflect.apply(t, self, args);
      });
    }
  } catch (e) { }

  function post(obj) {
    if (!bridge) bridge = window.KumoBridge;
    if (!bridge) return;
    try { bridge.postMessage(JSON.stringify(obj)); } catch (e) { }
  }

  function absUrl(u) {
    try { return new URL(u, location.href).href; } catch (e) { return ''; }
  }

  function isPlaying(m) {
    return m && !m.paused && !m.ended && m.readyState > 2;
  }

  function findBestMedia() {
    var list = document.querySelectorAll('video,audio');
    var best = null, bestScore = -1;
    for (var i = 0; i < list.length; i++) {
      var m = list[i];
      var score = 0;
      if (!m.paused) score += 1e9;
      if (m.tagName === 'VIDEO') score += (m.videoWidth * m.videoHeight) || (m.clientWidth * m.clientHeight);
      if (m.currentTime > 0) score += 1;
      if (score > bestScore) { best = m; bestScore = score; }
    }
    return best;
  }

  function report() {
    var m = current;
    if (!m) return;
    var md = null;
    try { md = navigator.mediaSession && navigator.mediaSession.metadata; } catch (e) { }
    var art = '';
    if (md && md.artwork && md.artwork.length) {
      var a = md.artwork[md.artwork.length - 1];
      art = absUrl(a.src);
    }
    var state = {
      type: 'media',
      playing: !m.paused && !m.ended,
      isVideo: m.tagName === 'VIDEO',
      title: (md && md.title) || (window.top === window ? document.title : '') || '',
      artist: (md && md.artist) || '',
      album: (md && md.album) || '',
      artwork: art,
      duration: isFinite(m.duration) ? m.duration : 0,
      position: m.currentTime || 0,
      rate: m.playbackRate || 1,
      muted: !!m.muted || m.volume === 0,
      width: m.videoWidth || 0,
      height: m.videoHeight || 0,
      hasNext: !!handlers.nexttrack,
      hasPrev: !!handlers.previoustrack,
      page: location.href
    };
    var json = JSON.stringify(state);
    if (json === lastJson) return;
    lastJson = json;
    post(state);
  }

  function attach(m) {
    if (!m || m.__kumoAttached) return;
    m.__kumoAttached = true;
    ['play', 'playing', 'pause', 'ended', 'loadedmetadata', 'seeked', 'ratechange', 'emptied'].forEach(function (t) {
      m.addEventListener(t, function () {
        if (t === 'play' || t === 'playing') { current = m; commandedPause = false; }
        if (t === 'pause') maybeResume(m);
        if (m === current) report();
      });
    });
  }

  // Safety net: if the engine pauses a video by itself after the app went to the background,
  // resume it (at most 3 times within 10 seconds to avoid fighting with the page).
  function maybeResume(m) {
    if (!BG || !bgMode || commandedPause || m.ended || m !== current) return;
    var now = Date.now();
    autoResumes = autoResumes.filter(function (t) { return now - t < 10000; });
    if (autoResumes.length >= 3) return;
    autoResumes.push(now);
    setTimeout(function () { if (m.paused && !commandedPause && bgMode) { try { m.play(); } catch (e) { } } }, 150);
  }

  // Network came back (e.g. after the device woke from Doze): resume what the network drop paused
  window.addEventListener('online', function () {
    var m = current;
    if (!BG || !bgMode || commandedPause || !m || !m.paused || m.ended) return;
    setTimeout(function () { if (m.paused && !commandedPause && bgMode) { try { m.play(); } catch (e) { } } }, 800);
  });

  // ---------- Debug log (shown in Settings > PiP / background playback check) ----------
  function shortSrc(m) { var u = m.currentSrc || m.src || ''; return u.slice(0, 5) === 'blob:' ? 'blob' : u.slice(-30); }
  function dlog(msg) { post({ type: 'log', msg: (window.top === window ? '' : '[iframe] ') + msg }); }
  var lastPauseStack = '';
  hook(HTMLMediaElement.prototype, 'pause', function (t, self, args) {
    try {
      var st = (new Error().stack || '').split('\n').slice(2, 6).map(function (l) {
        return l.trim().replace(/^at /, '').replace(/https?:\/\/[^/]+\//, '').slice(0, 70);
      }).join(' < ');
      lastPauseStack = (commandedPause ? 'native ' : '') + st;
    } catch (e) { }
    return Reflect.apply(t, self, args);
  });
  ['play', 'pause', 'ended', 'error', 'emptied'].forEach(function (t) {
    document.addEventListener(t, function (e) {
      var m = e.target;
      if (!(m instanceof HTMLMediaElement)) return;
      var info = t + ' ' + m.tagName.toLowerCase() + ' t=' + (m.currentTime || 0).toFixed(1) +
        (m.muted ? ' muted' : '') + ' src=' + shortSrc(m) +
        ' hidden=' + document.hidden + ' focus=' + document.hasFocus();
      if (t === 'pause') { info += ' by=' + (lastPauseStack || 'engine/unknown'); lastPauseStack = ''; }
      if (t === 'error' && m.error) info += ' code=' + m.error.code + ' ' + (m.error.message || '');
      dlog(info);
    }, true);
  });

  document.addEventListener('play', function (e) {
    if (e.target instanceof HTMLMediaElement) { attach(e.target); current = e.target; report(); }
  }, true);

  // Catch media elements that are not in the DOM (new Audio()) or inside shadow roots
  if (!STEALTH) {
    hook(HTMLMediaElement.prototype, 'play', function (t, self, args) {
      attach(self);
      current = self;
      var r = Reflect.apply(t, self, args);
      setTimeout(report, 50);
      return r;
    });
  }

  setInterval(function () {
    if (!current || (current.paused && !current.isConnected)) {
      var b = findBestMedia();
      if (b && !b.paused) { attach(b); current = b; }
    }
    if (current) {
      // only send periodic position updates while playing
      if (!current.paused) lastJson = '';
      report();
    }
  }, 1000);

  // ---------- 3. Commands from native ----------
  var pipSaved = null;

  function pipEnter(target) {
    if (!target) return null;
    if (pipSaved && pipSaved.el === target) return true;
    pipExit();
    pipSaved = { el: target, style: target.getAttribute('style'), popover: target.getAttribute('popover') };
    var css = 'position:fixed!important;inset:0!important;left:0!important;top:0!important;' +
      'width:100vw!important;height:100vh!important;max-width:none!important;max-height:none!important;' +
      'margin:0!important;padding:0!important;border:0!important;z-index:2147483647!important;' +
      'background:#000!important;object-fit:contain!important;transform:none!important;';
    target.setAttribute('style', (pipSaved.style || '') + ';' + css);
    try {
      if (target.showPopover) {
        target.setAttribute('popover', 'manual');
        target.showPopover();
      }
    } catch (e) { }
    return true;
  }

  function pipExit() {
    if (!pipSaved) return;
    var el = pipSaved.el;
    try { if (el.hidePopover && el.matches(':popover-open')) el.hidePopover(); } catch (e) { }
    if (pipSaved.popover === null) el.removeAttribute('popover'); else el.setAttribute('popover', pipSaved.popover);
    if (pipSaved.style === null) el.removeAttribute('style'); else el.setAttribute('style', pipSaved.style);
    pipSaved = null;
  }

  function largestIframe() {
    var list = document.querySelectorAll('iframe');
    var best = null, area = 0;
    for (var i = 0; i < list.length; i++) {
      var r = list[i].getBoundingClientRect();
      var a = r.width * r.height;
      if (a > area) { area = a; best = list[i]; }
    }
    return best;
  }

  function command(cmd, arg) {
    var m = current || findBestMedia();
    switch (cmd) {
      case 'play':
        if (handlers.play) { try { handlers.play({ action: 'play' }); break; } catch (e) { } }
        if (m) m.play();
        break;
      case 'pause':
        commandedPause = true;
        if (handlers.pause) { try { handlers.pause({ action: 'pause' }); break; } catch (e) { } }
        if (m) m.pause();
        break;
      case 'toggle':
        command(m && !m.paused ? 'pause' : 'play');
        break;
      case 'next':
        if (handlers.nexttrack) handlers.nexttrack({ action: 'nexttrack' });
        else if (m) m.currentTime = Math.min(m.duration || 0, m.currentTime + 10);
        break;
      case 'prev':
        if (handlers.previoustrack) handlers.previoustrack({ action: 'previoustrack' });
        else if (m) m.currentTime = Math.max(0, m.currentTime - 10);
        break;
      case 'seek':
        if (handlers.seekto) { try { handlers.seekto({ action: 'seekto', seekTime: arg }); break; } catch (e) { } }
        if (m) m.currentTime = arg;
        break;
      case 'stop':
        commandedPause = true;
        if (m) m.pause();
        break;
      case 'pipEnter':
        // in the frame that owns the video
        var v = (current && current.tagName === 'VIDEO') ? current : null;
        if (!v) { var b = findBestMedia(); if (b && b.tagName === 'VIDEO') v = b; }
        if (v) {
          pipEnter(v);
          post({ type: 'pipReady', width: v.videoWidth || 16, height: v.videoHeight || 9 });
        } else if (window.top === window && arg === 1) {
          // video lives inside an iframe – blow up the biggest iframe
          pipEnter(largestIframe());
        }
        break;
      case 'bg':
        bgMode = (arg === 1);
        break;
      case 'pipExit':
        pipExit();
        break;
    }
  }

  function onNative(e) {
    try {
      var msg = JSON.parse(e.data);
      command(msg.cmd, msg.arg);
    } catch (err) { }
  }

  function hookBridge() {
    if (!bridge) bridge = window.KumoBridge;
    if (bridge) {
      bridge.onmessage = onNative;
      post({ type: 'hello', main: window.top === window });
      return true;
    }
    return false;
  }
  if (!hookBridge()) {
    var tries = 0;
    var t = setInterval(function () { if (hookBridge() || ++tries > 20) clearInterval(t); }, 100);
  }
})();
