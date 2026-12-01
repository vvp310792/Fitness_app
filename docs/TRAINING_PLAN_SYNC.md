# Синхронизация недельного плана тренировок

План — намерение, а не факт. Он хранится и синхронизируется **отдельно** от истории занятий:
не попадает в Room, в зеркало базы (`CloudMirror`), в экспорт JSON и ни в одну метрику архива.
Это проверяет `PlanIsolationTest` по исходникам — нарушение выглядело бы как обычный импорт DAO.

Код: `app/src/main/java/com/fitnessapp/summary/plan/` (контракт, кэш, решения синка, Firestore,
репозиторий), формат плана — `analytics/WeeklyTrainingPlan.kt`, экран — `ui/week/TrainingPlanCard.kt`.
Сторона ПК — `tools/training_plan_contract.py`.

## Формат плана (payload)

```json
{"schemaVersion":1,"title":"…","note":"…","days":[{"weekday":1,"morning":"…","evening":"…"}, …]}
```

Правила (одинаковые в Kotlin и Python, любая правка — в обоих местах):

| Поле | Правило |
|---|---|
| весь файл | не больше 65 536 байт UTF-8; корень — объект; повторный ключ — ошибка |
| `schemaVersion` | число, равное 1 (`true` не число) |
| `title` | строка, обрезается по краям, не пустая, ≤ 120 знаков |
| `note` | строка, ≤ 1500 знаков (может быть пустой) |
| `days` | ровно 7 объектов, `weekday` — целое 1..7, каждый день ровно один раз |
| `morning`, `evening` | строки ≤ 240 знаков, ключ обязателен (может быть пустой строкой) |
| все строки | управляющие символы запрещены, кроме перевода строки `\n` |

«Знак» — единица UTF-16, как `String.length` в Kotlin (эмодзи считается за два). Дни после
разбора сортируются по `weekday`. Сериализация (`encode`) детерминирована: от неё считается
`sha256`, поэтому Python повторяет её байт в байт (`json.dumps(ensure_ascii=False)`).

## Документ в облаке

`users/{uid}/training_plan/current` — внутри существующего правила `users/{uid}/{document=**}`
(`request.auth.uid == uid`). **`firestore.rules` не менялись.**

| Поле | Значение |
|---|---|
| `schemaVersion` | 1 — версия документа |
| `ownerUid` | uid владельца, обязан совпасть с путём |
| `revision` | ≥ 1, растёт на 1 с каждой записью |
| `payloadJson` | план строкой (детерминированный `encode`) |
| `sha256` | sha256 от `payloadJson` в UTF-8, строчный hex |
| `updatedAtMillis` | время записи по часам писателя |
| `updatedBy` | `app` или `pc` |

Документ отклоняется (проверки в этом порядке): неизвестная версия документа → чужой владелец →
нет ревизии → нет плана → нет контрольной суммы → сумма не совпала → «план не прошёл проверку: …».
Отклонённый документ **не перезаписывается** приложением: синк останавливается с сообщением
«Облачный план не прошёл проверку: …», локальная правка остаётся неотправленной.

## Хранение на телефоне

`SharedPreferences` `training_plan_cache`, по ключу на владельца: `state:uid:<uid>`, без входа —
`state:local`. Состояние: план, `baseRevision` (ревизия облака, от которой локальная копия;
0 — не синхронизировалась), `dirty`, открытый конфликт, время синка, последняя ошибка. Запись —
`commit()`, чтобы смена аккаунта сразу после правки не унесла запись в чужое пространство.
Испорченная запись читается как пустая. План первой версии карточки (prefs `weekly_training_plan`)
переносится в `state:local` и в аккаунт сам **не** уходит.

## Синхронизация и конфликты

Правка всегда сначала локальная (`dirty = true`), отправка запускается автоматически.
Запись — compare-and-set по ревизии в транзакции: «в облаке всё ещё `baseRevision`» → пишется
`baseRevision + 1`. Нет документа = ревизия 0.

Решения (`PlanSyncEngine.reconcile`):

| Локально | В облаке | Итог |
|---|---|---|
| есть план, `dirty` или уже синхронизировался | документа нет | отправка ревизии 1 |
| то же содержимое | любая ревизия | запомнить ревизию облака, ничего не отправлять |
| нет правки (`dirty = false`) или нет плана | другой план | взять облачный |
| правка, ревизия облака = `baseRevision` | другой план | отправка |
| правка, ревизия облака ≠ `baseRevision` | другой план | **конфликт** — выбирает человек |

