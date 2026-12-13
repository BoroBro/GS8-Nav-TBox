# Интеграция с Headunit Revived (HUR) — broadcast API

> **Статус в GS8-Nav-TBox (2026-12):** приёмник `NAVIGATION_UPDATE` (раздел 3) в коде есть
> (`BridgeService.mNavRx`), но используется только для диагностики — его поля выводятся на
> экран и никуда больше не идут. Манёвры Yango на HUD идут не через HUR/Android Auto, а через
> CV-чтение экрана, уведомление, accessibility и хост `androidx.car.app` — см.
> `docs/hud-maneuvers.md`. Этот документ (медиа-клавиши, `ACTION_QUERY_STATE`,
> `SESSION_STATE`, проброс локации в AA) актуален для соседнего проекта **GS8 Wheel Keys**.

Данные получены реверс-инжинирингом установленного APK **HUR 4.0.0**
(`versionCode=123`, `commit=5511654d0d01`, `flavor=github`).
Пакет: `com.andrerinas.headunitrevived` (внутренние классы — `com.andrerinas.openheadunit`).

Все взаимодействие — через Android broadcast. Ниже — проверенные на GS8 контракты.

---

## 1. Приём команд HUR'ом (внешнее приложение → HUR)

HUR слушает их рантайм-приёмником `com.andrerinas.openheadunit.e`.

| Action | Extra | Тип | Назначение |
|---|---|---|---|
| `com.andrerinas.headunitrevived.LOCATION_UPDATE` | `location` | `android.location.Location` (Parcelable) | Пробросить GPS-координаты в Android Auto |
| `com.andrerinas.headunitrevived.ACTION_MEDIA_KEYPRESS` | `event` | `android.view.KeyEvent` (Parcelable) | Медиа-клавиша в AA |
| `com.andrerinas.headunitrevived.ACTION_REQUEST_PROJECTION` | `focus` | `boolean` | Запросить фокус проекции |

Отправлять **адресно**: `intent.setPackage("com.andrerinas.headunitrevived")`.

### Медиа-клавиши — рабочий вариант
`CarKeyBroadcastReceiver` (manifest, exported) слушает `android.intent.action.MEDIA_BUTTON`
(и десятки вендорских аналогов). Extra — `android.intent.extra.KEY_EVENT` (`KeyEvent`, DOWN+UP).
Именно так работает GS8 Wheel Keys (см. `Hur.java`). Альтернатива — `ACTION_MEDIA_KEYPRESS` выше.

### Команды словом
`RemoteControlReceiver` (manifest) слушает `com.syu.ms.action.external_command` и `com.android.music.*`.
Extra `command` / `action_command` (String) из словаря:
`next, prev, previous, play, pause, stop, play_pause, playpause, togglepause,
skip, skip_next, skip_back, skip_forward, skip_previous, skip_backward,
forward, rewind, resume, start, back, mute, volume_mute, voice, mic, microphone, search`.
Либо `keycode` / `key_code` (int).

---

## 2. Управление и опрос (AutomationReceiver)

`com.andrerinas.openheadunit.automation.AutomationReceiver` — **manifest, exported=true, без пермишена**,
поэтому к нему можно обращаться из любого приложения.

### ACTION_QUERY_STATE (запрос текущего состояния)
Отправить **ordered broadcast** `com.andrerinas.openheadunit.ACTION_QUERY_STATE` (setPackage HUR),
результат приходит в `getResultData()` как JSON:

```json
{"action":"com.andrerinas.openheadunit.ACTION_QUERY_STATE","versionName":"4.0.0",
 "versionCode":123,"commit":"5511654d0d01","flavor":"github",
 "connected":true,"wireless":false,"wifiMode":"HELPER","state":"g","ok":true}
```

Ключевое поле — `connected` (bool). Используется в GS8 Wheel Keys для авто-режима
(опрос при старте + раз в 4 c; нет ответа = HUR не запущен/вылетел → считаем AA выключенным).

### Прочие команды (action, пакет HUR)
`ACTION_CONNECT`, `ACTION_DISCONNECT`, `ACTION_START_WIRELESS`, `ACTION_STOP_WIRELESS`,
`ACTION_CANCEL_WIRELESS`, `ACTION_START_WIRELESS_SCAN`, `ACTION_RAISE_PROJECTION`,
`ACTION_EXIT`, `ACTION_STOP_SERVICE`, `ACTION_START_SELF_MODE`, `ACTION_STOP_SELF_MODE`,
`ACTION_SET_NIGHT_MODE`, `ACTION_SCREEN_ON`, `ACTION_SCREEN_OFF`, `ACTION_CHECK_USB`,
`ACTION_REFRESH_SENSORS`, `ACTION_RESTART_AUDIO`, `ACTION_NATIVE_AA_POKE`,
`ACTION_NEARBY_CONNECT`, `ACTION_GET_SETTINGS`, `ACTION_SET_SETTINGS`, `ACTION_RESET_SETTINGS`,
`ACTION_SET_LOG_LEVEL`, `ACTION_START_LOG_CAPTURE`, `ACTION_STOP_LOG_CAPTURE`, `ACTION_EXPORT_LOG`
(все с префиксом `com.andrerinas.openheadunit.`).

---

## 3. События ОТ HUR (HUR → внешнее приложение)

Зарегистрируйте рантайм-приёмник на эти action (implicit broadcast, без пермишена).

