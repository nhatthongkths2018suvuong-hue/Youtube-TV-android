/* Script tối giản cho WebView cũ (Android 4.4). Chỉ dùng ES5, không tự chạy vòng lặp: phần native gọi định kỳ. */
(function (maxQ) {
  var W = window, D = document, root = D.documentElement;
  if (!root) return 'none';
  if (!D.getElementById('__lcss')) {
    var st = D.createElement('style');
    st.id = '__lcss';
    st.appendChild(D.createTextNode(
      'ytm-pivot-bar-renderer,.pivot-bar,ytm-app-promo-renderer,ytm-mealbar-promo-renderer,ytm-promoted-sparkles-web-renderer,' +
      'ytm-comment-section-renderer,ytm-companion-slot{display:none!important}' +
      'html.__lfs,html.__lfs body{overflow:hidden!important;background:#000!important}' +
      'html.__lfs .__lf{position:fixed!important;top:0!important;left:0!important;width:100%!important;height:100%!important;' +
      'max-width:none!important;max-height:none!important;margin:0!important;padding:0!important;background:#000!important;' +
      '-webkit-transform:none!important;transform:none!important;z-index:2147483000!important}'));
    (D.head || root).appendChild(st);
  }
  try {
    var P = W.HTMLVideoElement.prototype;
    if (!P.__l) {
      var can = P.canPlayType;
      P.__l = 1;
      P.canPlayType = function (t) { return /webm|vp8|vp9|vp09|av01|opus/i.test(t) ? '' : can.call(this, t); };
      var now = new Date().getTime();
      W.localStorage.setItem('yt-player-quality', JSON.stringify({ data: maxQ, expiration: now + 2592000000, creation: now }));
    }
  } catch (e) {}
  var watch = /\/watch/.test(location.pathname + location.hash);
  var v = D.getElementsByTagName('video')[0];
  var old = D.querySelectorAll('.__lf'), i;
  if (!watch || !v) {
    for (i = 0; i < old.length; i++) old[i].classList.remove('__lf');
    root.classList.remove('__lfs');
    if (!watch && v && !v.paused) v.pause();
    return 'page';
  }
  for (var el = v; el && el !== D.body && el !== root; el = el.parentNode) el.classList.add('__lf');
  root.classList.add('__lfs');
  if (v.muted) v.muted = false;
  try {
    var p = D.getElementById('movie_player');
    if (p && p.setPlaybackQualityRange && p.__q !== location.href) { p.__q = location.href; p.setPlaybackQualityRange(maxQ, maxQ); }
  } catch (e) {}
  return 'fs';
})
