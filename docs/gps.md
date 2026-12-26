# GPS на GAC GS8: как устроено, почему плохо, и проброс в HUR

> **Статус (2026-12):** этот документ описывает исследование и решение исходной задачи —
> GPS-мост ГУ→бокс (разделы 1–27, решено в v0.6). С тех пор проект вырос в двустороннюю
> систему: манёвры Yango выводятся на HUD машины через CAN, скорость читается с CAN, и т.д.
> Актуальную полную картину см. в `README.md`; разбор HUD/CAN — в `docs/hud-maneuvers.md` и
> `docs/can-bus.md`. Проброс в HUR (раздел 3, 8) в итоге не используется в активном
> пайплайне — см. `docs/hur-integration.md`.

> Рабочие заметки по исследованию. Приоритет созвездий: **GLONASS + GPS**
> (машина ездит не только в Испании).

## 1. Как реализован GPS в прошивке

Приём координат — **штатный нативный Android GNSS**, не кастом:
антенна → GNSS-модуль SoC (Autochips/MTK) → нативный HAL (`gps.default.so`)
→ Android `LocationManager` (`GPS_PROVIDER`) + `FusedLocation.apk`.

Штатные приложения ZH* в приёме координат **не участвуют**, делают только обвязку:
- **Навигация — через broadcast-протоколы** (AMap/AutoNavi `AUTONAVI_STANDARD_BROADCAST`,
  Карелайд/CLD, CarLife, LuoTe): принимают метаданные маршрута для приборки и
  приглушения музыки под голос. Координаты не трогают.
- **MCU (`zhmcucomm` HIDL) координат не передаёт**: есть скорость (CAN), угол руля,
  гироскоп (xyz), флаг `isGpsTimeSync` (часы) и статус сигнала — полей lat/lon нет.
- `MapBus.sendGpsSignalStatus()` шлёт в приборку лишь индикатор качества сигнала.

Вывод: качество позиционирования определяется железом + конфигом HAL
(`gps.conf`), а не этими апками. Нативный слой в дампе уровня APK отсутствует —
проверяется только на живом аппарате.

## 2. Почему работает плохо (гипотезы — проверить на аппарате)

1. **Созвездия.** Если HAL включает только GPS (без GLONASS) — точность низкая.
   Цель: убедиться, что GLONASS включён.
2. **AGPS/SUPL.** Недоступный/китайский SUPL или выключенный AGPS → очень долгий
   холодный старт (TTFF минутами), особенно без интернета у ГУ.
3. **Антенна.** Слабая/плохо расположенная GPS-антенна → низкий C/N0.
4. **Частота 1 Гц** без dead-reckoning → рывки позиции.

## 3. Проброс в HUR (Headunit Revived)

HUR открытый (open-headunit, пакет `com.andrerinas.headunitrevived`) и **умеет
форвардить GPS в Android Auto**:
- `location/GpsLocation.kt` читает `LocationManager.GPS_PROVIDER`.
- `aap/protocol/messages/LocationUpdateEvent.kt` + `proto/sensors.proto`
  (`LOCATION = 1 // Working`) — отправка координат телефону по **sensor-каналу AA**.
- Гейт — настройка **«GPS for Navigation»** + разрешение `ACCESS_FINE_LOCATION`.

Значит «совсем не пробрасывается» = одно из: настройка выключена / нет разрешения
локации у HUR / нет живого фикса в `GPS_PROVIDER` на ГУ.

### Интент-API HUR (контракт, полезно для опытов)
- `LocationUpdateIntent` — action `com.andrerinas.headunitrevived.LOCATION_UPDATE`,
  extra `android.location.LocationManager.KEY_LOCATION_CHANGED` = Parcelable `Location`.
  **Внешнее приложение может пушить координаты в HUR** → HUR отдаёт их в AA.
- `MediaKeyIntent` — `...ACTION_MEDIA_KEYPRESS`, extra `event` (KeyEvent). Более чистый
  канал для кнопок руля, чем наш текущий ACTION_MEDIA_BUTTON (на заметку по wheel-keys).
- `NavigationUpdateIntent` — `...NAVIGATION_UPDATE`: HUR раздаёт наружу навигацию
  из AA (Maps/Яндекс). Потенциал: вывести навигацию AA на штатную приборку GS8.
- `HeadUnitCommand` (`...ACTION_SET_SETTINGS` с JSON) — программно включить
  «GPS for Navigation», и `ACTION_REFRESH_SENSORS` — пере-отправить сенсоры.

## 4. Пути решения

- **Сначала простое:** в настройках HUR включить «GPS for Navigation», выдать HUR
  разрешение локации. Если на ГУ есть фикс — он поедет в AA.
- **Если фикс плохой/отсутствует:** это GNSS HAL/антенна/AGPS. Правка `gps.conf`
  (GLONASS+GPS, рабочий SUPL, AGPS) — требует root/remount, проверить доступ.
- **Обходной путь через наше приложение:** читать локацию из любого источника
  (штатный провайдер, USB-GPS, fused) и пушить в HUR `LocationUpdateIntent` —
  не завязываясь на то, что HUR сам прочитает `GPS_PROVIDER`.

## 5. Диагностика на аппарате (ADB)

    adb shell dumpsys location
    adb shell cat /vendor/etc/gps.conf 2>/dev/null; adb shell cat /system/etc/gps.conf
    adb shell getprop | grep -iE "gps|gnss|glonass|beidou|supl|location"
    adb shell settings get secure location_mode

`dumpsys location`: есть ли фикс, провайдеры, созвездия, кто запрашивает локацию
(в т.ч. HUR). `gps.conf`: SUPL/AGPS/созвездия.

## 6. План тестового приложения (GNSS-диагностика + фидер в HUR)

Расширяем тест-утилиту:
- Экран GNSS: фикс (lat/lon/acc), число спутников по созвездиям (GPS/GLONASS/…),
  C/N0, TTFF — через `LocationManager` + `GnssStatus.Callback`.
- Кнопка «Feed to HUR»: слать текущий `Location` в HUR `LocationUpdateIntent`.
- Так на живом аппарате увидим реальное качество GNSS и проверим проброс.

---

## 7. Результат эксперимента с созвездиями (2026-12-01, на аппарате)

**Итог: включить GLONASS на этом железе командой НЕЛЬЗЯ — аппаратное ограничение.**

Что установлено на живом ГУ (ADB, root):
- **Модуль — MediaTek MT3333**, NMEA на `/dev/ttyAT2` @115200. По умолчанию профиль
  **GPS + BeiDou** (талкеры `$GP`/`$BD`/`$GN`; в `$__GSA` system-ID 1=GPS и 4=BeiDou).
  GLONASS (`$GL`) и Galileo (`$GA`) — отсутствуют.
- **GNSS-HAL (`android.hardware.gnss@1.0-service-atc`) модуль не конфигурирует**:
  в бинарнике нет ни одной команды `$PMTK` и ни слова про созвездия — он только читает
  NMEA. Профиль «GPS+BeiDou» зашит в заводскую память самого модуля.
- Команда смены созвездий `$PMTK353,1,1,0,0,1*2A` (GPS+GLONASS+BeiDou) отправлена в порт
  корректно (байты сверены, CRLF) многократно — **эффекта ноль, ack `$PMTK001` нет**.
- Контрольный безобидный запрос версии `$PMTK605*31` — **ответа `$PMTK705` тоже нет**.
- **Чистый тест с эксклюзивным доступом** (кратковременно `stop gnss_service`, порт свободен,
  гонки чтения нет) — модуль **не ответил ни на одну команду**. Здоровый MT3333, принимающий
  команды, ответил бы на запрос версии мгновенно.

**Вывод:** командный вход модуля на этой магнитоле нефункционален (UART-TX к RX модуля не
разведён, либо приём хост-команд отключён в прошивке модуля). Рантайм-переключение созвездий
и запись конфигурации в модуль невозможны. Профиль **GPS + BeiDou — постоянный**.

