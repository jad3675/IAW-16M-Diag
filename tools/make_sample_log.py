#!/usr/bin/env python3
"""Writes docs/sample-ride.csv: a made-up ride in the app's log format, for trying the viewer.

Nothing in it was measured. A simple model of a bike going round an invented loop produces
speed, gear, engine speed, throttle, injector time and spark advance that hang together well
enough to exercise every view. The loop is centred on the Mugello circuit but is not its layout.

    python3 tools/make_sample_log.py
"""
import math
import random
from pathlib import Path

HEADER = ("time_s,rpm,tps_raw,tps_deg,inj_ms,advance_deg,water_c,air_c,baro_mmhg,battery_v,"
          "fgstat_hex,rpm_cell,tps_cell,gps_kmh,rpm_per_kmh,gps_lat,gps_lon,gps_acc_m,accel_x,accel_y,accel_z")

# 916 fuel map breakpoints, as in the app
RPM_AXIS = [1000, 1500, 2000, 2500, 3000, 3500, 4000, 4500, 5000, 5500, 6000, 7000, 7800, 8600, 9500, 10500]
TPS_AXIS_DEG = [1.1, 2.0, 2.6, 3.2, 4.5, 6.5, 9.5, 12.5, 17.5, 21.5, 26.5, 29.5, 33.0, 42.4, 57.4, 78.9]

RPM_PER_KMH = [98.0, 71.0, 57.0, 48.5, 43.0, 39.5]      # engine speed per km/h in each gear
SAMPLE_HZ = 15.0
LAT0, LON0 = 43.9975, 11.3719


def lookup_words(raw):
    """The ECU's throttle lookup: raw 8-bit reading to 1/409.6 degree."""
    if raw <= 8:
        return 0
    if raw <= 171:
        return round((raw - 8) * 75.36)
    return 12575 + (raw - 172) * 288


def raw_for_deg(deg):
    w = deg * 409.6
    for raw in range(256):
        if lookup_words(raw) >= w:
            return raw
    return 255


def nearest(axis, v):
    return min(range(len(axis)), key=lambda i: abs(axis[i] - v))


def build_loop(n=2400):
    """A closed loop as (north m, east m) points, with the distance along it and the curvature at each."""
    pts = []
    for i in range(n):
        a = 2 * math.pi * i / n
        r = 1.0 + 0.30 * math.sin(3 * a) + 0.16 * math.cos(5 * a + 0.6) + 0.07 * math.sin(9 * a)
        pts.append((520.0 * r * math.sin(a), 760.0 * r * math.cos(a)))
    seg = [math.dist(pts[i], pts[(i + 1) % n]) for i in range(n)]
    s = [0.0]
    for d in seg[:-1]:
        s.append(s[-1] + d)
    length = s[-1] + seg[-1]
    curv = []
    for i in range(n):
        p0, p1, p2 = pts[i - 1], pts[i], pts[(i + 1) % n]
        a1 = math.atan2(p1[1] - p0[1], p1[0] - p0[0])
        a2 = math.atan2(p2[1] - p1[1], p2[0] - p1[0])
        d = (a2 - a1 + math.pi) % (2 * math.pi) - math.pi
        curv.append(d / ((seg[i - 1] + seg[i]) / 2))
    return pts, s, length, curv


def speed_profile(curv, seg_len):
    """Fastest speed at each point: cornering grip first, then what braking and drive allow."""
    n = len(curv)
    v = [min(62.0, math.sqrt(8.5 / max(abs(k), 1e-4))) for k in curv]       # m/s
    for _ in range(2):                                                      # braking, working backwards
        for i in range(n - 1, -1, -1):
            nxt = v[(i + 1) % n]
            v[i] = min(v[i], math.sqrt(nxt * nxt + 2 * 7.5 * seg_len))
    for _ in range(2):                                                      # drive, working forwards
        for i in range(n):
            prev = v[i - 1]
            a = max(0.6, 5.2 - prev * 0.07)                                 # less shove the faster it goes
            v[i] = min(v[i], math.sqrt(prev * prev + 2 * a * seg_len))
    return v


