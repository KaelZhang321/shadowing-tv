/* Bilingual (English-first / 中文) language toggle + gallery lightbox */
(function () {
  var KEY = 'pstv_lang';
  var lang = 'en';
  try { if (localStorage.getItem(KEY) === 'zh') lang = 'zh'; } catch (e) {}
  var q = (location.search.match(/[?&]lang=(en|zh)/i) || [])[1];
  if (q) lang = q.toLowerCase();

  var TITLES = {
    en: 'Parrot Shadowing TV · Shadowing English on Android TV',
    zh: '鹦鹉跟读 TV · Android TV 英语影子跟读应用'
  };
  var DESCS = {
    en: 'Parrot Shadowing TV — a native Android TV shadowing English learning app with whole-sentence clips, 764 online courses and a 7-step practice method.',
    zh: '鹦鹉跟读 TV — 原生 Android TV 英语影子跟读应用，764 门在线课程、整句级截取与七步跟读法。'
  };

  function decodeEntities(s) {
    var d = document.createElement('div');
    d.innerHTML = s;
    return d.textContent;
  }

  function apply(next) {
    lang = next;
    document.documentElement.lang = lang === 'zh' ? 'zh-CN' : 'en';
    document.title = TITLES[lang];
    var md = document.querySelector('meta[name="description"]');
    if (md) md.setAttribute('content', DESCS[lang]);

    document.querySelectorAll('[data-en][data-zh]').forEach(function (el) {
      var v = lang === 'zh' ? el.getAttribute('data-zh') : el.getAttribute('data-en');
      if (v == null) return;
      if (el.namespaceURI && el.namespaceURI.indexOf('svg') !== -1) {
        el.textContent = decodeEntities(v);
      } else if (/[<>]/.test(v)) {
        el.innerHTML = v;
      } else {
        el.textContent = decodeEntities(v);
      }
    });
    document.querySelectorAll('[data-cap-en][data-cap-zh]').forEach(function (el) {
      el.setAttribute('data-cap', lang === 'zh' ? el.getAttribute('data-cap-zh') : el.getAttribute('data-cap-en'));
    });
    var btn = document.getElementById('langBtn');
    if (btn) {
      btn.textContent = lang === 'en' ? '中文' : 'EN';
      btn.setAttribute('aria-label', lang === 'en' ? '切换到中文' : 'Switch to English');
      btn.title = lang === 'en' ? 'Switch to 中文' : 'Switch to English';
    }
    try { localStorage.setItem(KEY, lang); } catch (e) {}
  }

  document.getElementById('langBtn').addEventListener('click', function () {
    apply(lang === 'en' ? 'zh' : 'en');
  });

  // Lightbox
  var lb = document.getElementById('lb');
  var lbImg = document.getElementById('lbImg');
  var lbCap = document.getElementById('lbCap');
  document.querySelectorAll('.shot').forEach(function (fig) {
    fig.addEventListener('click', function () {
      var im = fig.querySelector('img');
      lbImg.src = im.getAttribute('src');
      lbImg.alt = im.alt;
      lbCap.textContent = (im.getAttribute('data-cap') || im.alt) + '  ·  ' + (lang === 'zh' ? '点击任意处关闭' : 'click anywhere to close');
      lb.classList.add('on');
    });
  });
  lb.addEventListener('click', function () { lb.classList.remove('on'); });
  document.addEventListener('keydown', function (e) { if (e.key === 'Escape') lb.classList.remove('on'); });

  apply(lang);
})();