Это рабочая связка: типовой фикс 7–8 спутников, HDOP ~1.3, точность ~2.4 м. GLONASS добавил бы
запас в «каменных джунглях», но на точность в обычных условиях влияет слабо.

> Поправка к разделам 1–2: гипотеза «включить GLONASS через HAL/gps.conf» закрыта —
> HAL модуль не настраивает, а сам модуль команды не принимает. Приоритет «GLONASS+GPS»
> из шапки на этом железе недостижим; фактически работает GPS+BeiDou.

---

## 8. Проброс GPS в HUR — выверено по коду и подтверждено на аппарате (2026-12-01)

Полная цепочка и контракты вынесены в `docs/hur-integration.md`, раздел 6. Кратко:

- Механизм встроен в HUR: `LOCATION_UPDATE → AapBroadcastReceiver → commManager.send(LocationUpdateEvent)`
  по sensor-каналу AA. Единственный гейт — настройка `gps-navigation` (`useGpsForNavigation`).
- Штатный путь (Путь A): `GpsLocation.kt` сам читает `GPS_PROVIDER` 1 Гц и форвардит в AA.
- Наш путь (Путь B, `feedToHur`): шлём `LocationUpdateIntent(location)` адресно на HUR — тот же приёмник.

**На аппарате всё зелёное:** HUR установлен, `ACCESS_FINE_LOCATION` granted, `gps-navigation=true`,
HUR активно читает GPS (1 Гц, foreground), фикс рабочий (GPS+BeiDou, ~2.4 м). Проброс настроен
корректно; остаётся сквозной тест навигации в живой сессии AA.

---

## 9. Почему навигация не видит GPS машины — найдено узкое место (2026-12-01, на аппарате)

Схема подключения: ГУ (HUR, «головное устройство») ← USB ← **AA-бокс AutoKit TBox Ultra**
(SoC SM6350 / Snapdragon 690, сборка SC162-V06.000.002), который и крутит Android Auto.
HUR `ACTION_QUERY_STATE`: `connected:true, wireless:false` (связь с боксом по USB).

Сняли verbose-логи HUR (`OPENHU`) при живой проекции:
```
V OPENHU: GpsLocation: fix received          ← 1 Гц, стабильно
I OPENHU: AapTransport: dropping sensor events, isAlive=true
         startedSensors=[]  droppedByType={1=246, 10=3}
```

**Вывод:**
- ГУ → HUR: GPS-фиксы приходят в HUR каждую секунду (ГУ и HUR полностью исправны).
- HUR → бокс: бокс **не подписан ни на один сенсор** (`startedSensors=[]`), поэтому HUR
  **выбрасывает** события локации: `droppedByType={1=246}` (тип 1 = LOCATION/GPS, 246 дропов).

Узкое место — **Android Auto на боксе не запрашивает GPS-сенсор машины.** Настройка бокса
«читать GPS с OEM» (включена + ребут бокса) этого не изменила — подписка так и не появилась.

Следствие для наших путей проброса:
- **Путь A (штатный) и Путь B (инъекция в HUR) оба бесполезны**, пока бокс не подпишется на
  сенсор: и то, и другое упирается в `startedSensors=[]` и выбрасывается на `AapTransport`.
- HUR/ГУ менять не нужно — они готовы отдавать GPS. Решение целиком на стороне бокса:
  заставить его AA запрашивать GPS машины, либо накормить локацией сам Android бокса
  (нужен доступ в бокс — ADB/root; по сети `.250:5555` не отдаёт, USB занят ГУ).

Замечание по топологии: при ребуте бокс поднимает хотспот каждый раз в НОВОЙ подсети
(видели 192.168.81 → .64 → .123), и у ГУ меняется IP — при переподключении уточнять адрес.

---

## 10. Разбор прошивки ГУ: GNSS-стек и созвездия, 2023≡2024 (2026-12-03, по дампам)

Источник: полные дампы разделов из `DUMP/GAC GS8 II.zip` — наша `DUMP_V3.1-20230925` и
прошлогодняя `DUMP_V3.1-20240831`. Анализ `vendor_a.bin`/`system_a.bin` через debugfs + strings.

**GNSS-стек — MediaTek mnld:**
- `/vendor/bin/mnld` + `/vendor/lib/libmnl.so`, сервис `/vendor/etc/init/mnld.rc`
  (стартует по `vendor.android.home.ready=1`).
- UART из `vendor/build.prop`: `persist.zh.gps.uart.port=/dev/ttyAT2`, `...baudrate=115200`.
- В mnld есть полноценное управление созвездиями: `CMD_SWITCH_CONSTELLATION`,
  флаги `gps_sat_en/glonass_sat_en/beidou_sat_en/galileo_sat_en`, маска
  `GNSS_MODE`/`sv_type`/`u1SearchGNSS`, «пользовательский» режим (`mode update, user=0x..`).
  Выбор созвездий держится в **NVRAM** (`gfns_nvram_load/save`, «read NVRAM ok») +
  рантайм `/data/vendor/gps/gps.conf` и `mnl.prop`.
- **Статического `gps.conf` в прошивке НЕТ** (ни в `vendor/etc`, ни в `system/etc`) —
  mnld генерит `/data/vendor/gps/gps.conf` на устройстве. Тот «конфиг с созвездиями»,
  что видели раньше, — рантайм-файл с живого ГУ, не из образа.

**2023 vs 2024: `mnld` и `libmnl.so` — байт-в-байт идентичны** (одинаковый md5), UART-пропы те же.
В 2024 добавили только CarPlay; GNSS-движок не менялся. **Переносить из прошлогодней нечего.**

**Согласование с разделом 7 (важно):** раздел 7 эмпирически показал, что сырой `$PMTK353`
в `/dev/ttyAT2` (даже при эксклюзивном доступе) не даёт ответа — командный вход чипа мёртв.
Прошивка же показывает, что ПРАВИЛЬНЫЙ путь смены созвездий — не сырой $PMTK, а через mnld
(его NVRAM / `CMD_SWITCH_CONSTELLATION`, UI = YGPS). Это **стоит попробовать на аппарате через
YGPS**: если активный драйвер — mnld, переключение может пройти там, где сырой $PMTK молчал.
Но если активен atc/zh-HAL (NMEA-ридер из раздела 7) и/или RX чипа физически не разведён —
YGPS тоже не поможет. **Исход неизвестен, проверяем на устройстве.**

## 11. A-GPS: есть, но, похоже, не кормится (2026-12-03, по дампам)

A-GPS в прошивке поддержан полноценно, обе разновидности:
- **Онлайн SUPL**: `SUPL_Enabled`, `SUPLSI_Enabled`, стек `mtk_agps`, NI (network-initiated), C2K.
- **Офлайн предсказанный альманах**: **EPO** (`EPO.DAT`, `EPO_GPS_3_*`, `EPO_GR_3_*` = GPS+GLONASS),
  **QEPO** (BeiDou), **BEE** (`MTK_Bee_Enable_BEE/BRDC`). Флаги `gps_epo_enable/period`, `wifi_epo_period`.

**НО работа зависит от рантайма и интернета:** жёстко прошитого SUPL-сервера и EPO-URL в бинарях
нет — берутся из `/data/vendor/gps/gps.conf`. Если сервер пуст/недоступен или у ГУ нет данных —
A-GPS номинально есть, но не работает → каждый старт «холодный» → мало спутников и долгий фикс.
У бокса 4G, поэтому его A-GPS реально работает (→ 50 спутников быстро).
**Это отдельная от созвездий и, возможно, более весомая причина отставания ГУ.**

Проверить на аппарате (read-only): есть ли `/data/vendor/gps/EPO.DAT` и его дата; что в
`gps.conf` (SUPL_HOST, EPO_ENABLE, период); есть ли у ГУ передача данных (модем Quectel, `ql-ril.conf`).

Идеи (с согласия — запись в /data): вручную подложить свежий `EPO.DAT` (скачать на ПК, запушить
в `/data/vendor/gps/`) → ускорит фикс без постоянного интернета. Либо дать ГУ интернет через
хотспот бокса (ГУ уже в его сети).