Конфликт не разрешается сам: «последний записавший побеждает» верно для дневных сводок (обе
стороны — одно чтение Health Connect), но не для ручного текста. Кнопки: «Оставить мой» —
правка перебазируется на ревизию облака и отправляется; «Взять из облака» — локальная правка
отбрасывается. Пока конфликт открыт, «Синхронизировать» недоступна.

Ещё три случая:
- **первый синк на телефоне, где уже есть свой план, а в облаке другой** — конфликт, а не
  перезапись ни той, ни другой стороны;
- **правка во время синка** — синк не записывает поверх неё и отвечает «План изменён; автоматическая синхронизация будет повторена»;
- **смена аккаунта во время синка** — результат пишется в пространство того владельца, для
  которого синк начинался, и не показывается новому.

Без связи: «Нет связи — план сохранён на телефоне и не отправлен», правка остаётся `dirty`.
Без входа: «План хранится только на этом телефоне — войдите, чтобы синхронизировать»
(сеть не трогается). Сборка без настоящего `google-services.json`: «Облако не настроено в этой сборке».

## Экран («Неделя» → карточка плана)

- «Создать план» / «Изменить» — редактор; неверный план не сохраняется, показывается причина.
- «Импорт из файла» — JSON по формату выше; неверный файл не заменяет текущий план.
- «Синхронизировать» — только при входе в аккаунт.
- «Перенести план с телефона в аккаунт» — появляется, если до входа на телефоне был свой план.
  Перенос только по кнопке: решать, чей это план, должен человек.
- Строка состояния: где хранится план, версия, время синка, неотправленная правка, ошибка.
- Состояние перечитывается при каждой смене аккаунта; синк идёт в отдельной области приложения
  и не обрывается при уходе с экрана.

## PC integration

The shared Python contract is in `tools/training_plan_contract.py`; its validation tests are local and require no credentials or network. Cloud writes must use the authenticated owner's application interface. The privileged administrative writer from the development draft is not included in this change. Do not use an administrator credential to publish a user's private schedule.

## Известные расхождения Kotlin и Python

- Текст после JSON (`{...} мусор`): `json.loads` отвергает, `org.json` может принять — Python строже.
- Обрезка пробелов: Kotlin `trim()` и Python `strip()` расходятся на редких Unicode-пробелах.
- Оба случая дают отказ на ПК, а не порчу в облаке: телефон читает только документы, sha которых
  совпал с payload, и проверяет план своим разбором.

## Предложение: более строгие правила Firestore — НЕ развёрнуто

Сейчас документ защищён общим правилом владельца. Строже можно так (не применено, правила в
этой ветке не менялись; разворачивать только отдельным решением и после проверки в эмуляторе):

```
match /users/{uid}/training_plan/current {
  allow read: if request.auth.uid == uid;
  allow write: if request.auth.uid == uid
    && request.resource.data.ownerUid == uid
    && request.resource.data.revision ==
       (resource == null ? 1 : resource.data.revision + 1)
    && request.resource.data.payloadJson.size() <= 65536;
}
```

Оговорка: Firestore объединяет правила через OR, поэтому общее `users/{uid}/{document=**}`
продолжит разрешать запись — для эффекта его пришлось бы сузить, а это задевает зеркало и
входящие. Поэтому только предложение.

## Тесты

Kotlin (JVM, `./gradlew testDebugUnitTest`): `TrainingPlanContractTest`, `PlanSyncEngineTest`,
`PlanCacheStoreTest`, `TrainingPlanRepositoryTest` (изоляция аккаунтов, офлайн, конфликты, гонка
записи, правка во время синка, отклонённый документ, перенос локального плана), `PlanIsolationTest`,
`WeeklyTrainingPlanTest`. Python: `python -X utf8 -m unittest tools/test_training_plan_contract.py`.
Все фикстуры обезличенные (`test-owner-a`, «План a»), реального расписания в репозитории нет.


## Automatic synchronization (implementation checkpoint)

A single app-scoped worker runs when Firebase is configured, independent of the weekly screen. Saving, importing into an account, signing in or changing account, and explicitly resolving a conflict wake the worker. It also reads the server every 60 seconds while the app process is running, so it picks up remote edits and retries after an offline failure. The OS can suspend or terminate the process; the durable per-owner cache resumes on the next app start. Manual Sync wakes the same worker. An unresolved conflict pauses automatic reconciliation until the user selects a version.

The editor and file import capture the owner's scope and base plan/revision. If the account or base changes, the operation is rejected rather than replacing the new plan. The draft remains in the editor until the user closes it; re-open the current version before applying changes. Firebase rules and all other sync components are unchanged.

The Python validator is tested locally; Android source and new automatic sync tests must pass CI before release. No private production schedule has been uploaded or placed in Git.
