/*
 * gpsbridge: UDP(fix) -> NMEA(GGA+RMC) -> abstract unix socket @x7_gps (sdgps HAL).
 * Input (UDP 127.0.0.1:50506, one text line per datagram, ASCII):
 *   lat,lon,speed_ms,bearing_deg,acc_m,sats,utc_ms
 *   e.g. 55.713193,37.569620,0.96,93.0,2.0,16,1766272000000
 * Output: while the last fix is fresh (<STALE_MS) and valid, 1 Hz GGA+RMC.
 * Stale/lost: stays silent (sdgps stops reporting a fix after 10 s, Android falls back to network).
 * Flag file /data/local/tmp/nmeabridge.off disables writing without stopping the process.
 * Usage: gpsbridge [-u udp_port] [-s unix_socket_path] [-f off_flag_path] [-v]
 */
#include <stddef.h>
#include <errno.h>
#include <math.h>
#include <poll.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <arpa/inet.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <sys/un.h>

#define STALE_MS 3000
#define MAX_ACC_M 25.0
#define MIN_SATS 4

struct fix { double lat, lon, spd, brg, acc; int sats; long long utc_ms; long long rx_ms; int valid; };

static long long mono_ms(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec * 1000LL + t.tv_nsec / 1000000; }

static int parse_fix(const char *line, struct fix *f, long long now) {
    double lat, lon, spd, brg, acc; int sats; long long utc;
    if (sscanf(line, "%lf,%lf,%lf,%lf,%lf,%d,%lld", &lat, &lon, &spd, &brg, &acc, &sats, &utc) != 7) return 0;
    if (fabs(lat) > 90 || fabs(lon) > 180 || (lat == 0 && lon == 0)) return 0;
    f->lat = lat; f->lon = lon; f->spd = spd < 0 ? 0 : spd; f->brg = fmod(brg < 0 ? brg + 360 : brg, 360);
    f->acc = acc; f->sats = sats; f->utc_ms = utc; f->rx_ms = now; f->valid = 1;
    return 1;
}

static int checksum(const char *s) { int c = 0; for (s++; *s && *s != '*'; s++) c ^= (unsigned char)*s; return c; }

static void ddmm(double v, int lat, char *out, size_t n, char *hemi) {
    *hemi = lat ? (v >= 0 ? 'N' : 'S') : (v >= 0 ? 'E' : 'W');
    v = fabs(v);
    int deg = (int)v; double min = (v - deg) * 60.0;
    if (min >= 59.99999) { min = 0; deg++; }
    snprintf(out, n, lat ? "%02d%08.5f" : "%03d%08.5f", deg, min);
}

/* Builds "GGA\r\nRMC\r\n" into out. Returns length. */
int build_nmea(const struct fix *f, char *out, size_t n) {
    time_t sec = (time_t)(f->utc_ms / 1000); int cs100 = (int)((f->utc_ms % 1000) / 10);
    struct tm tm; gmtime_r(&sec, &tm);
    char la[24], lo[24], nh, eh;
    ddmm(f->lat, 1, la, sizeof la, &nh); ddmm(f->lon, 0, lo, sizeof lo, &eh);
    double hdop = f->acc / 5.0; if (hdop < 0.8) hdop = 0.8; if (hdop > 9.9) hdop = 9.9;
    int sats = f->sats > 99 ? 99 : f->sats;
    char gga[128], rmc[128];
    snprintf(gga, sizeof gga, "$GPGGA,%02d%02d%02d.%02d,%s,%c,%s,%c,1,%02d,%.1f,0.0,M,0.0,M,,*",
             tm.tm_hour, tm.tm_min, tm.tm_sec, cs100, la, nh, lo, eh, sats, hdop);
    snprintf(rmc, sizeof rmc, "$GPRMC,%02d%02d%02d.%02d,A,%s,%c,%s,%c,%.1f,%.1f,%02d%02d%02d,,,A*",
             tm.tm_hour, tm.tm_min, tm.tm_sec, cs100, la, nh, lo, eh, f->spd * 1.943844, f->brg,
             tm.tm_mday, tm.tm_mon + 1, tm.tm_year % 100);
    int c1 = checksum(gga), c2 = checksum(rmc);
    return snprintf(out, n, "%s%02X\r\n%s%02X\r\n", gga, c1, rmc, c2);
}

