# REST API

Базовый адрес при локальном запуске: `http://localhost:8080/api`. Тела запросов и ответов — JSON. Для защищённых операций передайте `Authorization: Bearer <token>`. Код приглашения необязателен: без него опустите `referralCode` или передайте `null`.

| Метод и путь | Доступ | Данные запроса | Успех |
|---|---|---|---|
| GET /health | Любой | — | 200, статус БД |
| POST /auth/register | Любой | email, displayName, password, referralCode? | 201, сессия и профиль |
| POST /auth/login | Любой | email, password | 200, сессия и профиль |
| DELETE /auth/session | Bearer | — | 204, отзыв текущей сессии |
| GET /me | Bearer | — | 200, свой профиль |
| GET /referrals/code | Bearer | — | 200, личный code |
| GET /referrals/invitees | Bearer | — | 200, массив id, displayName, joinedAt |
| POST /friend-requests | Bearer | recipientId: UUID | 201, заявка; 200, если такая исходящая заявка уже ждёт решения |
| GET /friend-requests/incoming | Bearer | — | 200, массив ожидающих заявок |
| PUT /friend-requests/{id}/decision | Bearer получателя | decision: ACCEPT или REJECT | 200, обновлённая заявка |
| GET /friends | Bearer | — | 200, массив профилей |
| DELETE /friends/{id} | Bearer | id друга | 204, в том числе при повторе |

Профиль: `{ "id": "<uuid>", "displayName": "Аня" }`. Сессия: `{ "token": "...", "expiresAt": "<ISO 8601>", "user": { ... } }`. Объект заявки: `id, senderId, senderName, recipientId, status, createdAt, decidedAt`; статус — `PENDING`, `ACCEPTED` или `REJECTED`, `decidedAt` до решения равен `null`.

Пример без браузера:

```bash
API=http://localhost:8080/api
curl -i "$API/auth/register" -H 'Content-Type: application/json' \
  -d '{"email":"alice@example.test","displayName":"Аня","password":"demo-password-1"}'

# Подставьте значение token из JSON выше
TOKEN='<token>'
curl -fsS "$API/referrals/code" -H "Authorization: Bearer $TOKEN"
curl -fsS "$API/referrals/invitees" -H "Authorization: Bearer $TOKEN"
```

Ссылка строится из кода на стороне интерфейса: `http://localhost:8081/?ref=<code>`. Код состоит из 32 шестнадцатеричных символов и не меняется при повторных запросах. Для демонстрации на одном компьютере ссылка открывается в другом окне; локальный адрес не предназначен для пересылки пользователю на другом компьютере.

Ошибки предметной области и ввода возвращают `application/problem+json`, например:

```json
{
  "type": "about:blank",
  "title": "Bad Request",
  "status": 400,
  "detail": "Код приглашения не найден.",
  "code": "INVALID_REFERRAL"
}
```

| Статус | Код | Когда |
|---|---|---|
| 400 | VALIDATION_FAILED, INVALID_REQUEST | Неверные поля, JSON или UUID |
| 400 | INVALID_REFERRAL, SELF_REQUEST | Нет такого кода, попытка отправить заявку себе |
| 401 | AUTH_REQUIRED | Нет действующей сессии или неверные данные входа |
| 404 | USER_NOT_FOUND, REQUEST_NOT_FOUND | Нет цели; чужая заявка также не раскрывается |
| 409 | EMAIL_IN_USE, ALREADY_FRIENDS | Email занят или пользователи уже друзья |
| 409 | INCOMING_REQUEST_EXISTS | Встречная заявка уже ждёт решения |
| 409 | REQUEST_ALREADY_RESOLVED | Повторное решение противоречит уже принятому |

Ошибки валидации полей дополнительно содержат `fields`. Повтор того же решения возвращает прежний результат и не восстанавливает дружбу после удаления. После отклонения или удаления дружбы можно отправить **новую** заявку.