### SESSION_STATE — состояние сессии (безусловно шлётся на каждый переход)
Action: `com.andrerinas.headunitrevived.SESSION_STATE`

| Extra | Тип | Значения |
|---|---|---|
| `state` | String | `connecting`, `connected`, `projecting`, `disconnected` |
| `transport` | String | `self`, `wifi`, `usb`, `unknown` |
| `reason` | String | напр. `settings_restart`, `user_exit`, `link_lost`, `phone_left` |
| `uptime_ms` | long | время с события |

Важно: это **событие перехода**. Если AA уже подключён до старта вашего приёмника —
нового события не будет, нужно опросить `ACTION_QUERY_STATE` (см. выше).

### NAVIGATION_UPDATE — пошаговая навигация (для приборки/HUD)
Action: `com.andrerinas.headunitrevived.NAVIGATION_UPDATE`

| Extra | Тип | Смысл |
|---|---|---|
| `distance_meters` | int | до манёвра, м |
| `time_seconds` | int | до манёвра, с |
| `road` | String | дорога манёвра |
| `current_road` | String | текущая дорога |
| `next_event_type` | int | тип следующего события |
| `action_text` | String | текст манёвра |
| `turn_side` | int | сторона поворота |
| `turn_number` | int | номер съезда (round-about) |
| `turn_angle` | int | угол поворота |
| `total_distance_meters` | int | всего до финиша, м |
| `total_time_seconds` | long | всего времени, с |
| `estimated_arrival` | String | ETA |

Это тот самый поток, который можно конвертировать в CAN-кадры приборки (эксперимент с выводом навигации AA на приборную панель).

### ACTION_KEYPRESS — HUR отдаёт нажатия клавиш наружу
Action: `com.andrerinas.headunitrevived.ACTION_KEYPRESS`, extra `event` (`KeyEvent`).
Плюс отладочный `com.andrerinas.openheadunit.DEBUG_KEY`.

---

## 4. Как это использует GS8 Wheel Keys

- **Кнопки руля → AA**: ловим из лога `CanKeyHelper` и шлём `MEDIA_BUTTON` в HUR.
- **Авто-глушение радио**: приёмник `SESSION_STATE` (живые переходы) + опрос `ACTION_QUERY_STATE`
  (поле `connected`) при старте и периодически; реакция по фронту.

## 5. Заметки
- `AutomationReceiver` экспортирован без пермишена — удобно для интеграции, но учитывайте, что к нему может обращаться любое приложение.
- `SESSION_STATE` шлётся обычным implicit `sendBroadcast` без таргета — на Android 9 ловится рантайм-приёмником; manifest-приёмник его не получит.

---

## 6. Проброс локации в AA — выверенная цепочка (исходники open-headunit)

Проверено по коду репозитория `andreknieriem/open-headunit` (пакет `com.andrerinas.openheadunit`,
applicationId `com.andrerinas.headunitrevived`). Вся локация сходится в один приёмник и уходит в
телефон по sensor-каналу AA:

```
источник Location → broadcast LOCATION_UPDATE (setPackage HUR)
                   → AapBroadcastReceiver.onReceive()
                   → LocationHolder.update(location)                 // единый источник правды
                   → if (settings.useGpsForNavigation)               // ← ЕДИНСТВЕННЫЙ гейт
                         commManager.send(LocationUpdateEvent(loc))  // ← отправка в AA
```

**Два источника, оба приходят в ту же точку:**
- **Путь A (штатный).** `location/GpsLocation.kt` подписан на `LocationManager.GPS_PROVIDER`
  (1 Гц, minDistance=0 — «только по времени»), и на каждый фикс сам шлёт себе `LOCATION_UPDATE`.
  Плюс «страховочный» ре-сенд последнего фикса раз в 3 с (до 60 с после пропадания), чтобы на
  стоящей машине AA не переключился на GPS телефона.
- **Путь B (инъекция).** Любое приложение шлёт `LocationUpdateIntent(location)` адресно на HUR.
  Тот же приёмник. ВАЖНО: при инъекции HUR **не проверяет провайдер** Location — можно подать
  fused/сетевую позицию, но в телефон она уйдёт под видом «GPS машины».

**Условия (все обязательны):**
1. у HUR разрешение `ACCESS_FINE_LOCATION`;
2. настройка **`gps-navigation = true`** (ключ в `settings.xml`; в UI — «GPS for Navigation»);
3. устройство разблокировано (`isUserUnlocked`) — иначе приёмник выходит сразу;
4. активная проекция; координаты не `0,0`.

Контракт интента — см. раздел 1 (`LOCATION_UPDATE`, extra `KEY_LOCATION_CHANGED` = `Location`).
`useGpsForNavigation` можно переключить программно через `ACTION_SET_SETTINGS` — но только если в
HUR включена «Allow external configuration».

### Состояние на аппарате (проверено 2026-12-01, ADB read-only)
- HUR 4.0.0 установлен; `ACCESS_FINE_LOCATION` = granted=true.
- `dumpsys location`: HUR активно держит запрос `ACCURACY_FINE gps, Interval 1s, foreground` —
  штатный Путь A работает.
- `/data/user_de/0/com.andrerinas.headunitrevived/shared_prefs/settings.xml`:
  `<boolean name="gps-navigation" value="true"/>` — гейт включён.
- Вывод: проброс GPS→HUR→AA настроен корректно; остаётся подтвердить сквозным тестом навигации.
