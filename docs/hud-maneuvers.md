# Манёвры Android Auto → HUD: разбор по прошивке (2026-12-05)

Источник: дамп V3.1-20230925, разобраны `ZHLogic.apk`, `ZHCanService.apk`, `MeterController.apk`
(androguard, /system/priv-app).

## Цепочка целиком

```
Yango (бокс) → Android Auto → HUR на ГУ → broadcast NAVIGATION_UPDATE → наше приложение   [1][2]
                                                                              ↓
                                                                        ??? → HUD          [3]
```

## [1][2] Снятие манёвров — ГОТОВО
HUR 4.0.0 шлёт `com.andrerinas.headunitrevived.NAVIGATION_UPDATE` с полями
`distance_meters`, `time_seconds`, `road`, `current_road`, `next_event_type`, `action_text`,
`turn_side`, `turn_number`, `turn_angle`, `total_distance_meters`, `total_time_seconds`,
`estimated_arrival` (см. `hur-integration.md`).
Приёмник реализован в `BridgeService` (v1.1), поля выводятся на экран. Осталась проверка в машине.

## [3] Вывод на HUD — упирается в системные привилегии

### Что НЕ является каналом контента
- `IArHudSet` / `ArHudSender.sendCmdToMcu(int,String,String)` — **только конфиг**:
  `setHUD_NAV(int)`, `setHUD_OffSt`, `setHUD_BrightnessSt`, `setHUD_AngleSt`, `setHUD_HeightSt`,
  `setHUDMode`, ADAS-флаги. Диапазон команд 1500–1599 (`CanConst$ArHudConsta`, `CMD_HUD_NAV=1520`).
  Декомпиляция подтверждает: значение парсится как int и уходит в сеттер. Контента манёвра нет.
- `com.zhonghong.meter.MeterService` — экспортирован без permission, но `onBind()` возвращает **null**.
  Наружу API не отдаёт.
- `ZHCanService`: среди отправителей только `Acu*BImp` (кадры самой магнитолы). ICM/meter-отправителя нет.
- Броадкасты AutoNavi/CarLife (`CarlifeNaviHandler`, `BaseNaviBroadcastHandler`) — только СТАТУС
  навигации (`onPhoneNaviStateChanged`), не контент.

### Где реально формируется контент
`MeterController` (пакет `com.zhonghong.meter`) собирает СЫРЫЕ CAN-кадры:
- `MapBus` → `MeterCanBus.sendModuleXXX(смещение_бита, длина, значение)`;
- кадры: **0x38F** (имя дороги, unicode по 6 символов за кадр), 0x339, 0x33E, 0x351, 0x381, 0x399, 0x3B1;
- поля API: `sendNaviIconTBT`, `sendNaviDist`, `sendNaviDistUnit`, `sendNaviDisBar`,
  `sendNaviDestDistInfo`, `sendMaviDestDistUnit`, `sendNaviHours`, `sendNaviMinitue`,
  `sendCurrentRoadName`, `sendNextRoadName`, `sendRoadChangeFlag`, `sendNaviSt`, `sendNaviStatus`,
  `sendGpsSignalStatus`, `sendNaviIconRC`, `sendNaviIconWS`;
- физическая отправка — через фреймворк-класс `android.zhonghong.mcuservice.CanProxy`.

Манёвры MeterController получает, регистрируя `com.zhonghong.navi_client.INaviStateCallback`
у сервера навигации (штатная «Карта»); контентный интерфейс — `INaviStateProvider`
(`onCurrentManeuverCallback(String)`, `onNextManeuverCallback(String)`, `onNextLaneInfoCallback`,
`onDestinationInfoCallback`, камеры/знаки). ZHLogic биндится к «Карте» по жёстко зашитому пакету
`com.kartatech.kartaauto.roctec.gac60ui`.

### Почему обычным приложением не получится
`MeterController` объявлен с **`sharedUserId="android.uid.system"`** — работает под системным UID,
оттого и имеет доступ к `CanProxy`/MCU. Наше приложение под своим UID туда не попадёт,
а экспортированные двери (`CanService` с `execCmd/execExtraCmd`, `MeterService`) контент манёвра
не принимают.

## Варианты дальше

1. **Системные привилегии** (рут: установка в `/system/priv-app` с `sharedUserId=android.uid.system`,
   либо подпись платформенным ключом). Тогда задача становится чисто инженерной и уже
   полностью специфицирована: берём поля из `NAVIGATION_UPDATE`, маппим в набор
   `sendNaviIconTBT / sendNaviDist / sendCurrentRoadName / ...` и шлём кадры через `CanProxy`,
   повторяя логику `MapBus`/`MeterCanBus`. Разметка кадров известна.
2. **Без рута — параллельная штатная «Карта»**: вести маршрут в ней (она кормит HUD штатно),
   а Yango использовать на экране бокса. Две навигации одновременно, костыль.
3. **Проверить 2ГИС**, который заявляет проекцию маршрута на HUD через Android Auto — в сообществе
   подтверждений нет, но проверка дешёвая.

## Экспортированные без permission точки входа (на будущее)
- `com.zhonghong.logic.service.LogicService` (action `com.zhonghong.logic.service.LogicService`),
  AIDL `com.logic.common.aidl.ILogicInterface` — уже используется в проекте кнопок руля (`setSourceId`).
- `com.zhonghong.can.CanService` (action `com.zhonghong.intent.action.can`),
  AIDL `com.zhonghong.cancommon.ICanInterface`: `execCmd(int,String)`,
  `execExtraCmd(int,String,String)`, `getElementDataInfo(int)`, `registerCallback(ICanDataCallback)`.
  Диапазоны команд по модулям в `CanConst$*` (ArHud 1500–1599, Icm 1000–1099 и др.).
  **Это даёт управление конфигом HUD** (включить/выключить, яркость, угол, высота, флаг NAV)
  из обычного приложения — но не контент манёвра.
