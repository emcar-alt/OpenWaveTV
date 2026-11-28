'use strict';
// Every playlist-supplied string goes in through textContent, never as HTML.
const $ = s => document.querySelector(s);
function el(tag, props, ...kids) {
  const node = document.createElement(tag);
  for (const [k, v] of Object.entries(props || {})) {
    if (v == null || v === false) continue;
    if (k.startsWith('on')) node.addEventListener(k.slice(2), v);
    else if (k in node) node[k] = v;
    else node.setAttribute(k, v);
  }
  node.append(...kids.flat().filter(k => k != null && k !== false));
  return node;
}
async function api(path, body) {
  const options = body === undefined ? {} : {
    method: 'POST', headers: {'Content-Type': 'application/json', 'X-OpenWave': '1'}, body: JSON.stringify(body)};
  let response;
  try { response = await fetch(path, options); }
  catch (e) { throw new Error('Can’t reach the OpenWave server'); }
  const data = await response.json().catch(() => ({}));
  if (!response.ok) {
    if (response.status === 401) showLogin(false);
    const error = new Error(data.error || 'Request failed'); error.status = response.status; throw error;
  }
  return data;
}
let toastTimer;
function toast(text) {
  const t = $('#toast'); t.textContent = text; t.hidden = false;
  clearTimeout(toastTimer); toastTimer = setTimeout(() => t.hidden = true, 3500);
}
const attempt = work => async (...args) => { try { return await work(...args); } catch (e) { toast(e.message); } };
function clock(seconds) {
  const s = Math.max(0, Math.floor(seconds || 0)), h = Math.floor(s / 3600), m = Math.floor(s / 60) % 60;
  return (h ? h + ':' + String(m).padStart(2, '0') : m) + ':' + String(s % 60).padStart(2, '0');
}
const timeOfDay = t => new Date(t * 1000).toLocaleTimeString([], {hour: 'numeric', minute: '2-digit'});
const size = n => n > 1e9 ? (n / 1e9).toFixed(1) + ' GB' : Math.round(n / 1e6) + ' MB';
const fraction = i => i.watched ? 1 : i.duration ? Math.min(1, i.position / i.duration) : 0;

function sheet(title, ...content) {
  const box = el('div', {role: 'dialog', 'aria-label': title}, el('h2', {textContent: title}), ...content,
    el('button', {textContent: 'Close', onclick: closeSheet}));
  const s = $('#sheet'); s.replaceChildren(box); s.hidden = false;
  box.querySelector('button').focus();
}
function closeSheet() { $('#sheet').hidden = true; }
$('#sheet').addEventListener('click', e => { if (e.target.id === 'sheet') closeSheet(); });

// Tap or Enter activates; touch-and-hold, right-click or the ⋯ button opens options.
function holdable(node, activate, options) {
  let timer, held = false, x = 0, y = 0;
  const cancel = () => clearTimeout(timer);
  node.tabIndex = 0;
  node.addEventListener('pointerdown', e => {
    held = false; x = e.clientX; y = e.clientY;
    timer = setTimeout(() => { held = true; options(); }, 550);
  });
  node.addEventListener('pointermove', e => { if (Math.hypot(e.clientX - x, e.clientY - y) > 10) cancel(); });
  for (const n of ['pointerup', 'pointercancel', 'pointerleave']) node.addEventListener(n, cancel);
  node.addEventListener('contextmenu', e => { e.preventDefault(); cancel(); if (!held) { held = true; options(); } });
  node.addEventListener('click', e => { if (held) { held = false; return; } if (!e.target.closest('button')) activate(); });
  node.addEventListener('keydown', e => { if (e.key === 'Enter' && e.target === node) activate(); });
}

