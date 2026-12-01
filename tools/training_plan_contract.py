"""Контракт недельного плана на стороне ПК — копия правил WeeklyTrainingPlan.kt и TrainingPlanContract.kt.

Без Firebase и без сети: только проверка, детерминированная сериализация и сборка полей
документа `users/{uid}/training_plan/current`. Сеть — в fsdb.py (plan-get / plan-put).
Любая правка правил здесь — правка и в Kotlin (и наоборот); описание — docs/TRAINING_PLAN_SYNC.md.
"""
import hashlib
import json

SCHEMA_VERSION = 1
DOC_SCHEMA_VERSION = 1
MAX_BYTES = 65536
MAX_TITLE = 120
MAX_NOTE = 1500
MAX_SLOT = 240
BY_PC = "pc"


class PlanInvalid(ValueError):
    pass


def _utf16_len(s):
    # Kotlin String.length считает UTF-16-единицы: эмодзи — две. Иначе предел разошёлся бы с телефоном.
    return len(s.encode("utf-16-le")) // 2


def _no_duplicates(pairs):
    # org.json на телефоне падает на повторном ключе; json.loads молча взял бы последний.
    seen = {}
    for k, v in pairs:
        if k in seen:
            raise PlanInvalid(f"повторный ключ {k}")
        seen[k] = v
    return seen


def _reject_constant(name):
    raise PlanInvalid(f"недопустимое число {name}")


def _is_number(v):
    return isinstance(v, (int, float)) and not isinstance(v, bool)


def _text(obj, key, limit, required):
    v = obj.get(key)
    if not isinstance(v, str):
        return None
    v = v.strip()
    if _utf16_len(v) > limit:
        return None
    if any(c < " " and c != "\n" for c in v):
        return None
    if required and not v:
        return None
    return v


def parse(raw):
    """Строка JSON → план (dict title/note/days) или PlanInvalid с причиной."""
    if raw is None:
        raise PlanInvalid("Пустой файл")
    if len(raw.encode("utf-8")) > MAX_BYTES:
        raise PlanInvalid("Файл больше 64 КБ")
    try:
        # NaN/Infinity — не JSON, org.json их тоже не примет; без запрета int(inf) уронил бы разбор.
        root = json.loads(raw, object_pairs_hook=_no_duplicates, parse_constant=_reject_constant)
    except PlanInvalid:
        raise PlanInvalid("Это не JSON плана")
    except ValueError:
        raise PlanInvalid("Это не JSON плана")
    if not isinstance(root, dict):
        raise PlanInvalid("Это не JSON плана")
    version = root.get("schemaVersion")
    if not _is_number(version) or float(version) != float(SCHEMA_VERSION):
        raise PlanInvalid("Неподдерживаемая версия формата (нужна schemaVersion = 1)")
    title = _text(root, "title", MAX_TITLE, True)
    if title is None:
        raise PlanInvalid(f"Нет названия плана или оно длиннее {MAX_TITLE} знаков")
    note = _text(root, "note", MAX_NOTE, False)
    if note is None:
        raise PlanInvalid(f"Заметка должна быть строкой не длиннее {MAX_NOTE} знаков")
    rows = root.get("days")
    if not isinstance(rows, list):
        raise PlanInvalid("Нет списка дней")
    if len(rows) != 7:
        raise PlanInvalid(f"Дней должно быть ровно 7, а не {len(rows)}")
    days = []
    for i, row in enumerate(rows):
        if not isinstance(row, dict):
            raise PlanInvalid(f"День {i + 1} — не объект")
        wd = row.get("weekday")
        if not _is_number(wd) or float(wd) != int(wd) or not 1 <= int(wd) <= 7:
            raise PlanInvalid(f"День {i + 1}: weekday должен быть целым от 1 до 7")
        wd = int(wd)
        morning = _text(row, "morning", MAX_SLOT, False)
        if morning is None:
            raise PlanInvalid(f"День {wd}: утро — строка не длиннее {MAX_SLOT} знаков")
        evening = _text(row, "evening", MAX_SLOT, False)
        if evening is None:
            raise PlanInvalid(f"День {wd}: вечер — строка не длиннее {MAX_SLOT} знаков")
        days.append({"weekday": wd, "morning": morning, "evening": evening})
    days.sort(key=lambda d: d["weekday"])
    if [d["weekday"] for d in days] != list(range(1, 8)):
        raise PlanInvalid("Каждый день недели должен быть ровно один раз")
    return {"title": title, "note": note, "days": days}


def _quote(s):
    # json.dumps без ensure_ascii экранирует ровно то же, что WeeklyTrainingPlan.quote:
    # кавычку, обратную косую, \n \r \t \b \f и прочие управляющие как \u00xx (строчными).
    return json.dumps(s, ensure_ascii=False)


def encode(plan):
    """Те же байты, что WeeklyTrainingPlan.encode() — от них считается sha256."""
    days = ",".join(
        '{"weekday":%d,"morning":%s,"evening":%s}' % (d["weekday"], _quote(d["morning"]), _quote(d["evening"]))
        for d in plan["days"])
    return '{"schemaVersion":%d,"title":%s,"note":%s,"days":[%s]}' % (
        SCHEMA_VERSION, _quote(plan["title"]), _quote(plan["note"]), days)


def sha256(text):
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def to_fields(uid, revision, plan, now_millis, by=BY_PC):
    payload = encode(plan)
    return {"schemaVersion": DOC_SCHEMA_VERSION, "ownerUid": uid, "revision": int(revision),
            "payloadJson": payload, "sha256": sha256(payload),
            "updatedAtMillis": int(now_millis), "updatedBy": by}


def from_fields(uid, fields):
    """None — документа нет; иначе (revision, plan, updatedAtMillis, updatedBy) или PlanInvalid."""
    if fields is None:
        return None
    rev = fields.get("revision")
    if fields.get("schemaVersion") != DOC_SCHEMA_VERSION or isinstance(fields.get("schemaVersion"), bool):
        raise PlanInvalid("неизвестная версия документа")
    if fields.get("ownerUid") != uid:
        raise PlanInvalid("документ принадлежит другому владельцу")
    if not _is_number(rev) or rev < 1:
        raise PlanInvalid("нет ревизии")
    payload = fields.get("payloadJson")
    if not isinstance(payload, str):
        raise PlanInvalid("нет плана")
    sha = fields.get("sha256")
    if not isinstance(sha, str):
        raise PlanInvalid("нет контрольной суммы")
    if sha256(payload) != sha:
        raise PlanInvalid("контрольная сумма не совпала")
    try:
        plan = parse(payload)
    except PlanInvalid as e:
        raise PlanInvalid(f"план не прошёл проверку: {e}")
    return int(rev), plan, int(fields.get("updatedAtMillis") or 0), fields.get("updatedBy") or ""
