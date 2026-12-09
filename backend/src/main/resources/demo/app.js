'use strict';

// Only the two synthetic profiles for this browser tab are remembered here.
// Friendship, invitations and incoming requests are always read from the API.
const SESSION_KEY = 'friends-demo.v1';
const el = (id) => document.getElementById(id);
const actionIds = ['register-host', 'register-guest', 'send-request', 'accept-request', 'reject-request', 'remove-friend'];
const stages = {
  host: [1, 'Знакомьтесь, Алиса', 'Создай первый профиль без приглашения. Сервис выдаст Алисе персональный код.', ['register-host']],
  guest: [2, 'Приглашение для Бориса', 'Зарегистрируй Бориса по коду Алисы. Он появится среди приглашённых, но не среди друзей.', ['register-guest']],
  send: [3, 'Первый шаг к дружбе', 'Борис пришёл по приглашению. Теперь от его имени отправь Алисе отдельную заявку в друзья.', ['send-request']],
  decide: [4, 'Алисе пришла заявка', 'Решение за Алисой. После принятия оба появятся в списках друзей друг у друга.', ['accept-request', 'reject-request']],
  friends: [5, 'Теперь они друзья', 'В каждом списке теперь по одному другу. Удали дружбу и проверь, что изменится в истории приглашений.', ['remove-friend']],
  removed: [5, 'Дружба удалена. Приглашение осталось', 'В списках друзей снова пусто, но Борис по-прежнему в списке приглашённых Алисы. Это две независимые связи.', ['send-request']],
  rejected: [3, 'Заявка отклонена', 'Дружба не появилась, история приглашения сохранена. Борис может отправить новую заявку.', ['send-request']],
};