## 12. EngineerMode ГУ: вход и раздел GNSS (2026-12-03, по APK + Telegram)

**AtcEngineerMode** (`com.autochips.engineermode`, MTK) — где живёт GNSS-инструмент YGPS.
- **Вход без кода:** стартовая активити `com.autochips.engineermode.EngineerMode` помечена
  `exported=true` (фильтр MAIN) →
  `adb shell am start -n com.autochips.engineermode/.EngineerMode`
- Секрет-коды (приёмник `EngineerModeReceiver`, через `android.provider.Telephony.SECRET_CODE`):
  `3646633`, `3626270`, `3626271`. `am start` надёжнее.
- **Пароля на входе НЕТ.** Единственный пункт под паролем — `ClkQualityAtActivity`
  («Clock Quality AT», RF-калибровка); `createPasswordDialog/checkPassWord` используются только там.
  GNSS/YGPS — без пароля.
- **GNSS-раздел:** `Location Based Service → YGPS` — спутники в реальном времени, выбор созвездий
  (`SV_GLONASS`, `SV_BEIDOU`, «GNSS Band»), cold/warm/hot start. Включение созвездия = запись в
  NVRAM (изменение, делаем с согласия).

**Опыт Telegram-ветки «(ГУ без CarPlay) Приложения и мультимедиа»:**
- Обсуждают **GAC/YF-инженерку** (звук, язык, память сидений), код **`4567158`** (ОД-машины,
  база без AVNT; у части «не подходит» / поле только на 6 цифр). Про YGPS/созвездия/A-GPS
  **никто не пишет** — GNSS-меню там не трогают. Наша версия `V3.1-20230925` в ветке подтверждена.
- На прошивках с **AVNT** и CarPlay доступ в инженерку закрыт/изменён.
- Не путать: `4545` — инженерка **бокса** (не ГУ); `10110000` — инженерка **приборки**
  (Расход топлива → OK ×10); `9527` — порт сетевого ADB на новых прошивках ГУ (у нас работает `5555`).

## 13. GNSS-конфиг бокса (Qualcomm) — почему ловит 50+ (2026-12-03, по прошивке бокса)

Источник: `vendor.img` из `payload.bin` прошивки TBox Ultra (SM6350, Android 15),
файлы `/vendor/etc/`: `gps.conf`, `izat.conf`, `xtwifi.conf`, `flp.conf`, `sap.conf`.

**Железо — двухдиапазонный мультиконстелляционный приёмник.** В `gps.conf` блок `RF_LOSS_*`
перечисляет: `GPS` + `GPS_L5`, `GLO` (L/C/R), `BDS` + `BDS_B2A`, `GAL` + `GAL_E5`, `NAVIC`.
То есть L1 **и** L5/E5: GPS, ГЛОНАСС, BeiDou, Galileo, NavIC одновременно. Отсюда 50+ видимых.

**A-GPS реально работает (XTRA):**
- `NTP_SERVER=time.xtracloud.net`, `XTRA_CA_PATH=...`, демон **`xtra-daemon`** (izat.conf) —
  качает предсказанные орбиты (XTRA = Qualcomm-аналог MTK EPO) через 4G бокса.
- `CAPABILITIES=0x17` (MSA/MSB/scheduling), `AGPS_CONFIG_INJECT=1`.
- SUPL наготове (`SUPL_VER=0x10000`), `SUPL_HOST` берётся из carrier-config; XTRA — основной ассистанс.
- `NMEA_PROVIDER=0` (AP), `NMEA_REPORT_RATE=NHZ`.

**Сравнение с ГУ:**
| | Бокс (Qualcomm SM6350) | ГУ (MediaTek MT3333) |
|---|---|---|
| Диапазоны | L1 + L5/E5 (двухдиапазон) | только L1 |
| Созвездия | GPS+ГЛОНАСС+BeiDou+Galileo+NavIC | фактически GPS+BeiDou |
| A-GPS | XTRA по 4G — **работает** | EPO есть, но **не кормится** |
| Видимо/фикс | 50+/20-25 | ~7-13 |

**Вывод — почему бокс ловит 50+:** две независимые причины, обе про железо+ассистанс,
а не про «конфиг со списком спутников»:
1. Двухдиапазонный мультиконстелляционный чип vs однодиапазонный GPS+BeiDou.
2. Рабочий XTRA/A-GPS по 4G vs неработающий EPO на ГУ.

**Практический смысл для ГУ:**
- Догнать бокс по числу спутников нельзя — другой класс чипа (железо).
- Но бокс — живое доказательство ценности двух наших зацепок: (а) добавить созвездия через YGPS
  (если mnld-путь жив, §10); (б) **накормить EPO** на ГУ (ручной `EPO.DAT` или интернет через
  хотспот бокса, §11) — ускорит фикс и ранние спутники.
- Для самого моста навигации это некритично: фикс ГУ 2.1 м / 13 спутников уже с запасом.

## 14. Архитектура GNSS/модема — окончательно (2026-12-03, на аппарате + прошивка)

**«Модем» = внешний USB-свисток, НЕ GNSS.** `rild.rc`: `rild_dongle -l libatc-ril-e1750.so -- -d /dev/ttyUSB2`
— это RIL для **Huawei E1750** (3G USB-донгл, SIM внутри него). Сейчас не вставлен. Пропы
`rild.simcom.*` — мусорные остатки. GPS работает без донгла → **GNSS отдельный, онбордовый**
(NMEA на `/dev/ttyAT2`).

**GNSS-чип командо-глух — подтверждено на всех каналах:**
- `ttyAT0/ttyAT1` — `$PMTK605` → пусто; `ttyAT2` — вывод NMEA (§7); `ttyAT3` — бинарный DSP-поток; `ttyAT4` — BT.
- YGPS шлёт команды на `127.0.0.1:7000` → **`ECONNREFUSED`** (сокет не поднят; `socket_port=0`).
- `Chip version: UNKNOWN` в YGPS — **даже mnld не получает версию чипа.** Вход не предусмотрен.
- Вход в EngineerMode ГУ: `am start -n com.autochips.engineermode/.EngineerMode` (exported, без пароля;
  пароль только на `ClkQualityAtActivity` — RF-калибровка). GNSS-инструмент = отдельное приложение
  `com.autochips.ygps/.YgpsActivity`.

## 15. EPO/ассистанс: выключен конфигом — выключатель найден и открыт (2026-12-03)

**Гипотеза подтвердилась: EPO/SUPL/offload отключены настройкой, а не сломаны.** mnld читает
настройки из **файла `/data/vendor/gps/mnl.prop`** (не из пропа; `persist.vendor.radio.mnl.prop` — не то).
Файла нет → `[setting] load default value` → всё по нулям.

**Формат `mnl.prop` — текст `KEY=VALUE`.** Рабочий ключ: **`EPO_ENABLE=1`** → в логе
`EPO_Enabled: 1, BEE_Enabled: 1`. Полный набор ключей и смысл:
- `EPO_ENABLE` — вкл EPO (офлайн-ассистанс). `OFFLOAD_START` — host-based режим.
- `EPO_WIFI_TRIGGER` — триггер закачки по WiFi. `MNL2AGPS` — связь с agpsd (SUPL).
- `GPS_HOST` — это про ЛОГ (`.../connsyslog/gpshost`), **не сервер**. `AVAILIABLE_AGE` — макс. возраст
  ассистанса. `RTC_DRIFT`/`TIME_INTERVAL` — тайминг. `DBGLOG_FILE_MAX/FOLDER_MAX` — размеры лога.
- `EPO_priority` — только поле лога, файлом не задаётся (порядок по умолчанию).

**Почему EPO всё равно не работает — цепочка барьеров:**
1. **Авто-закачка мертва:** сервер EPO ставится HAL'ом (`hal_set_server hostname/port`), а atc-HAL
   **не реализует Xtra** (`GnssXtra interface not implemented`) → `hal2mnl set_server is NULL`.
   mnld качает через `curl_easy_download url:...`, но URL/сервер никто не выставляет.
