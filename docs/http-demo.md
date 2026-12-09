# Проверка API через curl

Для показа на защите используйте локальный [интерфейс](http://127.0.0.1:8080/). Запросы ниже позволяют отдельно проверить HTTP-контракт. Для точного повтора примеров начните с нового Compose-проекта (`docker compose -p hack-api-check up -d --build`); остановите другой проект на том же порту. Примеры с фиксированными логинами рассчитаны на свежий том. Команды остановки и повторного запуска в шаге 3 выполняйте с тем же `-p hack-api-check`, не удаляя том.

После первого запуска в БД есть пять синтетических пользователей. Их UUID оканчиваются на 001–005, коды — `DEMO0001`–`DEMO0005`.

```bash
API=http://127.0.0.1:8080/api
U1=00000000-0000-0000-0000-000000000001
U2=00000000-0000-0000-0000-000000000002
U3=00000000-0000-0000-0000-000000000003
```

### 1. Регистрация, постоянный код и история

```bash
curl -i "$API/users" -H 'Content-Type: application/json' -d '{"login":"guest"}'
curl -i "$API/referrals/code" -H "X-User-Id: $U1"
curl -i "$API/users" -H 'Content-Type: application/json' -d '{"login":"user6","referralCode":"DEMO0001"}'
curl -i "$API/referrals/invitees" -H "X-User-Id: $U1"
curl -i "$API/users" -H 'Content-Type: application/json' -d '{"login":"bad","referralCode":"ZZZZ9999"}'
```

Ответы: `200 {"id":"<UUID>","login":"guest","referralCode":"<8 знаков>","inviterId":null}`; `200 {"code":"DEMO0001"}`; `200` с UUID пользователя U6, собственным кодом и `inviterId` равным U1; `200 {"invitees":[{"id":"<U6>","login":"user6"}],"total":1}`; `400 {"code":"INVALID_REFERRAL","message":"Код приглашения неверный или не существует."}`.

### 2. Заявка, отказ и повторная отправка

Подставьте UUID из ответа регистрации `user6` в `U6`. Скопируйте `id` первой заявки в `REQ`.

```bash
U6='<UUID пользователя user6>'
curl -i "$API/friend-requests" -H "X-User-Id: $U6" -H 'Content-Type: application/json' -d "{\"recipientId\":\"$U1\"}"
curl -i "$API/friend-requests/incoming" -H "X-User-Id: $U1"
REQ='<id заявки>'
curl -i -X PUT "$API/friend-requests/$REQ/decision" -H "X-User-Id: $U2" -H 'Content-Type: application/json' -d '{"decision":"accept"}'
curl -i -X PUT "$API/friend-requests/$REQ/decision" -H "X-User-Id: $U1" -H 'Content-Type: application/json' -d '{"decision":"reject"}'
curl -i "$API/friend-requests" -H "X-User-Id: $U6" -H 'Content-Type: application/json' -d "{\"recipientId\":\"$U1\"}"
```

Создание возвращает `200` и `{"id":"<REQ>","senderId":"<U6>","recipientId":"<U1>","status":"pending"}`. Входящие возвращают массив с этой заявкой. U2 получает `403 FORBIDDEN`, U1 получает `200` со статусом `rejected`. При повторной отправке после отказа создаётся другая заявка, состояние `pending`. Если отправить ещё раз до решения, сервер вернёт её же ID.

### 3. Принятие, удаление и повторный запуск

Подставьте второй ID. Сначала покажите, что дружба есть у обоих. Удалите её с любой стороны, затем снова получите список приглашённых.

```bash
REQ='<id второй заявки>'
curl -i -X PUT "$API/friend-requests/$REQ/decision" -H "X-User-Id: $U1" -H 'Content-Type: application/json' -d '{"decision":"accept"}'
curl -i "$API/friends" -H "X-User-Id: $U1"
curl -i "$API/friends" -H "X-User-Id: $U6"
curl -i -X DELETE "$API/friends/$U6" -H "X-User-Id: $U1"
curl -i "$API/friends" -H "X-User-Id: $U1"
docker compose down && docker compose up -d
# После готовности /health:
curl -i "$API/referrals/invitees" -H "X-User-Id: $U1"
```

Статус заявки `accepted`; списки друзей содержат по одному ID и логину; удаление возвращает `204`, последующий список друзей — `[]`. После пересоздания контейнеров список приглашённых по-прежнему содержит U6 и `total:1`. Полная автоматизированная проверка, включая остальные ошибки и дубли, описана в [README](../README.md).
