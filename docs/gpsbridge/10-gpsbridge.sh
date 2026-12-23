#!/system/bin/sh
# Magisk service.d: мост NMEA (ГУ -> @x7_gps). Молчит без данных (UDP 127.0.0.1:50506).
# Выключить без удаления: touch /data/local/tmp/nmeabridge.off
# Удалить: rm /data/adb/service.d/10-gpsbridge.sh; rm -r /data/adb/gpsbridge; killall gpsbridge
BIN=/data/adb/gpsbridge/gpsbridge
[ -x "$BIN" ] || exit 0
pidof gpsbridge >/dev/null 2>&1 && exit 0
nohup "$BIN" >/data/local/tmp/gpsbridge.log 2>&1 &