2. **Ручной файл требует MD5:** mnld проверяет `EPO.DAT` против `EPO.MD5`
   (`EPO MD5 DAT both valid, no need download` ← цель; иначе `MD5 not valid, download`).
3. **Триггер гейтится daily-state:** проверка/использование EPO запускается HAL при старте GPS-сессии
   (`hal_start_gps_trigger_epo_download`) и раз в день (`First epo request today`, трекается в `/data`).
4. **Потолок:** даже если EPO загрузится — впрыск в чип идёт по мёртвому командному каналу.

**Наблюдаемость демона:** проп `debug.dbg2file` (+ возможно `debug.debug_nmea` и DBGLOG-ключи) →
лог `/data/vendor/gps/gpsdebug.log`. В одиночку `debug.dbg2file=1` лог не создал — нужны доп. условия.

**Текущее состояние устройства (оставлено для теста):**
- `/data/vendor/gps/mnl.prop` (EPO_ENABLE=1 и варианты), `EPO.DAT` (276480 Б, валиден ~30 дн),
  `EPO.MD5` (md5=24dc0d910841b1727ef5dcb692f37282). EPO_Enabled:1 держится через ребут.
- **Точка отката:** `D:\ClaudeADB_Shell\persistent_properties.bak`; откат —
  `setprop persist.vendor.radio.mnl.prop ''; rm -f /data/vendor/gps/EPO.*  /data/vendor/gps/mnl.prop`.

**План на следующий заход (B), подготовить дома:**
1. Завести debug-лог mnld как надо (подобрать набор `debug.*` + DBGLOG-ключей) → видеть решения по EPO.
2. Сбросить daily-state EPO (найти файл состояния в `/data`), чтобы mnld заново проверил наш `EPO.DAT`/`EPO.MD5`.
3. Форсировать триггер (старт чистой GPS-сессии) и поймать `EPO MD5 both valid` / `Gen:<hash>`.
4. Настоящий холодный старт (долгая стоянка) → замер TTFF с EPO vs без.
5. **Пересмотреть `mnl.prop` глубже:** дизассемблировать `mnl_utl_load_property` — точный формат/все поля,
   как задаётся `EPO_priority`, нет ли позиционных значений; проверить, какая именно строка-вариант сработала.
6. **Проверить настройки HAL** `android.hardware.gnss@1.0-service-atc`: есть ли у него свой конфиг/пропы,
   можно ли заставить его вызвать `hal_set_server` (выставить Xtra/EPO-сервер) — тогда авто-закачка оживёт
   (это снимет барьер №1 из раздела выше). Посмотреть `.rc`, строки HAL, связанные пропы.

## 16. B-подготовка дома (2026-12-03): HAL-тупик и OFFLOAD как обход

**HAL `android.hardware.gnss@1.0-service-atc` — минимальный шим.** `.rc` лишь chmod'ит `/dev/ttyAT2`
и запускает сервис. В бинаре нет ни Xtra, ни server, ни EPO — только чтение NMEA + сокет к mnld.
Чинить авто-сервер через HAL нечем (Xtra-HIDL не реализован).

**URL закачки EPO строится из `hal_set_server(hostname,port)`** — а он NULL (HAL не зовёт). Живой
URL-строки в mnld/libmnl нет. Функции: `curl_easy_download_epo`, `_mtknav_DAT/MD5`, `_quarter_epo/bdepo`.
→ Оживить авто-закачку = впрыснуть `set_server` в сокет mnld `@mtk_hal2mnl` (реверс протокола mtk_socket),
либо кормить EPO вручную (EPO.DAT+EPO.MD5, уже положено).

**Главная зацепка — OFFLOAD (host-based) режим = обход мёртвого чипа.**
`OFFLOAD_START=1` уже в `mnl.prop`. В offload mnld считает фикс НА ХОСТЕ из сырых измерений
(`ttyAT3` DSP) + EPO, не впрыскивая в чип. Строки: `MNL is offload/non-offload`,
`MNL_OFL_OPTION_ENALBE_OFFLOAD=0/1`, `OFFLOAD_STATUS:OFFLOAD_enabled:%d`, `SESSION_UPDATE: set offload mode`,
`[OFL]flp submit to host`. Если offload заведётся и возьмёт EPO host-side — выигрыш возможен в обход канала.

**Уточнённый план B (следующий заход, с компом):**
1. Проверить/форсировать OFFLOAD: лог `MNL is offload` + `OFFLOAD_enabled:1`. Если `non-offload` —
   подобрать ключ/условие (OFFLOAD_START уже =1; возможно нужен ещё флаг или offload_auto).
2. Завести debug-лог mnld (`debug.dbg2file` + доп. `debug.*`/DBGLOG — один проп не сработал) →
   `/data/vendor/gps/gpsdebug.log`.
3. Сбросить EPO daily-state (найти файл состояния закачки в `/data/vendor/gps/` или `/data`),
   форсировать свежую GPS-сессию → поймать `EPO MD5 DAT both valid` / `Gen:<hash>` (проверить формат EPO.MD5).
4. Если offload+EPO заработали — настоящий холодный старт, замер TTFF.
5. Дизассемблировать `mnl_utl_load_property` — точный формат mnl.prop и как задаётся `EPO_priority`.

## 17. Разбор по дампам 2023+2024 (2026-12-03) — ИСПРАВЛЯЕТ §15–16

ГЛАВНОЕ: EPO-сервер НЕ отсутствует — он ЗАШИТ в mnld. Offline-EPO авто-закачка архитектурно рабочая.
Источник данных: vendor_a.bin из DUMP_V3.1-20230925 (и -20240831); mnld вытащен debugfs, разобран strings/offset-кластеризацией.

### Q1 — откуда curl берёт адрес EPO
- mnld линкует libcurl.so/libssl.so; функции curl_easy_download_epo/_epo_DAT/_epo_MD5/_quarter_epo/_quarter_bdepo.
- ЗАШИТЫЕ хосты (offset 203737/203773): https://mepodownload.mediatek.com/ (GPS), https://mgepodownload.mediatek.com/ (GPS+ГЛОНАСС).
- URL = хост + имя файла: EPO_GPS_3_N.DAT / EPO_GR_3_N.DAT (N=1..10, кварталы) + соответствующие .MD5.
- hal_set_server=NULL относится к SUPL/realtime-AGPS (путь через HAL), НЕ к offline-EPO. Раньше их смешали — ошибка §16.
- Штатного gps.conf с XTRA_SERVER нет ни в vendor, ни в system — но для EPO он и не нужен.

### Q2 — ДВА конфига, выверенные ключи (кластеризация строк rodata)
/data/vendor/gps/gps.conf  (парсит epo_read_cust_config; UPPERCASE):
    EPO_ENABLE, DW_DAYS, EPO_WIFI_TRIGGER, RAW_DEBUG_MODE
/data/vendor/gps/mnl.prop  (get_prop/set_prop; формат KEY=value, разделитель только '=',
регистр важен, значение до первого пробела):
    EPO_enabled, SUPL_enabled, BEE_enabled, SUPLSI_enabled,
    EPO_priority, BEE_priority, SUPL_priority, AVAILIABLE_AGE, RTC_DRIFT, TIME_INTERVAL,
    GNSS_MODE, DBGLOG_FILE_MAX, DBGLOG_FOLDER_MAX,
    OFFLOAD_enabled, OFFLOAD_testMode, OFFLOAD_switchMode
НЕ ключи: OFFLOAD_START, MNL2AGPS, GPS_HOST (далеко от обоих блоков — имена сокет-команд/логов).
→ Offload включается OFFLOAD_enabled=1 (НЕ OFFLOAD_START). Файл offload-данных: /data/vendor/gps/mtkgps_ofl.dat.
→ EPO: в gps.conf ключ EPO_ENABLE, в mnl.prop ключ EPO_enabled (оба существуют, разные файлы).

