# Необязательный root-демон gpsbridge (бокс)

**Root для моста x7_gps не нужен.** Начиная с 3.35 NavTBox на боксе сам пишет NMEA в абстрактный сокет `@x7_gps` (класс `NmeaDirect`). Этого достаточно, чтобы координаты и скорость машины шли в Yango и «Стрелку» (источник «x7_gps»).

Если на боксе есть root (Magisk), можно поставить демон: NavTBox сам его замечает (занят UDP 127.0.0.1:50506) и отдаёт фикс ему. Демон главный и пишет в `@x7_gps` ровным шагом 1 Гц с собственным таймером, поэтому скорость на ходу идёт ровнее, чем при прямой записи из приложения (по наблюдению в машине 2026-12-23; у прямой записи шаг иногда «плавает»: повторы и паузы до 1,5 с).

Файлы:
- `gpsbridge-arm64`: статический бинарник arm64 (md5 `985ced48296ecdc5adad1a82209b0203`)
- `gpsbridge.c`: исходник (`clang --target=aarch64-linux-gnu -static -O2`, без зависимостей)
- `10-gpsbridge.sh`: автозапуск для Magisk `service.d`

## Установка (root, бокс)
    adb push gpsbridge-arm64 /data/local/tmp/gpsbridge
    adb push 10-gpsbridge.sh /data/local/tmp/10-gpsbridge.sh
    adb shell "mkdir -p /data/adb/gpsbridge /data/adb/service.d && cp /data/local/tmp/gpsbridge /data/adb/gpsbridge/gpsbridge && cp /data/local/tmp/10-gpsbridge.sh /data/adb/service.d/10-gpsbridge.sh && chmod 755 /data/adb/gpsbridge/gpsbridge /data/adb/service.d/10-gpsbridge.sh && sh /data/adb/service.d/10-gpsbridge.sh"
Проверка: `pidof gpsbridge`; в NavTBox (бокс, Отладка → «Мост x7_gps») путь «через root-демон gpsbridge (UDP, он главный)».

## Выключить без удаления
    adb shell "touch /data/local/tmp/nmeabridge.off"   # демон молчит; но порт занят, и приложение всё равно шлёт ему
Чтобы вернуться к прямой записи, удалите демон полностью:

## Удалить
    adb shell "rm -f /data/adb/service.d/10-gpsbridge.sh; killall gpsbridge; rm -rf /data/adb/gpsbridge /data/local/tmp/gpsbridge.log /data/local/tmp/nmeabridge.off"

Источник «x7_gps» (бокс, Настройки → Координаты) в обоих случаях требует «Источник GPS» = Original vehicle GPS в настройках бокса.