function open(item) {
  if (item.kind === 'series') location.hash = '#series/' + encodeURIComponent(item.key);
  else Player.open(item);
}
function itemOptions(item) {
  const act = (label, work) => el('button', {textContent: label, onclick: attempt(async () => { closeSheet(); await work(); })});
  const buttons = [act(item.kind === 'series' ? 'Open episodes' : 'Play', () => open(item))];
  if (item.kind !== 'episode') buttons.push(act(item.fav ? 'Remove from favorites' : 'Add to favorites', async () => {
    await api('/api/favorite', {key: item.key, on: !item.fav}); item.fav = !item.fav;
    toast(item.fav ? 'Added to favorites' : 'Removed from favorites'); render();
  }));
  if (item.kind === 'movie' || item.kind === 'episode') {
    if (item.download !== 'done') buttons.push(act('Download to the server', async () => {
      await api('/api/download', {key: item.key, action: 'add'}); item.download = 'queued';
      toast('Added to Downloads'); render();
    }));
    else buttons.push(el('button', {textContent: 'Save file to this device', onclick: () => saveFile(item)}));
    buttons.push(act(item.watched ? 'Mark as not watched' : 'Mark as watched', async () => {
      await api('/api/watched', {keys: [item.key], watched: !item.watched}); render();
    }));
  }
  sheet(item.name, ...buttons);
}
function saveFile(item) {
  closeSheet();
  const a = el('a', {href: '/api/download-file?key=' + encodeURIComponent(item.key), download: ''});
  document.body.append(a); a.click(); a.remove();
}

function art(item) {
  const box = el('div', {className: 'art'}, el('span', {textContent: item.name}));
  if (item.logo) box.append(el('img', {src: '/img?key=' + encodeURIComponent(item.key), alt: '', loading: 'lazy',
    decoding: 'async', onerror: e => e.target.remove()}));
  const f = fraction(item);
  if (f > 0) box.append(el('div', {className: 'bar'}, Object.assign(el('i'), {style: 'width:' + f * 100 + '%'})));
  const badge = item.download === 'done' ? 'Downloaded' : item.watched ? '✓' : item.fav ? '★' : '';
  if (badge) box.append(el('div', {className: 'badge', textContent: badge}));
  return box;
}
function card(item) {
  const now = item.guide && item.guide[0].start * 1000 <= Date.now() ? item.guide[0].title : '';
  const node = el('div', {className: 'card' + (item.kind === 'live' ? ' wide' : ''), role: 'button'},
    art(item), el('button', {className: 'more', textContent: '⋯', 'aria-label': 'Options', onclick: () => itemOptions(item)}),
    el('div', {className: 'name', textContent: item.name}),
    el('div', {className: 'sub', textContent: now || (item.kind === 'episode' ? item.group : item.group)}));
  holdable(node, () => open(item), () => itemOptions(item));
  return node;
}

// ---------- pages ----------
const TABS = [['home', 'Home'], ['live', 'Live TV'], ['movie', 'Movies'], ['series', 'Series'], ['sports', 'Sports'],
  ['search', 'Search'], ['favorites', 'Favorites'], ['downloads', 'Downloads'], ['settings', 'Settings']];
let renderCount = 0, pageTimer, signedIn = false;
const remembered = {group: {}, query: '', league: 'NFL'};

const phone = matchMedia('(max-width: 700px), (max-height: 500px) and (pointer: coarse)');
const PHONE_TABS = {home: '⌂', live: '◉', movie: '▶', series: '▤', search: '⌕'};
function nav(current) {
  const bar = $('#nav'); bar.hidden = false;
  const button = (id, label) => el('button', {className: current === id ? 'on' : '', onclick: () => location.hash = '#' + id}, label);
  if (!phone.matches) {
    bar.replaceChildren(el('b', {textContent: 'OpenWave'}), ...TABS.map(([id, label]) => button(id, label)));
    return;
  }
  const rest = TABS.filter(([id]) => !PHONE_TABS[id]);
  const tab = (icon, label) => [el('i', {textContent: icon, 'aria-hidden': 'true'}), el('span', {textContent: label})];
  bar.replaceChildren(...TABS.filter(([id]) => PHONE_TABS[id]).map(([id, label]) => button(id, tab(PHONE_TABS[id], label.replace(' TV', '')))),
    el('button', {className: rest.some(([id]) => id === current) ? 'on' : '', onclick: () => sheet('More', ...rest.map(([id, label]) =>
      el('button', {textContent: label, onclick: () => { closeSheet(); location.hash = '#' + id; }})))}, tab('⋯', 'More')));
}
phone.addEventListener('change', () => render());
async function render() {
  if (!signedIn) return;
  const run = ++renderCount;
  clearTimeout(pageTimer);
  const [page, argument] = location.hash.slice(1).split('/');
  const name = page || 'home';
  nav(name === 'series' && argument ? 'series' : name);
  const view = el('div');
  const fresh = () => run === renderCount;
  const same = $('#main').dataset.page === location.hash, scroll = window.scrollY;
  if (!same) $('#main').replaceChildren(el('p', {className: 'dim', textContent: 'Loading…'}));
  try {
    if (name === 'series' && argument) await seriesPage(view, decodeURIComponent(argument));
    else await ({home: homePage, live: browsePage, movie: browsePage, series: browsePage, sports: sportsPage,
      search: searchPage, favorites: favoritesPage, downloads: downloadsPage, settings: settingsPage}[name] || homePage)(view, name, fresh);
  } catch (e) { view.append(el('p', {className: 'error', textContent: e.message}), el('button', {textContent: 'Try again', onclick: render})); }
  if (!fresh()) return;
  $('#main').replaceChildren(view); $('#main').dataset.page = location.hash;
  window.scrollTo(0, same ? scroll : 0);
}
window.addEventListener('hashchange', () => { closeSheet(); render(); });