static int connect_unix(const char *path) {
    int fd = socket(AF_UNIX, SOCK_STREAM, 0); if (fd < 0) return -1;
    struct sockaddr_un a; memset(&a, 0, sizeof a); a.sun_family = AF_UNIX;
    socklen_t len;
    if (path[0] == '@') { /* abstract namespace: sdgps HAL listens on @x7_gps (checked on box 2026-12-20) */
        size_t n = strlen(path + 1); if (n > sizeof a.sun_path - 1) n = sizeof a.sun_path - 1;
        memcpy(a.sun_path + 1, path + 1, n); len = offsetof(struct sockaddr_un, sun_path) + 1 + n;
    } else { strncpy(a.sun_path, path, sizeof a.sun_path - 1); len = sizeof a; }
    if (connect(fd, (struct sockaddr *)&a, len) < 0) { close(fd); return -1; }
    return fd;
}

#ifndef GPSBRIDGE_NO_MAIN
int main(int argc, char **argv) {
    int port = 50506, verbose = 0; const char *path = "@x7_gps", *off = "/data/local/tmp/nmeabridge.off";
    for (int i = 1; i < argc; i++) {
        if (!strcmp(argv[i], "-u") && i + 1 < argc) port = atoi(argv[++i]);
        else if (!strcmp(argv[i], "-s") && i + 1 < argc) path = argv[++i];
        else if (!strcmp(argv[i], "-f") && i + 1 < argc) off = argv[++i];
        else if (!strcmp(argv[i], "-v")) verbose = 1;
    }
    int u = socket(AF_INET, SOCK_DGRAM, 0);
    struct sockaddr_in sa; memset(&sa, 0, sizeof sa); sa.sin_family = AF_INET; sa.sin_port = htons(port); sa.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    if (u < 0 || bind(u, (struct sockaddr *)&sa, sizeof sa) < 0) { perror("udp bind"); return 1; }
    struct fix f; memset(&f, 0, sizeof f);
    int sock = -1; long long last_out = 0, last_conn_try = 0, last_log = 0;
    for (;;) {
        struct pollfd p = { u, POLLIN, 0 };
        int r = poll(&p, 1, 200); long long now = mono_ms();
        if (r > 0 && (p.revents & POLLIN)) {
            char buf[256]; ssize_t n = recv(u, buf, sizeof buf - 1, 0);
            if (n > 0) { buf[n] = 0; struct fix nf = f; if (parse_fix(buf, &nf, now)) f = nf; else if (verbose) fprintf(stderr, "bad line: %s\n", buf); }
        }
        int live = f.valid && now - f.rx_ms < STALE_MS && f.acc <= MAX_ACC_M && f.sats >= MIN_SATS && access(off, F_OK) != 0;
        if (!live) { if (sock >= 0 && now - f.rx_ms > 10000) { close(sock); sock = -1; } continue; }
        if (now - last_out < 1000) continue;
        if (sock < 0) {
            if (now - last_conn_try < 5000) continue;
            last_conn_try = now; sock = connect_unix(path);
            if (sock < 0) { if (now - last_log > 5000) { fprintf(stderr, "connect %s: %s\n", path, strerror(errno)); last_log = now; } continue; }
        }
        char out[320]; int len = build_nmea(&f, out, sizeof out);
        /* time field = live time of this write, so sdgps never sees a frozen stamp */
        if (write(sock, out, len) != len) { close(sock); sock = -1; continue; }
        last_out = now; if (verbose) fputs(out, stderr);
    }
}
#endif
