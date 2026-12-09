'use strict';

// Browser profiles are only shortcuts for the test header; they are not sessions on the server.
const BROWSER_STATE = 'friends-site.profiles.v1';
const el = id => document.getElementById(id);
const incomingRef = new URL(location.href).searchParams.get('ref');

function loadProfiles() {
  try {
    const stored = JSON.parse(sessionStorage.getItem(BROWSER_STATE));
    const profiles = Array.isArray(stored?.profiles) ? stored.profiles.filter(profile => (
      /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i.test(profile?.id ?? '') && typeof profile.login === 'string'
    )) : [];
    return {profiles, activeId: profiles.some(person => person.id === stored.activeId) ? stored.activeId : (profiles[0]?.id ?? '')};
  } catch {
    return {profiles: [], activeId: ''};
  }
}

const browser = loadProfiles();
const selected = () => browser.profiles.find(profile => profile.id === browser.activeId);
let showRegistration = !selected() || incomingRef !== null;
let busy = false;
let snapshot = null;
let manualCopy = false;

function remember() {
  try { sessionStorage.setItem(BROWSER_STATE, JSON.stringify(browser)); } catch { /* The site also works in storage-restricted tabs. */ }
}

function announce(message, tone = 'neutral') {
  el('app-status').dataset.tone = tone;
  el('app-status').textContent = message;
}

function showConnection(state) {
  el('api-status').dataset.state = state;
  el('api-status').textContent = {online: 'API на связи', offline: 'Нет связи с API', waiting: 'Подключаемся'}[state];
}

class RequestError extends Error {
  constructor(message, status) {
    super(message);
    this.status = status;
  }
}

async function api(path, {method = 'GET', actor, body} = {}) {
  const headers = {Accept: 'application/json'};
  if (actor) headers['X-User-Id'] = actor.id;
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 8000);
  try {
    const response = await fetch('/api' + path, {
      method, headers, signal: controller.signal, cache: 'no-store',
      body: body === undefined ? undefined : JSON.stringify(body),
    });
    if (!response.ok) {
      let message = `Сервис вернул ошибку HTTP ${response.status}.`;
      try { message = (await response.json()).message || message; } catch { /* The status still explains the failure. */ }
      throw new RequestError(message, response.status);
    }
    return response.status === 204 ? null : await response.json();
  } finally {
    clearTimeout(timeout);
  }
}

async function readProfile(actor) {
  const [referral, invites, friends, incoming] = await Promise.all([
    api('/referrals/code', {actor}),
    api('/referrals/invitees', {actor}),
    api('/friends', {actor}),
    api('/friend-requests/incoming?include=sender', {actor}),
  ]);
  return {code: referral.code, invites, friends, incoming};
}

function renderProfileSelect() {
  el('workspace').hidden = browser.profiles.length === 0;
  el('profile-select').replaceChildren(...browser.profiles.map(({id, login}) => new Option(login, id)));
  el('profile-select').value = browser.activeId;
}

function referralUrl(code) {
  const link = new URL('/', location.origin);
  link.searchParams.set('ref', code);
  return link.href;
}

function listAction(label, style, handler) {
  const button = document.createElement('button');
  button.type = 'button';
  button.className = `button button-${style}`;
  button.textContent = label;
  button.disabled = busy;
  button.addEventListener('click', handler);
  return button;
}

function personRow(login, buttons = []) {
  const row = document.createElement('li');
  row.className = 'person';
  const avatar = document.createElement('span');
  avatar.className = 'avatar';
  avatar.setAttribute('aria-hidden', 'true');
  avatar.textContent = [...login][0]?.toLocaleUpperCase('ru') || '?';
  const name = document.createElement('span');
  name.className = 'person-name';
  name.textContent = login;
  row.append(avatar, name);
  if (buttons.length) {
    const actions = document.createElement('span');
    actions.className = 'person-actions';
    actions.append(...buttons);
    row.append(actions);
  }
  return row;
}

function renderList(name, rows, emptyMessage) {
  el(name).replaceChildren(...rows);
  const empty = el(`${name}-empty`);
  empty.hidden = rows.length > 0;
  empty.textContent = snapshot ? emptyMessage : busy ? 'Загрузка…' : 'Данные пока недоступны.';
}

function render() {
  el('registration').hidden = !showRegistration;
  el('dashboard').hidden = showRegistration || !selected();
  el('show-register').hidden = showRegistration;
  el('cancel-register').hidden = !selected();
  for (const id of ['login', 'referral-code-input', 'friend-login', 'register', 'cancel-register', 'show-register', 'profile-select', 'refresh']) {
    el(id).disabled = busy;
  }
  el('send-request').disabled = busy || !selected();
  el('copy-link').disabled = busy || !snapshot?.code;
  el('manual-link').hidden = !manualCopy || !snapshot?.code;
  el('referral-link').value = snapshot?.code ? referralUrl(snapshot.code) : '';
  el('referral-code').textContent = snapshot?.code ?? '—';
  el('invitee-count').textContent = snapshot?.invites.total ?? '—';
  el('friend-count').textContent = snapshot?.friends.length ?? '—';
  el('incoming-count').textContent = snapshot?.incoming.length ?? '—';
  const friends = (snapshot?.friends ?? []).map(({id, login}) => personRow(login, [
    listAction('Удалить', 'danger', () => removeFriend(id, login)),
  ]));
  const incoming = (snapshot?.incoming ?? []).map(request => {
    const login = request.senderLogin || 'Учебный профиль';
    return personRow(login, [
      listAction('Принять', 'dark', () => decide(request, 'accept')),
      listAction('Отклонить', 'quiet', () => decide(request, 'reject')),
    ]);
  });
  const invitees = (snapshot?.invites.invitees ?? []).map(({login}) => personRow(login));
  renderList('friends', friends, 'Друзей пока нет.');
  renderList('incoming', incoming, 'Новых заявок пока нет.');
  renderList('invitees', invitees, 'По вашей ссылке пока никто не зарегистрировался.');
}