### Q3 — сравнение 2023 vs 2024
mnld 2023 и 2024 БАЙТ-В-БАЙТ идентичны (md5 4a447a81a1e269470f2821fbd5a4d6a2). Штатного gps.conf
нет ни в vendor, ни в system обеих версий; новых созвездий/ключей в 2024 нет. Версии ничего не добавляют.

### Q4 — mnld+HAL (веб)
HAL↔mnld — абстрактные datagram-сокеты mtk_hal2mnl/mtk_mnl2hal. titan2-gnss: mnld сам читает EPO.DAT из
/data/vendor/gps/, скачивает внешний скрипт либо сам mnld. Исторический хост epodownload.mediatek.com (HTTP/FTP),
у нас — новее, mepodownload (HTTPS).

### Барьеры авто-закачки (все преодолимы)
1. EPO включён (EPO_ENABLE в gps.conf / EPO_enabled в mnl.prop).
2. Сеть (HU: MUSHCARWIFI, ping 8.8.8.8 ок) + HTTPS к mepodownload.mediatek.com.
3. Дневной гейт dl_state_date vs system_date — нужны верный date на HU и свежая GPS-сессия или wifi-триггер.
4. MD5-проверка (EPO.MD5 с сервера).

### План на след. заход (ВЫВЕРЕННЫЙ)
/data/vendor/gps/gps.conf:
    EPO_ENABLE=1
    EPO_WIFI_TRIGGER=1
    DW_DAYS=30
    RAW_DEBUG_MODE=0
/data/vendor/gps/mnl.prop:
    EPO_enabled=1
    SUPL_enabled=1
    OFFLOAD_enabled=1
    AVAILIABLE_AGE=14
    GNSS_MODE=2
Затем: верный date на HU + сеть; рестарт mnld с setprop debug.dbg2file 1; смотреть /data/vendor/gps/gpsdebug.log:
    "EPO MD5 not valid, download" → "curl_easy_download_epo" → "download epo file completed".
Если встроенная закачка пойдёт — EPO.DAT обновится сам, TTFF должен упасть.
Ручная подкладка EPO.DAT — фоллбэк, если сеть/гейт мешают.

## 18. Чип и путь к ГЛОНАСС (2026-12-03)

### Чип
GNSS-ядро — MediaTek combo MT6630 / MT6632 (строки в mnld: "MT6630 chip dection done, hw_ver/fw_ver",
"MT6630_E1/E2", "MT6632 chip dection done", "MT6632_E1"). Эти чипы МНОГОСИСТЕМНЫЕ:
GPS+ГЛОНАСС+BeiDou+Galileo+QZSS. → ГЛОНАСС/Galileo поддержаны ЖЕЛЕЗОМ; GPS+BeiDou-only — это конфиг, не предел чипа.
Типовое ограничение MT663x: одновременно GPS + до 2 доп. созвездий (GPS+ГЛОНАСС+BeiDou реально; +Galileo может не влезть).

### Механизм переключения (есть в mnld)
CMD_SWITCH_CONSTELLATION, GNSSOPMode: 0x%x, constellation=0x%x, gnss_mode_flag,
per-созвездийные флаги (gps_sat_en/glonass_sat_en/beidou_sat_en/galileo_sat_en, a_*),
MNLD_PMTK764 (agps_cap/aglonass_cap/abeidou_cap/agalileo_cap), обработка Glonass/Galileo sv.
mnld шлёт CMD_SWITCH_CONSTELLATION в ядро по СВОЕМУ каналу (libmnl↔чип), не через YGPS-сокет 7000.
GNSS_MODE (mnl.prop): 0:G+Gl, 1:G+B, 2:G+Gl+B, 6:G+Gl+B+Ga.

### Что дают ключи EPO+OFFLOAD (без GNSS_MODE) — реалистично
- EPO_enabled + авто-закачка: быстрый TTFF (холодный старт минуты→секунды) для тех созвездий, что УЖЕ ловятся (GPS+BeiDou).
- OFFLOAD_enabled: фикс считается на хосте (использует EPO как ассистанс) — устойчивее/точнее на слабом сигнале.
- EPO сам НЕ добавляет ГЛОНАСС: EPO_GR содержит ГЛОНАСС-эфемериды, но полезен лишь если ГЛОНАСС реально принимается.
→ Итог без GNSS_MODE: быстрее и стабильнее тот же GPS+BeiDou, не новое созвездие.

### ГЛОНАСС = отдельный рычаг GNSS_MODE=2 (условно достижим, тестируемо)
Включается только если GNSS_MODE=2 реально доходит до чипа (CMD_SWITCH_CONSTELLATION) И mnld управляет чипом.
ОТКРЫТЫЙ ВОПРОС: раньше "chip version UNKNOWN" — т.е. неясно, забонден ли mnld с чипом. Если да — свитч сработает.
Синергия: при GNSS_MODE=2 mnld качает EPO_GR (mgepodownload) с ГЛОНАСС-эфемеридами → ассист и для ГЛОНАСС.

### Поэтапный план
Этап 0 (диагностика): рестарт mnld с debug.dbg2file=1 → в gpsdebug.log искать
  "MT663x chip dection done, hw_ver/fw_ver" и "Get chip version value".
  Детект есть → mnld управляет чипом, свитч созвездий реален. Нет → сперва чинить бонд (connsys chipid/nvram/driver.ready).
Этап 1 (EPO+offload): gps.conf(EPO_ENABLE=1,EPO_WIFI_TRIGGER=1,DW_DAYS=30) + mnl.prop(EPO_enabled=1,
  SUPL_enabled=1,OFFLOAD_enabled=1,AVAILIABLE_AGE=14). Верная дата+сеть. Ждать "download epo file completed".
  Замерить TTFF и число спутников GPS+BeiDou.
Этап 2 (ГЛОНАСС): добавить GNSS_MODE=2, рестарт. Искать в логе
  "sent CMD_SWITCH_CONSTELLATION ... ret=0" и в NMEA/YGPS — появление $GL/$GN SV ГЛОНАСС.
  Есть ГЛОНАСС-спутники → позиционирование с ГЛОНАСС включилось. Нет → см. Этап 3.
Этап 3 (если свитч не взял): разобраться, почему chip version UNKNOWN — props connsys chipid,
  nvram_init, driver.ready; возможно ядро в автономном NMEA-режиме и mnld им не рулит.

## 19. Расширенный поиск: GNSS_MODE, mtkgps.dat, платформа (2026-12-03)

### GNSS_MODE — значения (enum MTK_GNSS_CONFIGURATION)
0:G+Gl  1:G+B  2:G+Gl+B  3:G  4:B  5:Gl  6:G+Gl+B+Ga

### КЛЮЧЕВОЕ (веб, CSDN MTK debug guides)
- Для MT6630 ЗАВОДСКОЙ дефолт = GPS+ГЛОНАСС+BeiDou. Наш ГУ принудительно отдаёт только G+B →
  включение ГЛОНАСС = ВОЗВРАТ к родному дефолту чипа, а не экзотика.
- MT6630 тянет три созвездия ОДНОВРЕМЕННО (в отличие от MT3332/MT6625L, где G+Gl+B одновременно нельзя).
- Galileo софтом этого поколения НЕ поддерживается → цель = GNSS_MODE=2 (G+Gl+B), не 6.
- КРИТИЧНО: после смены GNSS_MODE нужно СБРОСИТЬ кэш /data/vendor/gps/mtkgps.dat (мы его ПЕРЕИМЕНОВЫВАЕМ в .bak, не удаляем),
  иначе смена режима не применится. (Строка mtkgps.dat есть в нашем mnld — путь совпадает.)
- Применяется через mnld на старте (он пишет mtkgps.dat под новый режим) — по своему каналу, внешний AT/YGPS не нужен.

### Внешнее подтверждение платформы
Проект LibreHU (github android_kernel_autochips_ac8257_4.9): та же платформа Autochips, комбо-чип MT6631,
GPS работает «±4 м, 21 спутник (GPS, GLONASS, Galileo, BeiDou)». То есть на этом семействе ГУ ГЛОНАСС реально работает.
Полезно как референс (ветка connectivity-builtin, docs/CONNECTIVITY.md).