function shelf(view, title, items) {
  if (items.length) view.append(el('h2', {textContent: title}), el('div', {className: 'row'}, items.map(card)));
}
async function homePage(view) {
  const [data, lists] = await Promise.all([api('/api/home'), api('/api/playlists')]);
  if (!lists.playlists.length) { location.hash = '#settings'; return; }
  shelf(view, 'Continue watching', data.continue);
  shelf(view, 'Recently played', data.recent);
  shelf(view, 'Favorites', data.favorites);
  shelf(view, 'Movies', data.movies);
  shelf(view, 'Series', data.series);
}

function pagedGrid(base, wide) {
  const grid = el('div', {className: 'grid' + (wide ? ' wide' : '')});
  const more = el('button', {textContent: 'Show more'});
  let offset = 0, busy = false;
  const load = attempt(async () => {
    if (busy) return; busy = true; more.disabled = true;
    try {
      const data = await api('/api/items?' + new URLSearchParams({...base, offset}));
      grid.append(...data.items.map(card)); offset += data.items.length;
      more.hidden = !data.more;
      if (!offset) grid.replaceWith(el('p', {className: 'dim', textContent: 'Nothing found.'}));
    } finally { busy = false; more.disabled = false; }
  });
  more.onclick = load;
  new IntersectionObserver(entries => { if (entries[0].isIntersecting && !more.hidden && offset) load(); }, {rootMargin: '600px'}).observe(more);
  const first = load();
  return {node: el('div', {}, grid, more), first};
}

async function browsePage(view, kind) {
  const {groups} = await api('/api/groups?kind=' + kind);
  if (!groups.length) { view.append(el('p', {className: 'dim', textContent: 'Your playlist has nothing here.'})); return; }
  let chosen = groups.some(g => g.name === remembered.group[kind]) ? remembered.group[kind] : groups[0].name;
  const content = el('div'), side = el('div', {className: 'side categories'});
  // Providers have hundreds of categories, so phones get a picker instead of a long strip.
  const picker = el('select', {className: 'picker', 'aria-label': 'Category', onchange: () => { chosen = picker.value; show(); window.scrollTo(0, 0); }},
    groups.map(g => el('option', {value: g.name, textContent: `${g.name} (${g.count})`})));
  const show = () => {
    remembered.group[kind] = chosen;
    for (const b of side.children) b.classList.toggle('on', b.dataset.group === chosen);
    picker.value = chosen;
    const grid = pagedGrid({kind, group: chosen}, kind === 'live');
    content.replaceChildren(el('h2', {textContent: chosen}), grid.node);
    return grid.first;
  };
  side.append(...groups.map(g => el('button', {textContent: g.name, 'data-group': g.name,
    onclick: () => { chosen = g.name; show(); window.scrollTo(0, 0); }})));
  view.append(picker, el('div', {className: 'split'}, side, content));
  await show();
}