function explain(error) {
  if (error instanceof RequestError) return error.message;
  if (error.name === 'AbortError') return 'Сервис не ответил вовремя. Попробуйте ещё раз.';
  if (error instanceof TypeError) return 'Нет связи с сервисом. Проверьте запуск или повторите попытку.';
  return 'Не удалось прочитать ответ сервиса. Попробуйте ещё раз.';
}

async function refreshProfile() {
  const actor = selected();
  if (actor) {
    snapshot = await readProfile(actor);
  } else {
    const health = await api('/health');
    if (health.status !== 'UP') throw new RequestError('Сервис пока не готов.', 503);
  }
  showConnection('online');
}

async function run(action, {reload = true, focusId} = {}) {
  if (busy) return;
  busy = true;
  announce('Загрузка…');
  render();
  let committed = '';
  let success = false;
  try {
    if (action) {
      committed = await action();
      showConnection('online');
    }
    if (reload) await refreshProfile();
    announce(committed || '', committed ? 'success' : 'neutral');
    success = true;
  } catch (error) {
    const network = !(error instanceof RequestError) || error.status >= 500;
    if (network) showConnection('offline');
    if (committed || !action || error.status === 401) snapshot = null;
    announce(committed ? `${committed} Не удалось обновить списки. Нажмите «Обновить».` : explain(error), 'error');
  } finally {
    busy = false;
    render();
    if (success && focusId) el(focusId).focus({preventScroll: true});
  }
}

function clearInviteFromLocation() {
  const url = new URL(location.href);
  if (!url.searchParams.has('ref')) return;
  url.searchParams.delete('ref');
  history.replaceState(null, '', url.pathname + url.search + url.hash);
}

function openRegistration() {
  showRegistration = true;
  announce('');
  render();
  el('login').focus({preventScroll: true});
}

function useProfile(id) {
  if (!browser.profiles.some(person => person.id === id)) return;
  browser.activeId = id;
  remember();
  snapshot = null;
  manualCopy = false;
  showRegistration = false;
  el('register-form').reset();
  el('friend-form').reset();
  clearInviteFromLocation();
  run(null, {focusId: 'dashboard-title'});
}

function nonblank(input) {
  if (input.value.trim()) return true;
  input.setCustomValidity('Введите логин.');
  input.reportValidity();
  return false;
}

el('register-form').addEventListener('submit', event => {
  event.preventDefault();
  const input = el('login');
  if (!nonblank(input)) return;
  const login = input.value.trim();
  const referralCode = el('referral-code-input').value.trim().toUpperCase();
  run(async () => {
    const profile = await api('/users', {method: 'POST', body: referralCode ? {login, referralCode} : {login}});
    browser.profiles.push({id: profile.id, login: profile.login});
    browser.activeId = profile.id;
    remember();
    renderProfileSelect();
    showRegistration = false;
    snapshot = null;
    manualCopy = false;
    el('register-form').reset();
    el('friend-form').reset();
    clearInviteFromLocation();
    return profile.inviterId ? 'Профиль создан по приглашению.' : 'Профиль создан.';
  }, {focusId: 'dashboard-title'});
});

el('friend-form').addEventListener('submit', event => {
  event.preventDefault();
  const input = el('friend-login');
  if (!nonblank(input)) return;
  const login = input.value.trim();
  run(async () => {
    const actor = selected();
    const recipient = await api('/users?' + new URLSearchParams({login}), {actor});
    await api('/friend-requests', {method: 'POST', actor, body: {recipientId: recipient.id}});
    el('friend-form').reset();
    return `Заявка для ${recipient.login} ожидает ответа.`;
  }, {focusId: 'friend-login'});
});

function decide(request, decision) {
  run(async () => {
    await api(`/friend-requests/${request.id}/decision`, {method: 'PUT', actor: selected(), body: {decision}});
    return decision === 'accept' ? 'Заявка принята.' : 'Заявка отклонена.';
  }, {focusId: 'incoming-title'});
}

function removeFriend(id, login) {
  run(async () => {
    await api(`/friends/${id}`, {method: 'DELETE', actor: selected()});
    return `${login}: дружба удалена, история приглашений сохранена.`;
  }, {focusId: 'friends-title'});
}

el('copy-link').addEventListener('click', async () => {
  if (!snapshot?.code) return;
  const url = referralUrl(snapshot.code);
  try {
    await navigator.clipboard.writeText(url);
    if (snapshot?.code && referralUrl(snapshot.code) === url) announce('Ссылка скопирована.', 'success');
  } catch {
    if (!snapshot?.code || referralUrl(snapshot.code) !== url) return;
    manualCopy = true;
    render();
    el('referral-link').select();
    announce('Скопируйте выделенную ссылку вручную.');
  }
});

el('profile-select').addEventListener('change', event => useProfile(event.target.value));
el('show-register').addEventListener('click', openRegistration);
el('cancel-register').addEventListener('click', () => {
  showRegistration = false;
  el('register-form').reset();
  clearInviteFromLocation();
  render();
  el('show-register').focus({preventScroll: true});
});
el('refresh').addEventListener('click', () => {
  snapshot = null;
  run(null);
});
for (const id of ['login', 'friend-login']) el(id).addEventListener('input', event => event.target.setCustomValidity(''));
for (const id of ['friends-title', 'incoming-title']) el(id).tabIndex = -1;
if (incomingRef !== null) el('referral-code-input').value = incomingRef.toUpperCase();
renderProfileSelect();
run(null);