### Централизованное управление в прошивке
- /bin/lbs_hidl_service + vendor.autochips.hardware.lbs@1.0 — Autochips LBS HAL: мост meta/logger/debug/nlp ↔ mnld
  (hidlMeta2Mnld, atc_meta2mnld, /dev/socket/agpsd2/3). Это обвязка, не прямой переключатель созвездий.
- WMT/STP-лончера в vendor/bin и vendor/etc НЕТ → connectivity (бринг-ап комбо-чипа) встроен в ядро.

### Стадия 2 (ГЛОНАСС) — уточнённая
mnl.prop: добавить GNSS_MODE=2; затем mv /data/vendor/gps/mtkgps.dat mtkgps.dat.bak; reboot.
Ждать в NMEA/YGPS спутники $GL/$GN (ГЛОНАСС). Откат: удалить mnl.prop + вернуть mtkgps.dat из .bak + reboot (скрипт gnss_restore.sh).
Риск: минимальный — mtkgps.dat не удаляем, а переименовываем; откат возвращает оригинал.

## 20. РАЗВОРОТ по живому устройству (2026-12-04): mnld НЕ в тракте GPS

Диагностика на живом ГУ (adb root, LUOTE_A60) перевернула модель §15–19:
- /dev/ttyAT2 (NMEA) держит ЗАКРЫТЫЙ Autochips HAL `android.hardware.gnss@1.0-service-atc` (pid 1886) —
  он напрямую читает NMEA и кормит Android-локацию.
- mnld простаивает (futex_wait), ttyAT2 НЕ держит. Он читает mnl.prop (EPO_Enabled:1 в логе), но в живом
  тракте GPS не участвует → EPO/OFFLOAD/GNSS_MODE в mnl.prop НА ЭТОТ GPS НЕ ВЛИЯЮТ.
- UART-карта вендора (persist.zh.*.uart): ttyAT0=debug, ttyAT1=dvr, ttyAT2=gps@115200, ttyAT3=mcu@38400 (MCU
  машины, не DSP GPS), ttyAT4=bt. GPS — простой NMEA-модуль на ttyAT2, второго канала нет.
- atc-HAL строки: только setGlonassPositioningProtocol (AGPS-протокол, не enable) и A_GLONASS_POS_PROTOCOL_SELECT=.
  НИ ОДНОЙ строки PMTK/PCAS/PUBX/PSTM/AT+ → HAL команды созвездий модулю не шлёт, только читает NMEA.
- Состояние GPS сейчас: фикс есть, satellites=11, maxCn0=44 (Москва). GPS+BeiDou.
- Проект: persist.zh.project.name=LUOTE_A60, buildver LUOTE_A60_. rild.simcom.gps=1 (косвенно — модуль SIMCom-класса?).

ВЫВОД: GPS приёмник — фикс-NMEA модуль, читаемый закрытым atc-HAL; mnld и весь MTK-EPO/offload стек вне тракта.
Программного рычага для ГЛОНАСС в доступных местах нет. ГЛОНАСС софтом, скорее всего, не поднять.

Единственный оставшийся шаг (обратимый, с согласия): опознать модуль — stop gnss_service → cat /dev/ttyAT2
~10с (talkers + баннер чипсета) → start gnss_service. Если SIMCom-класса — возможна AT-команда созвездий через
модемный канал; если безымянный фикс-модуль — тупик.
Прочее (EPO/offload/GNSS_MODE) — снято как неприменимое к этому тракту.

## 21. Сниф ttyAT2 (2026-12-04): что реально выдаёт модуль

Метод: stop gnss_service (HAL отпустил порт, живых HAL-процессов 0) → timeout 10 cat /dev/ttyAT2 → start gnss_service.
Сервис корректно вернулся (running). Снято 6519 байт.

### Созвездия — ТОЛЬКО GPS + BeiDou
Talkers: $GPGSV(36) $GPGSA(9) $BDGSV(18) $BDGSA(9) $GNGGA(10) $GNRMC(9) $GNZDA(9).
$GLGSV / $GLGSA (ГЛОНАСС) и $GAGSV (Galileo) — ОТСУТСТВУЮТ ПОЛНОСТЬЮ.
В видимости: 13 GPS, 8 BeiDou. В фиксе 11: GPS 18,29,05,23,20,15,21 (7) + BeiDou 30,09,06,27 (4).
HDOP 1.18, alt 152.3 м, позиция 5547.041N 03744.547E. Качество приёма нормальное (Cn0 до 43).

### Баннера/проприетарных строк НЕТ
Ни $PMTK, ни $PCAS, ни $PUBX, ни TXT/VER/CHIP/MODEL. Модуль молчит о себе → по потоку чипсет не опознать.
Косвенно: BeiDou под префиксом $BD (не $GB) + system ID 4 в $BDGSA → легаси-конвенция MTK / китайских чипсетов.

### Что это открывает
Порт ttyAT2 МОЖНО штатно освободить (stop gnss_service) и писать в него. Это единственный оставшийся путь
к ГЛОНАСС: послать модулю документированные команды выбора созвездий и смотреть ACK + появление $GLGSV.
Кандидаты: $PMTK353 (GPS/GLONASS/Galileo/BeiDou), $PCAS04 (CASIC/Allystar, битовая маска 1=GPS,2=BDS,4=GLO).
ПРАВИЛО БЕЗОПАСНОСТИ для этого шага: НЕ посылать команды сохранения во флеш, factory reset и прошивочные —
только выбор созвездий (RAM-конфиг, сбрасывается выключением питания). Требуется явное согласие пользователя.

## 22. МОДУЛЬ ОПОЗНАН: Unicore UM220 (2026-12-04)

### Идентификация
В logcat HAL пишет под тегом `um220_gps` (SELinux-аудиты процесса hal_gnss_atc, path=/dev/ttyAT2).
→ Приёмник = **Unicore Communications UM220** (SoC UFirebird), НЕ MediaTek.
Это объясняет всё: префикс $BD (NMEA h30, расширение BeiDou), отсутствие ГЛОНАСС, молчание на $PMTK.

### Путь mnld закрыт КАТЕГОРИЧЕСКИ
- mnld — демон MediaTek; приёмник Unicore он в принципе не обслуживает. В vendor-образе это наследство.
- Эмпирика (Step A): fd у mnld — только /dev/null, eventpoll и сокеты, НИ ОДНОГО tty;
  CPU time = 00:00:00 (ни такта с загрузки); wchan=futex_wait_queue_me.
- Его сокеты (@mtk_hal2mnl, @mnld_main_socket, @mnld_epo_download_socket, @flp_to_mnl, @gfc_to_mnl …)
  висят в listen БЕЗ подключений; сокеты HAL — другие inode → HAL к mnld НЕ подключён.
- HAL логирует: GnssXtra / AGnss / AGnssRil / GnssMeasurement / GnssConfiguration / GnssNi / GnssDebug /
  GnssGeofencing / GnssBatching — ВСЕ "not implemented by HAL". Реализован только голый IGnss.
→ EPO/SUPL/OFFLOAD/GNSS_MODE через mnl.prop на этот GPS повлиять не могут физически.

### Командный набор UM220 (Unicore UFirebird) — то, что реально применимо
- `$CFGSYS` без параметров — ЧТЕНИЕ текущей конфигурации созвездий (приёмник отвечает сообщением CFGSYS).
  Это ЗАПРОС, конфигурацию не меняет.
- `$CFGSYS,<sysMask>` (hex, напр. H11) — установка созвездий; приёмник при этом автоматически перезагружается.
- `$CFGNMEA,<ver>` — версия NMEA (h30 = расширенный BeiDou, что у нас; h41 даёт $GBGSA).
- `$CFGSAVE` — сохранение в флеш. БЕЗ него изменения живут только в RAM и сбрасываются при выключении питания.
  → Безопасный тест: слать $CFGSYS без $CFGSAVE; откат = снять питание/ребут.

