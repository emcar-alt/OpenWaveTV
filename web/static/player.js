'use strict';
const Player = (() => {
  const root = document.querySelector('#player');
  let video, ui, info, item, hls, wake;
  let token = 0, offset = 0, duration = 0, cues = [], captionDelay = 0, captionChoice = null;
  let segments = {}, episodes = {}, stalls = 0, wanted = 0, lastSave = 0, scrubbing = false;
  let hideTimer, beatTimer, countdown, rate = 1;
  const nativeHls = () => /Apple/.test(navigator.vendor) && document.createElement('video').canPlayType('application/vnd.apple.mpegurl') !== '';
  const hevcOk = () => nativeHls() || !!(window.MediaSource && MediaSource.isTypeSupported('video/mp4; codecs="hvc1.1.6.L93.B0"'));
  const closed = () => root.hidden;
  const position = () => offset + (video ? video.currentTime || 0 : 0);

  function build() {
    video = el('video', {playsInline: true, autoplay: true});
    ui = {
      title: el('h2'), subtitle: el('div', {className: 'sub'}), status: el('div', {className: 'status', hidden: true}),
      caption: el('div', {className: 'caption'}), float: el('div', {className: 'float'}),
      now: el('span'), total: el('span'), bar: el('input', {type: 'range', min: 0, max: 1000, step: 1, value: 0, 'aria-label': 'Seek'}),
      play: el('button', {className: 'primary', textContent: 'Pause', onclick: toggle}),
      back: el('button', {textContent: '−10', onclick: () => seek(position() - 10)}),
      forward: el('button', {textContent: '+10', onclick: () => seek(position() + 10)}),
      start: el('button', {textContent: 'Start over', onclick: () => seek(0)}),
      captions: el('button', {textContent: 'Captions', onclick: captionPanel}),
      audio: el('button', {textContent: 'Audio', onclick: audioPanel}),
      speed: el('button', {textContent: 'Speed', onclick: speedPanel}),
      next: el('button', {textContent: 'Next episode', onclick: () => playNext()}),
      reload: el('button', {textContent: 'Go to live', onclick: () => start(0)}),
      drawer: el('div', {className: 'drawer', hidden: true})
    };
    ui.seek = el('div', {className: 'seek'}, ui.now, ui.bar, ui.total);
    const osd = el('div', {className: 'osd'},
      el('div', {className: 'top'}, el('button', {textContent: '‹ Back', onclick: close}), el('div', {}, ui.title, ui.subtitle)),
      el('div', {className: 'bottom'}, ui.seek, el('div', {className: 'controls'}, ui.play, ui.back, ui.forward, ui.start, ui.reload, ui.next,
        el('div', {className: 'grow'}), ui.captions, ui.audio, ui.speed, el('button', {textContent: 'Stream info', onclick: statsPanel}),
        el('button', {textContent: 'Picture in picture', hidden: !(document.pictureInPictureEnabled), onclick: attempt(() => video.requestPictureInPicture())}),
        el('button', {textContent: 'Full screen', onclick: fullscreen}))));
    root.replaceChildren(video, ui.caption, osd, ui.status, ui.float, ui.drawer);
    root.onpointermove = show;
    root.onpointerdown = e => {
      if (e.target === video || e.target.classList.contains('osd')) {
        if (!ui.drawer.hidden) ui.drawer.hidden = true;
        else if (root.classList.contains('quiet')) show();
        else if (!video.paused) root.classList.add('quiet');
      } else show();
    };
    ui.bar.oninput = () => { scrubbing = true; ui.now.textContent = clock(ui.bar.value / 1000 * duration); show(); };
    ui.bar.onchange = () => { scrubbing = false; seek(ui.bar.value / 1000 * duration); };
    video.onplaying = () => { ui.status.hidden = true; ui.play.textContent = 'Pause'; show(); keepAwake(); };
    video.onpause = () => { ui.play.textContent = 'Play'; save(); show(); };
    video.onwaiting = () => { if (video.currentTime > 1) stalls++; message('Buffering…'); };
    video.oncanplay = () => { if (!video.paused) ui.status.hidden = true; };
    video.ontimeupdate = tick;
    video.onended = () => { save(); if (item.kind === 'episode') offerNext(true); };
  }

  function message(text, ...buttons) {
    ui.status.replaceChildren(el('div', {textContent: text}), ...buttons);
    ui.status.hidden = false;
  }
  function show() {
    root.classList.remove('quiet'); clearTimeout(hideTimer);
    hideTimer = setTimeout(() => { if (video && !video.paused && ui.drawer.hidden && !scrubbing) root.classList.add('quiet'); }, 3500);
  }

  async function open(next) {
    if (!video || closed()) build();
    else { save(); }
    item = next; cues = []; captionChoice = null; captionDelay = 0; segments = {}; stalls = 0; episodes = {};
    clearInterval(countdown); ui.float.replaceChildren(); ui.drawer.hidden = true; ui.caption.replaceChildren();
    root.hidden = false; document.body.style.overflow = 'hidden';
    ui.title.textContent = item.name; ui.subtitle.textContent = item.kind === 'episode' ? item.group : '';
    const saved = item.kind !== 'live' && !item.watched && item.position > 15 ? item.position : 0;
    if (saved) {
      teardown();
      message('Resume where you left off?',
        el('button', {className: 'primary', textContent: 'Resume at ' + clock(saved), onclick: () => start(saved)}),
        el('button', {textContent: 'Start over', onclick: () => start(0)}));
    } else start(0);
    show();
  }

  function teardown() {
    clearInterval(beatTimer);
    if (hls) { hls.destroy(); hls = null; }
    if (video) { video.removeAttribute('src'); video.load(); }
    info = null; offset = 0;
  }

  async function start(from, audio = 0) {
    const mine = ++token;
    teardown(); wanted = from; offset = from;
    const live = item.kind === 'live';
    message(live ? 'Tuning in and building a buffer…' : 'Preparing your video…');
    let data;
    try {
      data = await api('/api/play', {key: item.key, start: from, audio, hevc: hevcOk(), hold: Number(localStorage.getItem('hold') || 16)});
    } catch (e) {
      if (mine === token && !closed()) message(e.message, el('button', {textContent: 'Try again', onclick: () => start(from, audio)}));
      return;
    }
    if (mine !== token || closed()) { api('/api/stop', {sid: data.sid}).catch(() => {}); return; }
    info = data; info.track = audio; offset = data.offset; duration = data.duration;
    item = {...data.item, position: item.position};
    ui.title.textContent = item.name;
    ui.subtitle.textContent = data.local ? 'Playing the downloaded copy' : item.kind === 'live' ? (item.guide ? item.guide[0].title : 'Live') : item.group;
    ui.seek.hidden = ui.back.hidden = ui.forward.hidden = ui.start.hidden = data.live;
    ui.speed.hidden = data.live; video.defaultPlaybackRate = data.live ? 1 : rate;
    ui.captions.hidden = data.live; ui.reload.hidden = !data.live;
    ui.audio.hidden = data.audio.length < 2; ui.next.hidden = item.kind !== 'episode';
    ui.total.textContent = clock(duration);

    // A copied stream starts on the keyframe at or before the requested time.
    const into = data.mode === 'direct' ? from : Math.max(0, from - data.offset);
    const jump = () => { if (!data.live && into > 0.5) video.currentTime = into; };
    if (data.mode === 'direct' || nativeHls()) {
      video.src = data.url;
      video.addEventListener('loadedmetadata', jump, {once: true});
      video.onerror = () => { if (info === data && video.getAttribute('src')) message('This browser couldn’t play the video.', el('button', {textContent: 'Try again', onclick: () => start(position(), audio)})); };
    } else if (window.Hls && Hls.isSupported()) {
      hls = new Hls(data.live
        ? {liveSyncDuration: data.hold, liveMaxLatencyDuration: 150, maxLiveSyncPlaybackRate: 1, maxBufferLength: 60, backBufferLength: 30}
        : {startPosition: into, maxBufferLength: 90, backBufferLength: 60});
      let repairs = 0;
      hls.on(Hls.Events.ERROR, (_, error) => {
        if (!error.fatal || info !== data) return;
        if (repairs++ < 5 && error.type === Hls.ErrorTypes.MEDIA_ERROR) hls.recoverMediaError();
        else if (repairs < 5 && error.type === Hls.ErrorTypes.NETWORK_ERROR) setTimeout(() => hls && hls.startLoad(), 1500);
        else message('Playback stopped.', el('button', {textContent: 'Try again', onclick: () => start(data.live ? 0 : position(), audio)}));
      });
      hls.loadSource(data.url); hls.attachMedia(video);
    } else { message('This browser can’t play the stream.'); return; }
    video.play().catch(e => { if (e.name === 'NotAllowedError') message('Ready', el('button', {className: 'primary', textContent: '▶ Play', onclick: () => video.play()})); });
    beatTimer = setInterval(beat, 15000);
    if (!data.live) loadExtras(mine);
  }

  async function beat() {
    const current = info; if (!current) return;
    try {
      const stats = await api('/api/session?sid=' + current.sid);
      if (info === current && stats.error) message(stats.error, el('button', {textContent: 'Reconnect', onclick: () => start(current.live ? 0 : position(), current.track)}));
    } catch (e) {
      if (info !== current || e.status !== 410) return;
      const at = position(); video.pause(); clearInterval(beatTimer); info = null;
      message(e.message, el('button', {textContent: 'Resume here', onclick: () => start(current.live ? 0 : at, current.track)}));
    }
  }

  async function loadExtras(mine) {
    const key = encodeURIComponent(item.key);
    if (!episodes.asked) {
      episodes.asked = true;
      api('/api/intro?key=' + key).then(s => { if (mine === token) segments = s; }).catch(() => {});
      if (item.kind === 'episode') api('/api/next?key=' + key).then(r => { if (mine === token) { episodes.next = r.item; ui.next.hidden = !r.item; } }).catch(() => {});
      try {
        const saved = JSON.parse((await api('/api/pref?name=' + encodeURIComponent('cc:' + item.key))).value || 'null');
        if (saved && mine === token) { captionDelay = saved.delay || 0; if (saved.lang) await choose(saved.lang, saved.index, true); }
      } catch (e) { }
    }
  }

  function seek(to) {
    if (!info || info.live) return;
    to = Math.max(0, duration ? Math.min(to, duration - 3) : to);
    const within = to - offset;
    const end = video.seekable.length ? video.seekable.end(video.seekable.length - 1) : 0;
    if (info.mode === 'direct' || (within >= 0 && within <= end - 1)) video.currentTime = within;
    else { ui.now.textContent = clock(to); start(to, info.track); }  // not prepared yet: restart from there
    show();
  }
  function toggle() { if (video.paused) video.play(); else video.pause(); }

  function save() {
    if (!info || info.live || !duration || !video || video.currentTime < 0.5) return;
    const body = {key: item.key, position: position(), duration};
    lastSave = Date.now();
    api('/api/progress', body).catch(() => {});
  }

  function tick() {
    if (!info) return;
    const now = position();
    if (!info.live) {
      if (!scrubbing) { ui.now.textContent = clock(now); ui.bar.value = duration ? now / duration * 1000 : 0; }
      if (!video.paused && Date.now() - lastSave > 10000) save();
      const at = now - captionDelay;
      const text = cues.filter(c => at >= c[0] && at < c[1]).map(c => c[2]).join('\n');
      if (ui.caption.textContent !== text) ui.caption.replaceChildren(...(text ? [el('span', {textContent: text})] : []));
      let skip = null;
      for (const [name, label] of [['recap', 'Skip recap'], ['intro', 'Skip intro']])
        if (segments[name] && now >= segments[name][0] && now < segments[name][1] - 2) skip = {name, label, to: segments[name][1]};
      if (episodes.next && !episodes.offered && segments.credits && now >= segments.credits) offerNext(false);
      if (!episodes.offering) {
        if (ui.float.dataset.skip !== (skip ? skip.name : '')) {
          ui.float.dataset.skip = skip ? skip.name : '';
          ui.float.replaceChildren(...(skip ? [el('button', {className: 'primary', textContent: skip.label, onclick: () => seek(skip.to)})] : []));
        }
      }
    }
  }

  function offerNext(ended) {
    if (!episodes.next || (episodes.offered && !ended) || episodes.offering) return;
    episodes.offered = episodes.offering = true;
    let left = 10;
    const go = el('button', {className: 'primary', onclick: playNext});
    const stop = el('button', {textContent: 'Not now', onclick: () => { clearInterval(countdown); episodes.offering = false; ui.float.replaceChildren(); }});
    const label = () => go.textContent = ended ? `Next episode in ${left}` : 'Next episode';
    label(); ui.float.replaceChildren(go, stop);
    if (ended) countdown = setInterval(() => { left--; label(); if (left <= 0) playNext(); }, 1000);
  }
  function playNext() {
    clearInterval(countdown);
    const next = episodes.next; if (!next) return;
    if (info && duration && position() > duration * 0.85) api('/api/watched', {keys: [item.key], watched: true}).catch(() => {});
    info = null;
    open({...next, position: 0});
  }

  function drawer(title, ...content) {
    ui.drawer.replaceChildren(el('h2', {textContent: title}), el('button', {textContent: 'Close', onclick: () => ui.drawer.hidden = true}), ...content.flat().filter(Boolean));
    ui.drawer.hidden = false; show();
  }
  const rememberCaptions = () => api('/api/pref', {name: 'cc:' + item.key, value: JSON.stringify({delay: captionDelay, ...(captionChoice || {})})}).catch(() => {});
  async function choose(lang, index, quiet) {
    const mine = token;
    const data = await api('/api/subtitle?' + new URLSearchParams({key: item.key, lang, index}));
    if (mine !== token) return;
    cues = data.cues; captionChoice = {lang, index};
    if (!quiet) { rememberCaptions(); toast('Captions on'); }
  }
  function captionPanel() {
    const languages = [['en', 'English'], ['es', 'Spanish'], ['fr', 'French'], ['de', 'German'], ['it', 'Italian'], ['pt', 'Portuguese'], ['nl', 'Dutch'], ['ar', 'Arabic'], ['hi', 'Hindi'], ['pl', 'Polish'], ['sv', 'Swedish'], ['tr', 'Turkish'], ['el', 'Greek'], ['zh', 'Chinese'], ['ja', 'Japanese'], ['ko', 'Korean']];
    const language = el('select', {}, languages.map(([v, t]) => el('option', {value: v, textContent: t})));
    language.value = localStorage.getItem('language') || 'en';
    const results = el('div', {className: 'list'});
    const find = attempt(async () => {
      localStorage.setItem('language', language.value);
      results.replaceChildren(el('p', {className: 'dim', textContent: 'Searching…'}));
      try {
        const data = await api('/api/subtitles?' + new URLSearchParams({key: item.key, lang: language.value}));
        results.replaceChildren(...(data.results.length ? data.results.map(r => el('button', {textContent: r.release, onclick: attempt(() => choose(language.value, r.index))}))
          : [el('p', {className: 'dim', textContent: 'No subtitles found for this title.'})]));
      } catch (e) { results.replaceChildren(el('p', {className: 'error', textContent: e.message})); }
    });
    const delayText = el('div'), label = () => delayText.textContent = `Delay: ${captionDelay >= 0 ? '+' : ''}${captionDelay.toFixed(1)} s (positive shows captions later)`;
    const nudge = d => el('button', {textContent: (d > 0 ? '+' : '−') + Math.abs(d) + ' s', onclick: () => { captionDelay = Math.round((captionDelay + d) * 10) / 10; label(); rememberCaptions(); }});
    label();
    drawer('Captions',
      el('button', {textContent: 'Off', onclick: () => { cues = []; captionChoice = null; ui.caption.replaceChildren(); rememberCaptions(); }}),
      language, el('button', {className: 'primary', textContent: 'Find subtitles…', onclick: find}), delayText,
      el('div', {className: 'actions'}, nudge(-1), nudge(-0.1), nudge(0.1), nudge(1)),
      el('button', {textContent: 'Auto-sync to the audio', onclick: attempt(async () => {
        if (!captionChoice) return toast('Choose a subtitle first');
        toast('Listening to the audio… this can take a minute');
        const r = await api('/api/align', {sid: info.sid, ...captionChoice});
        if (!r.confident) return toast(r.problem);
        captionDelay = Math.round(r.delay * 10) / 10; label(); rememberCaptions(); toast('Captions synced');
      })}), results);
  }
  function audioPanel() {
    drawer('Audio track', info.audio.map((a, i) => el('button', {textContent: a.label, className: i === info.track ? 'on' : '',
      onclick: () => { ui.drawer.hidden = true; start(info.live ? 0 : position(), i); }})));
  }
  function speedPanel() {
    drawer('Speed', [0.5, 0.75, 1, 1.25, 1.5, 2].map(s => el('button', {textContent: s === 1 ? 'Normal' : s + '×', className: s === rate ? 'on' : '',
      onclick: () => { rate = video.defaultPlaybackRate = video.playbackRate = s; ui.drawer.hidden = true; }})));
  }
  function statsPanel() {
    const box = el('div', {className: 'stats'});
    const load = attempt(async () => {
      if (!info) return;
      const s = await api('/api/session?sid=' + info.sid);
      const b = video.buffered, ahead = b.length ? Math.max(0, b.end(b.length - 1) - video.currentTime) : 0;
      const quality = video.getVideoPlaybackQuality ? video.getVideoPlaybackQuality() : {};
      box.textContent = [
        s.video ? `Video: ${s.video.codec.toUpperCase()} ${s.video.width}×${s.video.height}` : 'No video',
        'Audio: ' + (s.audio.map(a => a.label).join(', ') || 'none'),
        info.live ? `Provider speed: ${(s.rate / 1e6).toFixed(1)} Mbps` : `Prepared on server: ${clock(offset + s.produced)}`,
        info.live ? `Provider reconnects: ${s.reconnects}` : '',
        `Buffered on this device: ${ahead.toFixed(1)} s`, `Stalls: ${stalls}`, `Dropped frames: ${quality.droppedVideoFrames ?? '–'}`,
        info.local ? 'Source: downloaded copy' : 'Source: provider'].filter(Boolean).join('\n');
    });
    drawer('Stream info', box, el('button', {textContent: 'Refresh', onclick: load})); load();
  }

  function fullscreen() {
    if (document.fullscreenElement || document.webkitFullscreenElement) (document.exitFullscreen || document.webkitExitFullscreen).call(document);
    else if (root.requestFullscreen) root.requestFullscreen().catch(() => {});
    else if (root.webkitRequestFullscreen) root.webkitRequestFullscreen();
    else if (video.webkitEnterFullscreen) video.webkitEnterFullscreen();
  }
  async function keepAwake() { try { if (!wake && navigator.wakeLock) { wake = await navigator.wakeLock.request('screen'); wake.addEventListener('release', () => wake = null); } } catch (e) { } }

  function close() {
    if (closed()) return;
    save(); token++;
    const sid = info && info.sid;
    clearInterval(countdown); teardown();
    if (sid) api('/api/stop', {sid}).catch(() => {});
    if (document.fullscreenElement) document.exitFullscreen();
    if (wake) wake.release();
    root.hidden = true; root.replaceChildren(); video = null; document.body.style.overflow = '';
    setTimeout(() => { if (typeof render === 'function') render(); }, 300);
  }

  document.addEventListener('keydown', e => {
    if (!$('#sheet').hidden && e.key === 'Escape') return closeSheet();
    if (closed() || /INPUT|SELECT/.test(e.target.tagName) && e.key !== 'Escape') return;
    if (e.key === 'Escape') { if (!ui.drawer.hidden) ui.drawer.hidden = true; else close(); }
    else if (e.key === ' ' || e.key === 'k') { e.preventDefault(); toggle(); }
    else if (e.key === 'ArrowLeft') seek(position() - 10);
    else if (e.key === 'ArrowRight') seek(position() + 10);
    else if (e.key === 'f') fullscreen();
    show();
  });
  window.addEventListener('pagehide', () => {
    if (!info) return;
    const send = (path, body) => fetch(path, {method: 'POST', keepalive: true, headers: {'Content-Type': 'application/json', 'X-OpenWave': '1'}, body: JSON.stringify(body)});
    if (!info.live && duration) send('/api/progress', {key: item.key, position: position(), duration});
  });
  return {open, close, closed};
})();
window.Player = Player;