async function searchPage(view) {
  const box = el('input', {type: 'search', placeholder: 'Search channels, movies and series', value: remembered.query, enterKeyHint: 'search'});
  const results = el('div');
  let timer;
  const run = () => {
    remembered.query = box.value.trim();
    results.replaceChildren(...(remembered.query.length < 2 ? [] : [['live', 'Channels'], ['movie', 'Movies'], ['series', 'Series']].map(([kind, title]) => {
      const section = el('div', {}, el('h2', {textContent: title}));
      section.append(pagedGrid({kind, q: remembered.query}, kind === 'live').node);
      return section;
    })));
  };
  box.oninput = () => { clearTimeout(timer); timer = setTimeout(run, 400); };
  box.onkeydown = e => { if (e.key === 'Enter') { clearTimeout(timer); run(); box.blur(); } };
  view.append(el('h1', {textContent: 'Search'}), box, results);
  if (remembered.query) run();
}

async function favoritesPage(view) {
  const {items} = await api('/api/favorites');
  view.append(el('h1', {textContent: 'Favorites'}));
  for (const [kind, title] of [['live', 'Channels'], ['movie', 'Movies'], ['series', 'Series']]) {
    const mine = items.filter(i => i.kind === kind);
    if (mine.length) view.append(el('h2', {textContent: title}), el('div', {className: 'grid' + (kind === 'live' ? ' wide' : '')}, mine.map(card)));
  }
  if (!items.length) view.append(el('p', {className: 'dim', textContent: 'Touch and hold anything to add it here.'}));
}

function episodeTitle(episode) { return episode.name.replace(/^S\d+ E\d+ · /, '').replace(episode.group, '').replace(/^[\s\-–:|]*(S\d+\s*E\d+)?[\s\-–:|]*/i, '') || 'Episode ' + episode.episode; }
async function seriesPage(view, key) {
  const data = await api('/api/series?key=' + encodeURIComponent(key));
  const all = data.episodes, unwatched = e => !e.watched;
  let next = null;
  const last = all.findIndex(e => e.key === data.last);
  if (last >= 0) next = !all[last].watched ? all[last] : all.slice(last + 1).find(unwatched);
  const resume = next || all.find(unwatched) || all[0];
  const play = episode => Player.open(episode);
  const label = !resume ? '' : (resume.position > 0 && !resume.watched ? 'Continue' : all.every(e => e.watched) ? 'Watch again' : last >= 0 ? 'Next up' : 'Play') + ` S${resume.season} E${resume.episode}`;
  view.append(el('div', {className: 'hero'}, art(data.series), el('div', {},
    el('h1', {textContent: data.series.name}), el('p', {className: 'dim', textContent: data.plot}),
    el('div', {className: 'actions'},
      resume && el('button', {className: 'primary', textContent: '▶ ' + label, onclick: () => play(resume)}),
      el('button', {textContent: data.series.fav ? '★ Favorite' : '☆ Favorite', onclick: attempt(async () => { await api('/api/favorite', {key, on: !data.series.fav}); render(); })})))));
  const seasons = [...new Set(all.map(e => e.season))];
  if (!seasons.length) { view.append(el('p', {className: 'dim', textContent: 'The provider lists no episodes.'})); return; }
  let season = seasons.includes(remembered.group[key]) ? remembered.group[key] : resume.season;
  const side = el('div', {className: 'side'}), list = el('div', {className: 'list'});
  const mark = (keys, watched) => attempt(async () => { closeSheet(); await api('/api/watched', {keys, watched}); render(); });
  const options = e => {
    const upTo = all.slice(0, all.indexOf(e) + 1).map(x => x.key);
    const inSeason = all.filter(x => x.season === e.season);
    sheet(`S${e.season} E${e.episode} · ${episodeTitle(e)}`,
      el('button', {textContent: 'Play', onclick: () => { closeSheet(); play(e); }}),
      el('button', {textContent: e.download === 'done' ? 'Save file to this device' : 'Download to the server', onclick: e.download === 'done' ? () => saveFile(e) : attempt(async () => { closeSheet(); await api('/api/download', {key: e.key, action: 'add'}); toast('Added to Downloads'); render(); })}),
      el('button', {textContent: 'Download this whole season', onclick: attempt(async () => { closeSheet(); for (const x of inSeason) if (x.download !== 'done') await api('/api/download', {key: x.key, action: 'add'}); toast('Season added to Downloads'); render(); })}),
      el('button', {textContent: e.watched ? 'Mark as not watched' : 'Mark as watched', onclick: mark([e.key], !e.watched)}),
      el('button', {textContent: 'Mark this and all earlier as watched', onclick: mark(upTo, true)}),
      el('button', {textContent: 'Reset this season', onclick: mark(inSeason.map(x => x.key), false)}));
  };
  const show = () => {
    remembered.group[key] = season;
    for (const b of side.children) b.classList.toggle('on', Number(b.dataset.season) === season);
    list.replaceChildren(...all.filter(e => e.season === season).map(e => {
      const f = fraction(e);
      const status = e.watched ? 'Watched' : e.position > 0 ? clock(e.duration - e.position) + ' left' : '';
      const row = el('div', {className: 'item', role: 'button'}, el('div', {className: 'num', textContent: e.watched ? '✓' : e.episode}),
        el('div', {className: 'grow'}, el('div', {textContent: episodeTitle(e)}),
          el('div', {className: 'sub', textContent: [status, e.download === 'done' ? 'Downloaded' : e.download ? 'In download queue' : ''].filter(Boolean).join(' · ')}),
          f > 0 && !e.watched && el('div', {className: 'progress'}, el('i', {style: 'width:' + f * 100 + '%'}))),
        el('button', {textContent: '⋯', 'aria-label': 'Options', onclick: () => options(e)}));
      holdable(row, () => play(e), () => options(e));
      return row;
    }));
  };
  side.append(...seasons.map(s => {
    const mine = all.filter(e => e.season === s), done = mine.filter(e => e.watched).length;
    return el('button', {'data-season': s, textContent: (s ? 'Season ' + s : 'Specials') + (done === mine.length ? ' ✓' : `  ${done}/${mine.length}`), onclick: () => { season = s; show(); }});
  }));
  view.append(el('div', {className: 'split'}, side, list));
  show();
}