### КРИТИЧНОЕ ограничение UM220 по ГЛОНАСС
Документация серии UM220(-INS): «The BDS system cannot run in parallel with the GLONASS system».
→ На этом приёмнике ГЛОНАСС не ДОБАВЛЯЕТСЯ к BeiDou, а ЗАМЕНЯЕТ его: будет либо GPS+BDS, либо GPS+ГЛОНАСС.
Сейчас BeiDou даёт 4 из 11 спутников фикса и над РФ/Азией работает отлично → размен BDS→ГЛОНАСС
скорее нейтрален или даже в минус. Выигрыш был бы только от GPS+BDS+ГЛОНАСС одновременно, а это невозможно.

## 23. ФИНАЛ пути mnld + на плате ДВА чипа (2026-12-04, Step B)

Проверено на живой системе: положили корректные /data/vendor/gps/mnl.prop и gps.conf, перезапустили только mnld.

### Конфиг применился — формат подтверждён
`mnl_utl_load_property: [setting] reading from /data/vendor/gps/mnl.prop`
`EPO_Enabled: 1, BEE_Enabled: 1, SUPL_Enabled: 1` (SUPL было 0 → стало 1 от нашего SUPL_enabled=1)
`AVAILIABLE_AGE: 14` (от нашего AVAILIABLE_AGE=14)
→ Ключи и формат KEY=value, выведенные из дампа (§17/§22), ВЕРНЫ. Анализ прошивки подтверждён эмпирикой.
Примечание: GNSS_MODE в дампе load_property не эхоится — подтвердить его приём по логу нельзя.
`mnl_init: MNLD can support offload/non-offload, ver=OFL_VER_2016.11.01-01` — offload в принципе есть.

### На плате ДВА чипа
`mnld_uti: chip_detector: combo_chip_id is 0x6630` → MT6630 (combo WiFi/BT/FM/GPS) физически присутствует,
но используется для WiFi/BT. Навигационный приёмник — ОТДЕЛЬНЫЙ Unicore UM220 на /dev/ttyAT2 (§22).

### ДВЕ точки, где mnld упирается насмерть
1. `thread_emi_download: open_port: Unable to open /dev/gps_emi`
   → нет узла загрузки прошивки в GPS-ядро MT6630; GPS-часть комбо-чипа НЕ подключена (нет драйвера/ноды,
   антенна, судя по всему, на неё не разведена).
2. `safe_sendto() failed path=[atc_mnl2hal] ret=-1 reason=[Connection refused]`
   → mnld пытается отдать данные в HAL, HAL его НЕ слушает.
Плюс mnld биндит свои сокеты (mnld_gps_control_socket, mnld_epo_download_socket, mtk_hal2mnl,
mnld_main_socket) и остаётся без клиентов.

### ВЕРДИКТ
Путь mnld закрыт эмпирически и с конкретными причинами, а не по предположению.
mnld парсит конфиг, инициализируется, детектит MT6630 — но GPS-железа у него нет и его выход никуда не идёт.
EPO/SUPL/OFFLOAD/GNSS_MODE через mnl.prop на навигацию ГУ повлиять не могут.
ГЛОНАСС через MT6630 недостижим (нет /dev/gps_emi и разводки), через UM220 — только РАЗМЕНОМ на BeiDou (§22).
Рекомендация: /data/vendor/gps/{mnl.prop,gps.conf} вернуть к стоку (удалить) — пользы ноль,
а mnld с ними начинает крутить потоки и попытки закачки EPO впустую.

## 24. ВЕРДИКТ по UM220: модуль неконфигурируем (2026-12-04)

### Что проверено (чистый эксперимент)
Порт ttyAT2 освобождали штатно (stop gnss_service, живых HAL=0), сервис возвращался всегда.
1) Подбор скорости перебором: baud=9600 → 20 валидных NMEA-строк; 115200 / 38400 / 57600 → 0 строк (мусор).
   → РЕАЛЬНАЯ скорость линии = 9600. Пропс persist.zh.gps.uart.baudrate=115200 действительности НЕ соответствует.
2) Запросы $PDTINFO*4E и $CFGSYS*1B отправлены НА ПРАВИЛЬНОЙ скорости (9600) и на 115200 — ответа НЕТ.
   Ранее те же запросы без чексумм — тоже без ответа. Код возврата записи в порт везде rc=0.

### Вывод
Чтение корректно, запись проходит, модуль команды НЕ принимает. Вместе с тем, что:
- в atc-HAL нет ни одной строки команд модулю (ни PMTK/PCAS/PUBX/CFG) — он только читает NMEA;
- модуль не выдаёт ни баннера, ни проприетарных сообщений;
→ линия TX процессор→модуль, скорее всего, НЕ РАЗВЕДЕНА (либо вход команд отключён на производстве).
UM220 на этом ГУ НЕКОНФИГУРИРУЕМ: ни Galileo (H11), ни ГЛОНАСС, ни 5 Гц, ни AGNSS задать нечем.

### Побочный важный вывод: 1 Гц — потолок железа
На 9600 поток (4×GSV + 2×GSA + GGA + RMC + ZDA) ≈ 700-900 байт/с при пропускной способности ~960 байт/с.
Порт уже почти заполнен на 1 Гц → поднять частоту обновления невозможно даже теоретически без смены скорости,
а сменить её нечем (нет командного канала).

### Текущее фактическое качество GPS ГУ (для справки)
Фикс стабильный: 11 спутников в решении (7 GPS + 4 BeiDou), в видимости 13 GPS + 8 BeiDou,
HDOP 1.18, maxCn0 44, meanCn0 36. Это РАБОЧЕЕ качество для дорожной навигации, не «слабый» приём.

### Итог по направлению
Софтовые пути улучшения внутреннего GPS ГУ исчерпаны полностью (mnld §23, UM220 §24).
Остаются только физические: антенна GPS ГУ (качество/размещение/земляная плоскость) —
и архитектурный: кормить бокс координатами от ГУ через наш UDP-мост (проект GS8-Nav-TBox),
что и позволяет увезти бокс от неба. Качество ГУ-фикса для этого достаточно.

## 25. ОКОНЧАТЕЛЬНЫЙ состав железа и закрытие темы (2026-12-04)

### Реальное железо ГУ (по lsmod на живой системе)
Загружены: adc_keys, input_polldev, pcie_atc, msi_atc, cpufreq_dt, **8821cs (3.2 МБ)**, sdhci_sd,
mve_base/mve_rsrc (видео), auddsp.
→ WiFi/BT = **Realtek RTL8821CS**. НИ ОДНОГО модуля MTK STP/WMT/GPS не загружено.
→ /dev/stpgps, /dev/gps_emi, /dev/stpwmt отсутствуют; /proc/driver = только rtc, thermal.
→ Вывод: **MT6630 на плате НЕТ**. Строка mnld «combo_chip_id is 0x6630» — фолбэк-константа,
   а не реальная детекция. mtk_stp_gps.ko / mtk_stp_wmt.ko в /vendor/lib/modules — наследство
   референсного BSP Autochips, не используются.

### Итоговый состав навигации
- Приёмник: Unicore UM220, GPS L1 + BeiDou B1, NMEA на /dev/ttyAT2, РЕАЛЬНАЯ скорость 9600.
- Драйвер: um220_* в /vendor/lib64/hw/gps.default.so, обёртка android.hardware.gnss@1.0-impl-atc.so.
- Драйвер универсальный: умеет /sys/gps_ctrl/beidou_on, свойства ro.hardware.gps.dev и
  um220.gps.hookspath (хуки start/stop из каталога), но на НАШЕЙ плате:
  /sys/gps_ctrl отсутствует, оба свойства не выставлены, /system/etc/gps нет.
- В dtb_a/dtbo_a GPS-узлов нет вовсе → GPIO управления созвездиями на плате не разведено.
- Командный вход модуля не отвечает (проверено на верной скорости 9600, с чексуммами и без).