def main():
    random.seed(916)
    pts, s_at, length, curv = build_loop()
    n = len(pts)
    seg_len = length / n
    vmax = speed_profile(curv, seg_len)

    rows = [HEADER]
    dt = 1.0 / SAMPLE_HZ
    t = 0.0
    dist = 0.0
    v = 0.0
    gear = 0
    water = 58.0
    fix = None
    next_fix = 0.0
    laps = 2.25
    phase = "warmup"
    phase_t = 0.0

    def fmt(x, d):
        return "" if x is None else f"{x:.{d}f}"

    while True:
        i = int(dist / seg_len) % n
        if phase == "warmup":
            target, accel = 0.0, 0.0
            if phase_t > 18.0:
                phase, phase_t = "ride", 0.0
        elif phase == "ride":
            # not a race: the rider backs off and presses on in turn, which is what spreads a real
            # ride across the part-throttle cells
            target = vmax[i] * (0.70 + 0.22 * math.sin(dist / 870.0) + 0.05 * math.sin(dist / 131.0))
            if dist > laps * length:
                phase, phase_t = "stop", 0.0
        else:
            target = 0.0
            if v < 0.3 and phase_t > 9.0:
                break

        if phase != "warmup":
            want = (target - v) / 1.7
            drive = max(0.6, 5.2 - v * 0.07)
            accel = max(-7.5, min(drive, want))
            v = max(0.0, v + accel * dt)
            dist += v * dt

        kmh = v * 3.6
        # gearbox: change up near 9,500, down when the engine would drop under 4,800
        if kmh < 4:
            gear = 0
        else:
            if gear == 0:
                gear = 1
            while gear < 6 and kmh * RPM_PER_KMH[gear - 1] > 9500:
                gear += 1
            while gear > 1 and kmh * RPM_PER_KMH[gear - 1] < 4800 and kmh * RPM_PER_KMH[gear - 2] < 9000:
                gear -= 1
        if gear == 0:
            rpm = 1150 + random.gauss(0, 14) + (350 if 0 < kmh < 4 else 0)
        else:
            rpm = kmh * RPM_PER_KMH[gear - 1] + random.gauss(0, 18)

        # throttle from how hard it is being asked to accelerate
        if gear == 0:
            deg = 1.6
        elif accel < -0.8:
            deg = 0.0
        else:
            drive = max(0.6, 5.2 - v * 0.07)
            drag = 0.00045 * v * v                                          # what it takes just to hold speed
            load = max(0.0, min(1.0, (accel + drag) / (drive + drag)))
            deg = 3.0 + 76.0 * load ** 1.5
        raw = max(8 if deg <= 0 else 9, raw_for_deg(deg)) if deg > 0 else 8
        deg = lookup_words(raw) / 409.6
        load = deg / 79.0

        ve = 0.62 + 0.38 * math.exp(-((rpm - 7800) / 3300.0) ** 2)          # breathes best in the upper mid-range
        closed = raw <= 8
        if closed and rpm > 2600:
            inj = 0.0                                                       # fuel cut on the overrun
        else:
            inj = 1.25 + 7.4 * load ** 0.8 * ve + (0.35 if water < 70 else 0.0)
            inj += random.gauss(0, 0.02)
        adv = min(38.0, 6.0 + rpm / 290.0) - 7.0 * load + (9.0 if closed and rpm > 2000 else 0.0)
        adv = max(2.0, round(adv * 2) / 2)

        water += ((88.0 if phase == "ride" else 82.0) - water) * dt / 55.0
        air = 24 + (1 if kmh < 20 else 0)
        battery = 13.9 + 0.12 * math.sin(t / 7.0) + random.gauss(0, 0.02)
        fgstat = 0x06 | (0x08 if closed else 0)

        # the phone's GPS reports about once a second; rows in between repeat the last fix
        if phase != "warmup" or t > 6.0:
            if t >= next_fix:
                frac = (dist / seg_len) % n
                a, b = pts[int(frac) % n], pts[(int(frac) + 1) % n]
                f = frac - int(frac)
                north = a[0] + (b[0] - a[0]) * f + random.gauss(0, 0.8)
                east = a[1] + (b[1] - a[1]) * f + random.gauss(0, 0.8)
                fix = (max(0.0, kmh + random.gauss(0, 0.4)),
                       LAT0 + north / 111_320.0,
                       LON0 + east / (111_320.0 * math.cos(math.radians(LAT0))),
                       random.choice([3.0, 3.0, 4.0, 5.0]))
                next_fix = t + 1.0

        g_kmh = fix[0] if fix else None
        ratio = rpm / g_kmh if g_kmh and g_kmh >= 10 else None
        lateral = v * v * curv[i]
        rows.append(",".join([
            fmt(t, 3), str(int(rpm)), str(raw), fmt(deg, 1), fmt(max(0.0, inj), 3), fmt(adv, 1),
            str(int(round(water))), str(air), "747", fmt(battery, 2), f"{fgstat:02X}",
            str(nearest(RPM_AXIS, int(rpm))), str(nearest(TPS_AXIS_DEG, deg)),
            fmt(g_kmh, 1), fmt(ratio, 1),
            fmt(fix[1] if fix else None, 6), fmt(fix[2] if fix else None, 6), fmt(fix[3] if fix else None, 1),
            fmt(lateral + random.gauss(0, 0.25), 2), fmt(accel + random.gauss(0, 0.25), 2), fmt(random.gauss(0, 0.3), 2),
        ]))
        t += dt
        phase_t += dt

    out = Path(__file__).resolve().parent.parent / "docs" / "sample-ride.csv"
    out.write_text("\n".join(rows) + "\n")
    print(f"{out}: {len(rows) - 1} rows, {t:.0f} s, loop {length:.0f} m")


if __name__ == "__main__":
    main()
