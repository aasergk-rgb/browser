// Kumo Browser ad blocker (document-start, every frame).
// window.__KUMO_AB_ALLOW__ (array of hostnames where blocking is disabled) is prepended by native code.
(function () {
  'use strict';
  if (window.__kumoAb) return;
  window.__kumoAb = true;

  var host = location.hostname;
  var allow = window.__KUMO_AB_ALLOW__ || [];
  try {
    var topHost = (window.top === window) ? host : (location.ancestorOrigins && location.ancestorOrigins.length
      ? new URL(location.ancestorOrigins[location.ancestorOrigins.length - 1]).hostname : host);
    for (var i = 0; i < allow.length; i++) {
      var a = allow[i];
      if (topHost === a || topHost.slice(-(a.length + 1)) === '.' + a) return;
    }
  } catch (e) { }

  function addStyle(css) {
    var put = function () {
      var s = document.createElement('style');
      s.setAttribute('data-kumo', 'ab');
      s.textContent = css;
      (document.head || document.documentElement).appendChild(s);
    };
    if (document.documentElement) put();
    else new MutationObserver(function (m, o) {
      if (document.documentElement) { o.disconnect(); put(); }
    }).observe(document, { childList: true });
  }

  // ---------- Generic cosmetic filters (all sites) ----------
  var HIDE = 'display:none!important;';
  addStyle([
    'ins.adsbygoogle',
    'div[id^="div-gpt-ad"]',
    'iframe[id^="google_ads_iframe"]',
    'iframe[src*="googlesyndication.com"]',
    'iframe[src*="doubleclick.net"]',
    'amp-ad', 'amp-embed[type="taboola"]',
    '.trc_rbox_container', '.OUTBRAIN', 'div[id^="taboola-"]'
  ].join(',') + '{' + HIDE + '}');

  var isYouTube = /(^|\.)youtube\.com$/.test(host) || /(^|\.)youtube-nocookie\.com$/.test(host);
  if (!isYouTube) return;

  // ---------- YouTube / YouTube Music ----------

  // 1) Strip ad data out of player / browse responses before the page sees them
  var AD_KEYS = ['adPlacements', 'adSlots', 'playerAds', 'adBreakHeartbeatParams', 'adBreakParams'];
  function strip(o) {
    if (!o || typeof o !== 'object') return;
    for (var i = 0; i < AD_KEYS.length; i++) {
      if (Object.prototype.hasOwnProperty.call(o, AD_KEYS[i])) delete o[AD_KEYS[i]];
    }
  }
  function prune(o) {
    try {
      if (!o || typeof o !== 'object') return o;
      if (Array.isArray(o)) {
        for (var i = 0; i < o.length && i < 8; i++) prune(o[i]);
        return o;
      }
      strip(o);
      if (o.playerResponse) strip(o.playerResponse);
      if (o.response && typeof o.response === 'object') {
        strip(o.response);
        if (o.response.playerResponse) strip(o.response.playerResponse);
      }
    } catch (e) { }
    return o;
  }

  // Proxies keep the functions looking native (YouTube inspects them and stops playback otherwise)
  try {
    JSON.parse = new Proxy(JSON.parse, {
      apply: function (t, self, args) { return prune(Reflect.apply(t, self, args)); }
    });
  } catch (e) { }
  try {
    Response.prototype.json = new Proxy(Response.prototype.json, {
      apply: function (t, self, args) { return Reflect.apply(t, self, args).then(prune); }
    });
  } catch (e) { }

  ['ytInitialPlayerResponse', 'ytInitialData'].forEach(function (name) {
    var value;
    try {
      Object.defineProperty(window, name, {
        configurable: true,
        get: function () { return value; },
        set: function (v) { value = prune(v); }
      });
    } catch (e) { }
  });

  // 2) Hide ad / promo elements
  addStyle([
    '#masthead-ad', '#player-ads', '#panels > ytd-engagement-panel-section-list-renderer[target-id="engagement-panel-ads"]',
    'ytd-ad-slot-renderer', 'ytd-in-feed-ad-layout-renderer', 'ytd-banner-promo-renderer',
    'ytd-promoted-sparkles-web-renderer', 'ytd-promoted-video-renderer', 'ytd-display-ad-renderer',
    'ytd-companion-slot-renderer', 'ytd-action-companion-ad-renderer', 'ytd-player-legacy-desktop-watch-ads-renderer',
    'ytd-statement-banner-renderer', 'ytd-merch-shelf-renderer', 'ytd-search-pyv-renderer',
    'ytd-rich-item-renderer:has(ytd-ad-slot-renderer)', 'ytd-rich-section-renderer:has(ytd-statement-banner-renderer)',
    'ytd-enforcement-message-view-model',
    'ad-slot-renderer', 'ytm-ad-slot-renderer', 'ytm-promoted-sparkles-web-renderer', 'ytm-promoted-video-renderer',
    'ytm-companion-ad-renderer', 'ytm-companion-slot', 'ytm-rich-item-renderer:has(ad-slot-renderer)',
    'ytm-item-section-renderer:has(ytm-promoted-sparkles-web-renderer)', 'ytm-statement-banner-renderer',
    'ytm-mealbar-promo-renderer', 'ytmusic-mealbar-promo-renderer', 'ytmusic-statement-banner-renderer',
    '.ytp-ad-overlay-container', '.ytp-ad-image-overlay', '.ytp-featured-product', '.ytd-merch-shelf-renderer',
    '.ytp-suggested-action', 'ytm-paid-content-overlay-renderer', '.ytp-paid-content-overlay'
  ].join(',') + '{' + HIDE + '}');

  // 3) Fallback: if an ad still plays, mute it (fast-forward on Music only) and press "Skip".
  //    No seeking to the end: YouTube now stitches ads into the video itself (SSAP), so the "end"
  //    would be the end of the actual video and playback would stop right away.
  var mutedByUs = false, rateByUs = false;
  var SKIP = '.ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-skip-ad-button,' +
    '.ytp-ad-skip-button-slot button,.ytp-ad-skip-button-container button,.videoAdUiSkipButton,' +
    'button[class*="skip-ad"],button[id^="skip-button"],[class*="ad-skip-button"],[class*="skip-ad-button"]';

  // youtube.com (not Music) pauses / stalls ads whose speed is changed, so there we only mute and press "Skip".
  var isMusic = /^music\./.test(host);
  var adStallAt = 0, adLastTime = -1;

  function tick() {
    var player = document.querySelector('.html5-video-player');
    var adShowing = !!player && (player.classList.contains('ad-showing') || player.classList.contains('ad-interrupting'));
    var v = player ? player.querySelector('video') : null;
    if (adShowing && v) {
      if (!v.muted) { v.muted = true; mutedByUs = true; }
      if (isMusic) {
        try { if (v.playbackRate < 16) { v.playbackRate = 16; rateByUs = true; } } catch (e) { }
      }
      if (v.paused) { try { v.play(); } catch (e) { } }
      // Ad not progressing for 2 s -> nudge it
      if (v.currentTime === adLastTime) {
        if (!adStallAt) adStallAt = Date.now();
        else if (Date.now() - adStallAt > 2000) { adStallAt = 0; try { v.play(); } catch (e) { } }
      } else { adStallAt = 0; adLastTime = v.currentTime; }
    } else if (v && (mutedByUs || rateByUs)) {
      if (mutedByUs) { v.muted = false; mutedByUs = false; }
      if (rateByUs) { try { v.playbackRate = 1; } catch (e) { } rateByUs = false; }
      adStallAt = 0; adLastTime = -1;
    }
    var btn = document.querySelector(SKIP);
    if (btn) { try { btn.click(); } catch (e) { } }
    var close = document.querySelector('.ytp-ad-overlay-close-button');
    if (close) { try { close.click(); } catch (e) { } }

    // "Ad blockers are not allowed" dialog -> remove it and resume playback
    var enf = document.querySelector('ytd-enforcement-message-view-model');
    if (enf) {
      var dlg = enf.closest('tp-yt-paper-dialog') || enf;
      dlg.remove();
      var bd = document.querySelector('tp-yt-iron-overlay-backdrop');
      if (bd) bd.remove();
      var mv = document.querySelector('video');
      if (mv && mv.paused) { try { mv.play(); } catch (e) { } }
    }
  }
  setInterval(tick, 300);
})();