async function sportsPage(view, name, fresh) {
  const data = await api('/api/sports?league=' + encodeURIComponent(remembered.league));
  view.append(el('h1', {textContent: 'Sports'}), el('div', {className: 'row'}, data.leagues.map(l =>
    el('button', {textContent: l, className: l === remembered.league ? 'on' : '', style: 'flex:none', onclick: () => { remembered.league = l; render(); }}))));
  const list = el('div', {className: 'list'}, data.events.map(e => {
    const when = e.state === 'pre' ? new Date(e.start * 1000).toLocaleString([], {weekday: 'short', month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit'}) : e.status;
    const row = el('button', {className: 'item', style: 'text-align:left;border-radius:14px', onclick: attempt(() => showMatches(e))},
      el('div', {className: 'grow'}, el('div', {textContent: e.state === 'pre' ? `${e.away} at ${e.home}` : `${e.away} ${e.awayScore} – ${e.homeScore} ${e.home}`}),
        el('div', {className: 'sub'}, e.state === 'in' && el('span', {className: 'live', textContent: 'LIVE  '}), [when, e.broadcasters.join(', ')].filter(Boolean).join(' · '))),
      el('span', {className: 'dim', textContent: 'Which channel? ›'}));
    return row;
  }));
  view.append(list);
  if (!data.events.length) list.append(el('p', {className: 'dim', textContent: 'No games listed right now.'}));
}
async function showMatches(event) {
  toast('Looking through your channels…');
  const data = await api('/api/match', {league: remembered.league, id: event.id});
  $('#toast').hidden = true;
  sheet(`${event.away} at ${event.home}`, ...(data.matches.length ? data.matches.map(m =>
    el('button', {className: 'item', style: 'text-align:left;border-radius:14px', onclick: () => { closeSheet(); Player.open({key: m.key, name: m.name, kind: 'live'}); }},
      el('div', {className: 'grow'}, el('div', {textContent: `${m.name}  ·  ${m.quality}`}), el('div', {className: 'sub', textContent: m.reason}))))
    : [el('p', {className: 'dim', textContent: 'No channel in your playlist looks like it has this game.'})]));
}

async function downloadsPage(view, name, fresh) {
  const draw = async () => {
    const data = await api('/api/downloads');
    const body = el('div', {}, el('h1', {textContent: 'Downloads'}),
      el('p', {className: 'dim', textContent: `${size(data.free)} free on the server` + (data.waiting ? ' · Paused while something is streaming (one provider connection)' : '')}),
      el('div', {className: 'list'}, data.items.map(item => {
        const status = {queued: data.waiting ? 'Waiting for playback to finish' : 'Queued', active: `Downloading · ${size(item.bytes)}${item.total ? ' of ' + size(item.total) : ''}`,
          paused: 'Paused', done: 'Ready · ' + size(item.bytes), failed: item.error || 'Failed'}[item.download];
        const act = action => attempt(async () => { await api('/api/download', {key: item.key, action}); await refresh(); });
        return el('div', {className: 'item'}, el('div', {className: 'grow'},
          el('div', {textContent: item.kind === 'episode' ? `${item.group} · ${item.name}` : item.name}), el('div', {className: 'sub', textContent: status}),
          item.total > 0 && item.download !== 'done' && el('div', {className: 'progress'}, el('i', {style: 'width:' + item.bytes / item.total * 100 + '%'}))),
          el('div', {className: 'actions'},
            el('button', {textContent: 'Watch', onclick: () => Player.open(item)}),
            item.download === 'done' && el('button', {textContent: 'Save to device', onclick: () => saveFile(item)}),
            ['queued', 'active'].includes(item.download) && el('button', {textContent: 'Pause', onclick: act('pause')}),
            ['paused', 'failed'].includes(item.download) && el('button', {textContent: 'Resume', onclick: act('add')}),
            el('button', {className: 'danger', textContent: 'Delete', onclick: () => sheet('Delete this download?', el('p', {textContent: item.name}),
              el('button', {className: 'danger', textContent: 'Delete from server', onclick: () => { closeSheet(); act('remove')(); }}))})));
      })));
    if (!data.items.length) body.append(el('p', {className: 'dim', textContent: 'Touch and hold a movie or episode to download it.'}));
    return body;
  };
  const holder = el('div', {}, await draw());
  const refresh = async () => holder.replaceChildren(await draw());
  const tick = () => { pageTimer = setTimeout(async () => { if (!fresh()) return; if (Player.closed()) { try { await refresh(); } catch (e) { } } if (fresh()) tick(); }, 2000); };
  view.append(holder); tick();
}

async function settingsPage(view) {
  const {playlists} = await api('/api/playlists');
  view.append(el('h1', {textContent: 'Settings'}), el('h2', {textContent: 'Playlists'}));
  for (const p of playlists) {
    const c = p.counts;
    const act = (label, path, done) => el('button', {textContent: label, onclick: attempt(async e => {
      const button = e.target; button.disabled = true; toast('Working…');
      try { const r = await api(path, {id: p.id}); toast(done(r)); render(); } finally { button.disabled = false; }
    })});
    view.append(el('div', {className: 'item', style: 'cursor:default;flex-wrap:wrap'}, el('div', {className: 'grow'}, el('div', {textContent: p.name}),
      el('div', {className: 'sub', textContent: p.status || `${c.live || 0} channels · ${c.movie || 0} movies · ${c.series || 0} series`})),
      el('div', {className: 'actions'}, act('Refresh', '/api/playlists/sync', r => r.count + ' titles loaded'),
        act('Load TV guide', '/api/playlists/guide', r => r.count + ' guide entries loaded'),
        el('button', {className: 'danger', textContent: 'Remove', onclick: () => sheet('Remove ' + p.name + '?',
          el('p', {textContent: 'This also deletes its favorites, watch history and downloads.'}),
          el('button', {className: 'danger', textContent: 'Remove playlist', onclick: attempt(async () => { closeSheet(); await api('/api/playlists/remove', {id: p.id}); render(); })}))}))));
  }
  view.append(playlistForm());
  const delay = el('select', {onchange: () => localStorage.setItem('hold', delay.value)},
    [[8, 'Short (about 8 s behind)'], [16, 'Balanced (about 16 s behind)'], [32, 'Smoothest (about 30 s behind)']].map(([v, t]) => el('option', {value: v, textContent: t})));
  delay.value = localStorage.getItem('hold') || '16';
  view.append(el('h2', {textContent: 'Live TV buffer'}), el('div', {className: 'form inline'}, el('label', {}, 'A longer delay rides out longer drops from the provider, but channels take longer to start.', delay)),
    el('h2', {textContent: 'This device'}), el('div', {className: 'actions'},
      el('button', {textContent: 'Clear recently played', onclick: attempt(async () => { await api('/api/recent/clear', {}); toast('Cleared'); })}),
      el('button', {textContent: 'Sign out', onclick: attempt(async () => { await api('/api/logout', {}); showLogin(false); })})));
}
function playlistForm() {
  const field = (label, props) => { const input = el('input', {autocomplete: 'off', autocapitalize: 'off', spellcheck: false, ...props}); return {input, node: el('label', {}, label, input)}; };
  const type = el('select', {}, el('option', {value: 'xtream', textContent: 'Xtream account'}), el('option', {value: 'm3u', textContent: 'M3U link'}));
  const name = field('Name', {placeholder: 'My playlist'}), source = field('Server or playlist address', {type: 'url', placeholder: 'http://…', required: true});
  const user = field('Username', {}), pass = field('Password', {type: 'password', autocomplete: 'new-password'}), guide = field('TV guide (XMLTV) address, optional', {type: 'url'});
  type.onchange = () => { user.node.hidden = pass.node.hidden = type.value !== 'xtream'; };
  const error = el('div', {className: 'error'}), submit = el('button', {className: 'primary', type: 'submit', textContent: 'Add playlist'});
  return el('form', {className: 'form inline', onsubmit: async e => {
    e.preventDefault(); error.textContent = ''; submit.disabled = true; submit.textContent = 'Loading your playlist… this can take a minute';
    try {
      await api('/api/playlists', {type: type.value, name: name.input.value, source: source.input.value, username: user.input.value, password: pass.input.value, epg_url: guide.input.value});
      location.hash = '#home'; render();
    } catch (x) { error.textContent = x.message; submit.disabled = false; submit.textContent = 'Add playlist'; }
  }}, el('h2', {textContent: 'Add a playlist'}), el('label', {}, 'Type', type), name.node, source.node, user.node, pass.node, guide.node, error, submit);
}

function showLogin(needsSetup) {
  signedIn = false; renderCount++; clearTimeout(pageTimer); closeSheet();
  if (window.Player) Player.close();
  $('#nav').hidden = true; delete $('#main').dataset.page;
  const code = el('input', {autocomplete: 'one-time-code', autocapitalize: 'off', spellcheck: false});
  const password = el('input', {type: 'password', autocomplete: needsSetup ? 'new-password' : 'current-password', required: true, minLength: needsSetup ? 10 : 1});
  const error = el('div', {className: 'error'});
  $('#main').replaceChildren(el('form', {className: 'form', onsubmit: async e => {
    e.preventDefault(); error.textContent = '';
    try { await api(needsSetup ? '/api/setup' : '/api/login', {password: password.value, code: code.value}); signedIn = true; render(); }
    catch (x) { error.textContent = x.message; }
  }}, el('h1', {textContent: 'OpenWave TV'}),
    needsSetup && el('p', {className: 'dim', textContent: 'First-time setup. Enter the code from the server and choose a password of at least 10 characters.'}),
    needsSetup && el('label', {}, 'Setup code', code),
    el('label', {}, needsSetup ? 'New password' : 'Password', password), error,
    el('button', {className: 'primary', type: 'submit', textContent: needsSetup ? 'Create password' : 'Sign in'})));
}

window.addEventListener('DOMContentLoaded', async () => {
  try {
    const state = await api('/api/state');
    if (state.authed) { signedIn = true; render(); } else showLogin(state.needsSetup);
  } catch (e) { $('#main').textContent = e.message; }
});