function freshPair() {
  const suffix = Array.from(crypto.getRandomValues(new Uint8Array(8)), n => n.toString(16).padStart(2, '0')).join('');
  return {suffix, host: null, guest: null, last: null};
}
function loadPair() {
  try {
    const p = JSON.parse(sessionStorage.getItem(SESSION_KEY));
    const validPerson = u => u === null || (typeof u?.id === 'string' && typeof u?.login === 'string');
    if (p && /^[a-f0-9]{16}$/.test(p.suffix) && validPerson(p.host) && validPerson(p.guest) && (!p.guest || p.host)) return p;
  } catch { /* Storage is optional in private browsing. */ }
  return freshPair();
}
let pair = loadPair();
let view = null;
let busy = false;
let connected = false;
function savePair() { try { sessionStorage.setItem(SESSION_KEY, JSON.stringify(pair)); } catch { /* session-only fallback */ } }
function announce(text, error = false) {
  el('action-status').textContent = text;
  el('action-status').dataset.tone = error ? 'error' : 'normal';
}
async function api(path, {method = 'GET', actor, body} = {}) {
  const headers = {Accept: 'application/json'};
  if (actor) headers['X-User-Id'] = actor.id;
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  const timeout = new AbortController();
  const timer = setTimeout(() => timeout.abort(), 8000);
  try {
    const response = await fetch('/api' + path, {method, headers, body: body === undefined ? undefined : JSON.stringify(body), signal: timeout.signal, cache: 'no-store'});
    if (!response.ok) {
      let detail = '';
      try { detail = (await response.json()).message || ''; } catch { /* keep the HTTP status */ }
      throw new Error(`HTTP ${response.status}${detail ? ': ' + detail : ''}`);
    }
    return response.status === 204 ? null : await response.json();
  } finally { clearTimeout(timer); }
}
async function readView() {
  const {host, guest} = pair;
  const [code, invited, hostFriends, inbox, guestFriends] = await Promise.all([
    host ? api('/referrals/code', {actor: host}) : null,
    host ? api('/referrals/invitees', {actor: host}) : null,
    host ? api('/friends', {actor: host}) : null,
    host ? api('/friend-requests/incoming', {actor: host}) : [],
    guest ? api('/friends', {actor: guest}) : null,
  ]);
  return {code: code?.code, invited, hostFriends, guestFriends, pending: guest ? inbox.find(r => r.senderId === guest.id) : null};
}
function currentStage() {
  if (!pair.host) return 'host';
  if (!pair.guest) return 'guest';
  if (view?.hostFriends?.some(u => u.id === pair.guest.id)) return 'friends';
  if (view?.pending) return 'decide';
  if (pair.last === 'removed' || pair.last === 'rejected') return pair.last;
  return 'send';
}
function names(list) {
  if (!list) return '—';
  return list.map(u => u.id === pair.host?.id ? 'Алиса' : u.id === pair.guest?.id ? 'Борис' : u.login).join(', ') || 'Никого';
}
function render() {
  const [number, title, copy, shown] = stages[currentStage()];
  el('stage-number').textContent = `${String(number).padStart(2, '0')} / 05`;
  [...el('progress').children].forEach((item, index) => item.classList.toggle('on', index < number));
  el('scene-title').textContent = title;
  el('scene-copy').textContent = copy;
  actionIds.forEach(id => {
    const button = el(id);
    button.hidden = !shown.includes(id);
    button.disabled = busy || !connected;
  });
  el('new-demo').disabled = busy;
  el('refresh').disabled = busy;
  el('host-login').textContent = pair.host?.login ?? 'Профиль не создан';
  el('guest-login').textContent = pair.guest?.login ?? 'Профиль не создан';
  el('referral-code').textContent = view?.code ?? '—';
  el('invitee-count').textContent = view?.invited?.total ?? '—';
  el('invitee-list').textContent = names(view?.invited?.invitees);
  el('host-friend-count').textContent = view?.hostFriends?.length ?? '—';
  el('host-friends').textContent = names(view?.hostFriends);
  el('guest-friend-count').textContent = view?.guestFriends?.length ?? '—';
  el('guest-friends').textContent = names(view?.guestFriends);
}
function connection(state, text) {
  el('api-status').dataset.state = state;
  el('api-status').textContent = text;
}
const actions = {
  'register-host': async () => {
    pair.host = await api('/users', {method: 'POST', body: {login: `alisa-${pair.suffix}`}});
    return 'Алиса зарегистрирована без приглашения.';
  },
  'register-guest': async () => {
    pair.guest = await api('/users', {method: 'POST', body: {login: `boris-${pair.suffix}`, referralCode: view.code}});
    return 'Борис зарегистрирован по коду Алисы.';
  },
  'send-request': async () => {
    await api('/friend-requests', {method: 'POST', actor: pair.guest, body: {recipientId: pair.host.id}});
    pair.last = null;
    return 'Борис отправил Алисе заявку.';
  },
  'accept-request': () => decide('accept'),
  'reject-request': () => decide('reject'),
  'remove-friend': async () => {
    await api(`/friends/${pair.guest.id}`, {method: 'DELETE', actor: pair.host});
    pair.last = 'removed';
    return 'Алиса удалила Бориса из друзей.';
  },
};
async function decide(decision) {
  await api(`/friend-requests/${view.pending.id}/decision`, {method: 'PUT', actor: pair.host, body: {decision}});
  pair.last = decision === 'reject' ? 'rejected' : null;
  return decision === 'accept' ? 'Алиса приняла заявку Бориса.' : 'Алиса отклонила заявку Бориса.';
}
async function run(id) {
  if (busy) return;
  busy = true;
  render();
  try {
    let message;
    if (id === 'new-demo') { pair = freshPair(); view = null; savePair(); }
    if (id === 'refresh' || id === 'new-demo' || id === 'init') {
      const health = await api('/health');
      if (health.status !== 'UP') throw new Error('Сервис пока не готов.');
      message = pair.host ? 'Данные обновлены из сервиса.' : 'Сервис готов. Можно создать первый профиль.';
    } else {
      message = await actions[id]();
      savePair(); // Save a successful registration even if the subsequent reads fail.
    }
    view = await readView();
    connected = true;
    connection('online', 'API на связи');
    announce(message);
  } catch (error) {
    connected = false;
    view = null; // Never present stale counters as confirmed database state.
    connection('offline', 'Нужна проверка');
    const reason = error.name === 'AbortError' ? 'Сервис не ответил вовремя.' : error instanceof TypeError ? 'Не удалось связаться с сервисом.' : error.message;
    announce(`${reason} Нажми «Обновить», чтобы сверить состояние. Для отдельного прогона выбери «Новая пара».`, true);
  } finally {
    busy = false;
    render();
    if (connected && id !== 'init' && id !== 'refresh') el('scene-title').focus({preventScroll: true});
  }
}
for (const id of [...actionIds, 'refresh', 'new-demo']) el(id).addEventListener('click', () => run(id));
run('init');
