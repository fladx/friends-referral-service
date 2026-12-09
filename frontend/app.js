'use strict';

const $ = (id) => document.getElementById(id);
let token = sessionStorage.getItem('friends-token') || '';
let generation = 0;
const ref = new URLSearchParams(location.search).get('ref');
if (ref && /^[a-fA-F0-9]{32}$/.test(ref)) $('register').elements.referralCode.value = ref;

function notice(text, error = false) {
  $('notice').textContent = text;
  $('notice').classList.toggle('error', error);
}

function showAccount(profile) {
  $('dashboard').hidden = !profile;
  $('auth').hidden = !!profile;
  $('logout').hidden = !profile;
  $('identity').textContent = profile?.displayName || '';
  $('my-id').textContent = profile?.id || '';
  if (!profile) {
    for (const id of ['invitees', 'incoming', 'friends']) $(id).replaceChildren();
    $('ref-link').value = '';
    $('ref-code').textContent = '';
  }
}

function setSession(next) {
  token = next;
  generation++;
  if (next) sessionStorage.setItem('friends-token', next);
  else { sessionStorage.removeItem('friends-token'); showAccount(null); }
}

async function api(path, method = 'GET', body) {
  const requestToken = token;
  const response = await fetch('/api' + path, {
    method,
    headers: {
      ...(requestToken ? { Authorization: 'Bearer ' + requestToken } : {}),
      ...(body === undefined ? {} : { 'Content-Type': 'application/json' })
    },
    body: body === undefined ? undefined : JSON.stringify(body),
    cache: 'no-store'
  });
  if (response.status === 204) return null;
  const data = await response.json().catch(() => null);
  if (!response.ok) {
    if (response.status === 401 && requestToken && requestToken === token) setSession('');
    throw new Error(data?.detail || 'Сервис не ответил. Проверьте запуск и попробуйте ещё раз.');
  }
  return data;
}

function el(tag, label, cls) {
  const item = document.createElement(tag);
  item.textContent = label;
  if (cls) item.className = cls;
  return item;
}

function renderList(id, entries, empty, render) {
  const list = $(id);
  list.replaceChildren(...(entries.length ? entries.map(render) : [el('li', empty, 'empty')]));
}

async function loadDashboard() {
  const requestGeneration = generation;
  const [me, code, invitees, incoming, friends] = await Promise.all([
    api('/me'), api('/referrals/code'), api('/referrals/invitees'), api('/friend-requests/incoming'), api('/friends')
  ]);
  if (requestGeneration !== generation) return;
  showAccount(me);
  $('ref-code').textContent = code.code;
  $('ref-link').value = new URL('/?ref=' + encodeURIComponent(code.code), location.origin).href;
  renderList('invitees', invitees, 'Пока никто не зарегистрировался по твоей ссылке.', (entry) => {
    const row = el('li', entry.displayName);
    row.append(el('small', new Date(entry.joinedAt).toLocaleDateString('ru-RU'), 'meta'));
    return row;
  });
  renderList('incoming', incoming, 'Нет новых заявок.', (entry) => {
    const row = el('li', entry.senderName);
    const actions = el('div', '', 'actions');
    for (const [decision, label, className] of [['ACCEPT','Принять',''],['REJECT','Отклонить','quiet']]) {
      const button = el('button', label, className);
      actions.append(button);
      button.addEventListener('click', () => run(button, async () => {
        await api('/friend-requests/' + entry.id + '/decision', 'PUT', { decision });
        await loadDashboard();
        notice(decision === 'ACCEPT' ? 'Заявка принята.' : 'Заявка отклонена.');
      }));
    }
    row.append(actions);
    return row;
  });
  renderList('friends', friends, 'Список друзей пока пуст.', (entry) => {
    const row = el('li', entry.displayName);
    const button = el('button', 'Удалить', 'quiet');
    row.append(button);
    button.addEventListener('click', () => {
      if (!confirm('Удалить из друзей: ' + entry.displayName + '?')) return;
      run(button, async () => {
        await api('/friends/' + entry.id, 'DELETE');
        await loadDashboard();
        notice('Друг удалён. История приглашений не изменилась.');
      });
    });
    return row;
  });
}

async function run(button, action) {
  if (button) button.disabled = true;
  notice('');
  try { await action(); }
  catch (error) { notice(error.message || 'Не удалось выполнить действие.', true); }
  finally { if (button) button.disabled = false; }
}

for (const [formId, path] of [['register','register'],['login','login']]) {
  const form = $(formId);
  form.addEventListener('submit', (event) => {
    event.preventDefault();
    run(event.submitter, async () => {
      const payload = Object.fromEntries(new FormData(form));
      if (formId === 'register' && !payload.referralCode) delete payload.referralCode;
      const session = await api('/auth/' + path, 'POST', payload);
      setSession(session.token);
      form.reset();
      if (ref) history.replaceState(null, '', '/');
      await loadDashboard();
      notice(formId === 'register' ? 'Аккаунт создан.' : 'Вы вошли.');
    });
  });
}
$('send').addEventListener('submit', (event) => {
  event.preventDefault();
  run(event.submitter, async () => {
    const data = Object.fromEntries(new FormData($('send')));
    await api('/friend-requests', 'POST', { recipientId: data.recipientId.trim() });
    $('send').reset();
    notice('Заявка отправлена.');
  });
});
$('logout').addEventListener('click', () => run($('logout'), async () => {
  await api('/auth/session', 'DELETE');
  setSession('');
  notice('Вы вышли из аккаунта.');
}));
$('refresh').addEventListener('click', () => run($('refresh'), async () => {
  await loadDashboard(); notice('Списки обновлены.');
}));
$('copy-link').addEventListener('click', () => run($('copy-link'), async () => {
  await navigator.clipboard.writeText($('ref-link').value); notice('Ссылка скопирована.');
}));
$('copy-id').addEventListener('click', () => run($('copy-id'), async () => {
  await navigator.clipboard.writeText($('my-id').textContent); notice('ID скопирован.');
}));
if (token) run(null, loadDashboard);
