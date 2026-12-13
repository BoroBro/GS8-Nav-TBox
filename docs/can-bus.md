# CAN-шина ГУ: чтение скорости (работает) и запись TSR (не работает физически)

Источник: дамп прошивки ГУ (`GAC_decompiled_sources.zip`, androguard/jadx), декомпилированы
`ZHCanService.apk` (классы `android.zhonghong.mcuservice.*`, `IfcSender`, `IfcInfo`, `IfcSet`,
`Acu2ABImp`, `CanConst`) и подтверждено на реальном CAN-трафике в машине.

## Доступ

Мост к сервису — `CanBridge.java` (сторона ГУ), тем же приёмом, что и `HudOut` для HUD:
`DexClassLoader` грузит `android.zhonghong.mcuservice.CanProxy` прямо из `ZHCanService.apk` и
вызывает его публичные методы через reflection, без переустановки приложения как системного
(`sharedUserId`). SELinux в permissive-режиме пропускает обычное `/data`-приложение (под root)
до HAL MCU — этого достаточно.

- `registCanInfoChangedListener(ICanInfoChangedListener)` — подписка на СЫРЫЕ CAN-кадры: каждый
  вызов `notify(byte[])` — один кадр, `bytes[0..1]` = head-id (LSB, MSB), payload с индекса
  `PARSER_START_INDEX=3`. Подписка — через `java.lang.reflect.Proxy`, динамически
  реализующий интерфейс слушателя.
- `setCanData(int moduleID, int index, int length, int what)` — запись. На стороне диспетчера
  (`IfcSender`) `cmd = moduleID*100 + index` (подтверждено по константам `CanConst$IfcConst`).

## Чтение: скорость машины — РАБОТАЕТ

Head-id **608** (`VehicleSpeedConsta.PARSER_HEAD_VehicleSpeed`):

```
бит 37, длина 1  — флаг валидности (vd)
бит 40, длина 13 — сырое значение скорости
```

Формула: `speedKmh = raw × 0.05625`. Подтверждено на реальных показаниях (4 и 10 км/ч совпали с
реальным движением). Используется:
- как источник скорости для HUD-манёвров и для GPS-пакета, отправляемого на бокс
  (переключатель «GPS / Авто(CAN)»);
- частота обновления — по приходу CAN-кадров, досылка на бокс не реже раза в 200 мс (см.
  `BridgeService.mNavTick`).
- в ближнем режиме HUD (≤200 м до манёвра) эта скорость интегрируется в пройденный путь;
  приборка слегка завышает скорость, поэтому есть настройка «коэффициент пути» ±1 % (см.
  `docs/hud-maneuvers.md`); в пакете `GB2` поле 11 = 1 означает «скорость взята из CAN» (боксу
  тогда верят и нулю на светофоре).

## Запись: TSR (распознавание знаков, лимит скорости) — программно работает, физически нет

### Цепочка записи (подтверждена декомпиляцией)
```
CanBridge.setTsrSpeedLimitFull(...)
  → CanProxy.setCanData(moduleID, index, length, what)
      → JSON {"SET_DATA0":moduleID,"SET_DATA1":index,"SET_DATA2":length,"SET_DATA3":what}
      → McuServiceManager.getInstance().sendJson(9, data)
      → true, если JSON успешно собран (НЕ подтверждение доставки на шину!)
```

`IfcSender.sendCmdToMcu(cmd, value, extraValue)` — таблица диспетчеризации:

| cmd | Метод | Назначение |
|---|---|---|
| 510 | `setIFC_SpeedLimit` | значение лимита |
| 511 | `setIFC_SpeedLimtValueType` | тип знака (круглый/прямоугольный) |
| 512 | `setIFC_SpeedLimitUnit` | единицы (0=км/ч) |
| 513 | `setIFC_ZoneCode` | код региона/зоны |
| 531 | `setTSR_SwitchReq` | мастер-тумблер функции |

`Acu2ABImp.java` (`implements IfcSet`, модуль `SENDER_MODULE_ACU_2_AB = 33288`) показывает
реальную отправку кадра:
- `setIFC_SpeedLimit(what)` → `validArea(what,0,255)` → `sendCanNoCacheData(24, 8, what)`;
- `setTSR_SwitchReq(what)` → `sendCanNoCacheData(12, 2, what)`.

### Приёмная сторона (другой head, для справки)
`IfcInfo.parserCanInfo1()` разбирает **другой** head-id (`PARSER_HEAD_IFC_1 = 931`, отличается
от того, что пишем) с полями:

```
TSR_SpdLimit      бит 35, длина 5
TSR_SpdLimitUnit  бит 40, длина 2
TSR_OperatingSt   бит 42, длина 3
TSR_Enable        бит 49, длина 1   ← отдельный мастер-флаг, не совпадает с SwitchReq выше
TSR_VisualWarn    бит 51, длина 1
```

### Что проверено на живом автомобиле
Отправлен полный набор параметров (`switch=1, zone=0, type=0, unit=0, limit=60`) через
`setTsrSpeedLimitFull()` — каждый вызов `setCanData()` вернул `true`, исключений нет. Повторная
отправка раз в ~0.2 c в течение 10 с, тест прекращён без какого-либо видимого эффекта на
приборке/HUD.

### Рабочая гипотеза
`setCanData()`/`sendJson()` — вероятно, программный путь (калибровка/эмуляция для сервисного
режима), который не доходит до настоящей шины автомобиля, либо `MeterController` принимает
TSR-кадры только от настоящей камеры ADAS с CRC/счётчиком пакетов, которые наша запись не
воспроизводит. Разница между принимаемым head (931) и тем, что пишем диспетчером (модуль/индекс
из `IfcSender`), тоже подозрительна — возможно, пишем не в тот регистр, который реально читает
кластер.

### Статус
**Отложено (Task #20)** по решению автора проекта — живой перебор параметров на дороге
исчерпан, нужен снифинг реальной CAN-шины (например, во время работы штатных знаков от ADAS) и/
или анализ HAL-слоя, а не дальнейшие эксперименты вслепую.

## Доверять ли "успеху" reflection-вызова

Главный урок этого раздела для всего проекта: **успешный возврат `setCanData()`/`sendCanData`
через reflection подтверждает только то, что вызов дошёл до сервиса и не упал с исключением** —
это НЕ подтверждение, что кадр реально ушёл на физическую шину и тем более что приборка его
приняла. Для вывода манёвров на HUD (`docs/hud-maneuvers.md`) это подтверждено отдельно —
визуально, на приборке. Для TSR — нет.
