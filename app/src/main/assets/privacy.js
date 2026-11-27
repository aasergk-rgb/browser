// Kumo Browser – Super Private mode hardening (document-start, every frame).
(function () {
  'use strict';
  if (window.__kumoPriv) return;
  window.__kumoPriv = true;

  function def(obj, key, value) {
    try { Object.defineProperty(obj, key, { configurable: true, enumerable: true, get: function () { return value; } }); } catch (e) { }
  }

  // ---- WebRTC: prevents leaking the real (local / public) IP address ----
  ['RTCPeerConnection', 'webkitRTCPeerConnection', 'RTCDataChannel', 'RTCSessionDescription', 'RTCIceCandidate']
    .forEach(function (n) { try { Object.defineProperty(window, n, { value: undefined, configurable: false, writable: false }); } catch (e) { } });
  try { if (navigator.mediaDevices) def(MediaDevices.prototype, 'enumerateDevices', function () { return Promise.resolve([]); }); } catch (e) { }

  // ---- Navigator: hide hardware details & opt out of tracking ----
  var N = Navigator.prototype;
  def(N, 'hardwareConcurrency', 4);
  def(N, 'deviceMemory', 4);
  def(N, 'globalPrivacyControl', true);
  def(N, 'doNotTrack', '1');
  try { def(N, 'languages', Object.freeze([navigator.language])); } catch (e) { }
  ['getBattery', 'bluetooth', 'usb', 'serial', 'hid', 'xr', 'connection', 'getInstalledRelatedApps', 'keyboard']
    .forEach(function (k) { def(N, k, undefined); });

  // ---- Referrer: only expose the origin ----
  try {
    var refDesc = Object.getOwnPropertyDescriptor(Document.prototype, 'referrer');
    Object.defineProperty(Document.prototype, 'referrer', {
      configurable: true, get: function () {
        var r = refDesc.get.call(this);
        try { return r ? new URL(r).origin + '/' : r; } catch (e) { return ''; }
      }
    });
  } catch (e) { }

  // ---- window.name is a classic cross-site tracking channel ----
  try { if (window.top === window) window.name = ''; } catch (e) { }

  // ---- Canvas fingerprinting: add invisible per-session noise to read-backs ----
  var seed = (Math.random() * 0x7fffffff) | 0;
  function rnd(i) { var x = (seed ^ (i * 2654435761)) >>> 0; x ^= x << 13; x ^= x >>> 17; x ^= x << 5; return x >>> 0; }
  function noise(data) {
    for (var i = 0; i < data.length; i += 4) {
      if ((rnd(i) & 31) === 0) data[i + (rnd(i + 1) % 3)] ^= 1;
    }
  }
  try {
    var C2D = CanvasRenderingContext2D.prototype;
    var origGet = C2D.getImageData;
    C2D.getImageData = function () { var d = origGet.apply(this, arguments); try { noise(d.data); } catch (e) { } return d; };
    function noisyCopy(canvas) {
      if (!canvas.width || !canvas.height || canvas.width * canvas.height > 4000000) return null;
      var c = document.createElement('canvas');
      c.width = canvas.width; c.height = canvas.height;
      var x = c.getContext('2d');
      x.drawImage(canvas, 0, 0);
      var d = origGet.call(x, 0, 0, c.width, c.height);
      noise(d.data);
      x.putImageData(d, 0, 0);
      return c;
    }
    var HC = HTMLCanvasElement.prototype;
    var origToDataURL = HC.toDataURL, origToBlob = HC.toBlob;
    HC.toDataURL = function () {
      try { var c = noisyCopy(this); if (c) return origToDataURL.apply(c, arguments); } catch (e) { }
      return origToDataURL.apply(this, arguments);
    };
    HC.toBlob = function () {
      try { var c = noisyCopy(this); if (c) return origToBlob.apply(c, arguments); } catch (e) { }
      return origToBlob.apply(this, arguments);
    };
  } catch (e) { }

  // ---- WebGL: hide the GPU model ----
  [window.WebGLRenderingContext, window.WebGL2RenderingContext].forEach(function (G) {
    if (!G) return;
    var orig = G.prototype.getParameter;
    G.prototype.getParameter = function (p) {
      if (p === 37445) return 'Google Inc.';           // UNMASKED_VENDOR_WEBGL
      if (p === 37446) return 'ANGLE (Generic GPU)';   // UNMASKED_RENDERER_WEBGL
      return orig.apply(this, arguments);
    };
  });

  // ---- Audio fingerprinting: tiny noise on rendered audio data ----
  try {
    var origChan = AudioBuffer.prototype.getChannelData;
    AudioBuffer.prototype.getChannelData = function () {
      var d = origChan.apply(this, arguments);
      if (!d.__kumo) {
        try { for (var i = 0; i < d.length; i += 100) d[i] += ((rnd(i) & 1) ? 1 : -1) * 1e-7; d.__kumo = 1; } catch (e) { }
      }
      return d;
    };
    var origFreq = AnalyserNode.prototype.getFloatFrequencyData;
    AnalyserNode.prototype.getFloatFrequencyData = function (arr) {
      origFreq.apply(this, arguments);
      for (var i = 0; i < arr.length; i += 10) arr[i] += ((rnd(i) & 1) ? 0.0001 : -0.0001);
    };
  } catch (e) { }

  // ---- Block "beacon" style tracking pings ----
  try { Navigator.prototype.sendBeacon = function () { return true; }; } catch (e) { }
})();