### ВЕРДИКТ (окончательный)
GNSS головного устройства НЕ изменяем программно — ни созвездия, ни частота, ни ассистанс.
Все пути проверены и закрыты с доказательствами: mnld (§23), UM220-UART (§24), sysfs/хуки/DTB/модули (§25).
Фактическое качество: 11 спутников в фиксе (7 GPS + 4 BDS), HDOP 1.18, maxCn0 44 — рабочая дорожная навигация.

### Что реально ведёт к цели «увезти бокс от неба»
1. UDP-мост GS8-Nav-TBox: ГУ отдаёт свои координаты, бокс подставляет их как mock-location.
   Качества ГУ-фикса для дорожной навигации достаточно. Остался один шаг — назначить приложение
   источником mock-локаций на боксе (ранее setMock падал с SecurityException, см. v0.4/v0.5 приложения).
2. Физика: внешняя активная GPS-антенна ГУ с нормальной землёй/размещением — поднимает число спутников и Cn0.
3. Проверить, есть ли у бокса разъём внешней GPS-антенны — тогда бокс прячется, а антенна уходит к стеклу.

## 26. ПОЧЕМУ read-only и какой именно модуль (2026-12-04) — закрытие вопроса

### Разгадка «странной» схемы: у модуля ДВА порта с разными ролями
Документация UM220-III N: два UART, LVTTL, 4800–115200, по умолчанию 9600.
- UART1 — служебный: конфигурация и ОБНОВЛЕНИЕ ПРОШИВКИ. При обычном старте в течение 1 с после снятия
  сброса на входном пине UART1 должен держаться постоянный высокий уровень (иначе модуль уходит в режим апдейта).
- UART2 — «поддерживает только передачу данных, не поддерживает обновление прошивки, оставлен как резервный».
→ К процессору ГУ разведён порт ДАННЫХ (наш ttyAT2). Завод настроил модуль через UART1 (стенд/тестпады)
  и записал конфигурацию во внутреннюю флеш модуля командой CFGSAVE — она держится без участия ГУ.
→ Поэтому чтение NMEA работает идеально, а на команды ответа нет: порт по проекту их не принимает.
  Это нормальная автомобильная практика, а не дефект интеграции.

### Идентификация варианта: почти наверняка UM220-III N
Совпадает всё: двухсистемный GPS L1 + BeiDou B1 (ровно два частотных канала), скорость по умолчанию 9600,
темп 1 Гц, холодный старт ~32 с. У нас: только $GP и $BD, 9600, 1 Гц, ни $GL, ни $GA.
(Для сравнения: UM220-IV NV / UM220-INS — четвёртое поколение на UC6226 с GLONASS G1 и Galileo E1,
 у них режим по умолчанию GPS+BDS+Galileo+SBAS+QZSS. У нас этого режима нет → у нас НЕ та серия.)

### ГЛАВНЫЙ ВЫВОД
ГЛОНАСС и Galileo в нашем модуле НЕ отключены — их в нём ФИЗИЧЕСКИ НЕТ.
Это выбор железа (самый дешёвый двухсистемный модуль), а не программный замок.
Поэтому ни $CFGSYS,H11, ни GNSS_MODE, ни sysfs в принципе не могли сработать — включать нечего.
QZSS при этом работает: в $GPGSV проскакивает спутник с ID 193 (диапазон QZSS 193–197).

### Что из драйвера остаётся в запасе как инструмент
Единственная реально вкомпилированная точка расширения в gps.default.so:
свойство `um220.gps.hookspath` → драйвер через system() исполняет скрипт `start` из указанного каталога
при старте GPS (строки: um220_run_hook, "execute hook \"%s\" = %d", "um220.gps.hookspath property is not set",
дефолт /system/etc/gps, импорт system()). Конфиг-файла со стартовыми командами (как в uDriver от Unicore)
в НАШЕМ бинаре НЕТ — вариант урезанный. Хук полезен, если понадобится выполнять что-то в момент старта GPS,
но созвездия им не изменить.
Прочее: ro.hardware.gps.dev / ro.kernel.android.gps (имя порта, у нас пусто → фолбэк на зашитое ttyAT2),
/sys/gps_ctrl/beidou_on (на нашей плате отсутствует).

## 27. МОСТ РАБОТАЕТ (2026-12-04) — цель достигнута

### Что было сломано
`setMock()` падал на Android 15 (бокс) с
`java.lang.IllegalArgumentException: powerUsage is out of range of [1, 3] (too low)`.
Причина: в `addTestProvider(...)` передавались НЕВАЛИДНЫЕ аргументы — `powerRequirement = 0` (допустимо 1..3)
и `accuracy = 5` (допустимо 1=FINE, 2=COARSE). На Android 12+ проверка строгая.
Разрешения были НИ ПРИ ЧЁМ: mock-приложение было назначено корректно (иначе был бы SecurityException).
В v0.3 это маскировалось ложным PASS: причина выставлялась безусловно, без учёта реального отказа.

### Исправление (v0.6)
- `addTestProvider(..., true, true, true, 1, 1)` — POWER_LOW + ACCURACY_FINE;
- перед добавлением снимается «залипший» тест-провайдер (`removeTestProvider` в try);
- честный текст: при отказе не из-за разрешений выводится `MOCK не включился: <ошибка>`.

### Подтверждение работы (живой тест в машине)
На боксе: `режим: >>> MOCK (отдаём GPS машины)`, `причина: машина здорова -> MOCK`, ошибок нет.
Системный фикс бокса стал РАВЕН фиду с ГУ: `машина: 55.78406, 37.74241` и
`последний фикс (gps): 55.784058, 37.742414 точн 1.2 м` (точность совпала с точностью фида).
До подмены собственный фикс бокса был 55.784023, 37.742398 точн 5.1 м.
Контрольный тест кнопкой «ТЕСТ: сдвиг +1 км» — позиция на боксе уехала на километр к северу и вернулась.
→ Подмена системной локации бокса координатами ГУ ПОДТВЕРЖДЕНА.

### Эксплуатация
- Источник на ГУ должен работать постоянно; в v0.6 есть foreground-сервис, с экрана приложения уходить можно.
- Порт моста UDP 50505, рассылка широковещательная + адресно (кнопка «Авто-IP (шлюз)»).
- Качество фида с ГУ: точн ~1.2 м, 14 спутников, возраст пакета ~20-250 мс — для дорожной навигации достаточно.
- Теперь бокс не зависит от своего приёмника, пока работает мост → его можно убрать от неба.

### Что доделать для удобства (идея v0.7)
Автозапуск после включения: BOOT_COMPLETED на обеих сторонах + автоматический старт источника на ГУ
и приёмника на боксе, чтобы не нажимать кнопки после каждого пуска машины.

## 28. Запись фикса ГУ в x7_gps без root, демон необязателен (NavTBox 3.42)
Фикс ГУ попадает в gps-провайдер бокса через абстрактный сокет `@x7_gps` (sdgps HAL). NavTBox пишет туда сам (`NmeaDirect`), **root для этого не нужен**: проба 2026-12-22 подтвердила connect и запись под uid приложения (SELinux на боксе Permissive). Необязательный root-демон gpsbridge (docs/gpsbridge) остаётся: с ним скорость на ходу ровнее, приложение само его замечает. Подробности: docs/nmea-bridge.md.

### Связь ГУ и бокса не зависит от фикса GNSS (3.43)
- Служебный пакет GS1 уходит с ГУ раз в 4 с и без фикса. Бокс считает связь «Есть» по свежему GS1 или GB2; баннер на ГУ показывает «На бокс шлём состояние, ждём фикс GNSS».
- Шлюз Wi-Fi (он же IP бокса) на ГУ перепроверяется каждые ~16 с: если бокс сменил подсеть, адрес обновится сам.
- Холодный старт GNSS: один раз через 20 с после старта просим время и XTRA (без переподписки), следующий перезапуск не раньше чем через 5 минут без первого фикса; после первого фикса сторожевой работает как раньше (15 с, не чаще раза в 90 с). В logcat тег NavTBox.Svc строки `coldstart:` (запуск, первые спутники, первый фикс).
