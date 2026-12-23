#!/usr/bin/env python3
"""Writes docs/test/ride-fixture.csv: a made-up ride in the app's log format, for the viewer's tests.

Nothing in it was measured. A simple model of a bike lapping the Mugello circuit produces speed,
gear, engine speed, throttle, injector time and spark advance that hang together well enough to
exercise every view. Only the line of the track is real.

    python3 tools/make_test_log.py
"""
import math
import random
from pathlib import Path

HEADER = ("time_s,rpm,tps_raw,tps_deg,inj_ms,advance_deg,water_c,air_c,baro_mmhg,battery_v,"
          "fgstat_hex,rpm_cell,tps_cell,gps_kmh,rpm_per_kmh,gps_lat,gps_lon,gps_acc_m,accel_x,accel_y,accel_z,phone_baro_mmhg")

# 916 fuel map breakpoints, from MapGrid.kt, which has them from a chip image
RPM_AXIS = [1000, 1500, 2000, 2500, 3000, 3500, 4000, 4500, 5000, 5500, 6000, 7000, 8000, 9000, 10000, 10500]
TPS_AXIS_DEG = [w / 409.6 for w in (450, 818, 1063, 1309, 1841, 2659, 3886, 5113, 7158, 8794, 10839, 12066, 13497, 17383, 23518, 32311)]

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


# Centre line of the Autodromo Internazionale del Mugello as latitude,longitude pairs, from
# Tomislav Bacinger's f1-circuits collection (https://github.com/bacinger/f1-circuits, MIT licence).
MUGELLO = (
    "43.997589,11.371465 43.998272,11.371893 43.998858,11.372286 43.999838,11.373086 44.000646,11.373730 44.001551,11.374286 "
    "44.002955,11.375048 44.003094,11.375166 44.003174,11.375286 44.003241,11.375419 44.003271,11.375679 44.003243,11.375899 "
    "44.003165,11.376077 44.003050,11.376209 44.002916,11.376303 44.002647,11.376312 44.002362,11.376255 44.001572,11.376053 "
    "44.001471,11.376045 44.001383,11.376076 44.001280,11.376149 44.001197,11.376263 44.001065,11.376569 44.000827,11.377074 "
    "44.000714,11.377188 44.000573,11.377250 44.000453,11.377272 44.000329,11.377264 44.000189,11.377200 44.000038,11.377079 "
    "43.997607,11.374858 43.997513,11.374812 43.997426,11.374796 43.997350,11.374802 43.997272,11.374825 43.997142,11.374893 "
    "43.996789,11.375125 43.996671,11.375170 43.996569,11.375170 43.996463,11.375146 43.996365,11.375096 43.996286,11.375035 "
    "43.996119,11.374865 43.994265,11.372755 43.994204,11.372659 43.994143,11.372537 43.994105,11.372412 43.994083,11.372308 "
    "43.994079,11.372188 43.994085,11.371064 43.994067,11.370919 43.994000,11.370670 43.993913,11.370483 43.993822,11.370339 "
    "43.993704,11.370219 43.993561,11.370105 43.993420,11.370026 43.992379,11.369518 43.992225,11.369443 43.992074,11.369350 "
    "43.991916,11.369206 43.991804,11.369076 43.991695,11.368887 43.991615,11.368710 43.991561,11.368467 43.991538,11.368234 "
    "43.991546,11.367996 43.991597,11.367676 43.991623,11.367526 43.991669,11.367360 43.992042,11.366373 43.992119,11.366203 "
    "43.992252,11.366027 43.992375,11.365916 43.992527,11.365817 43.992713,11.365772 43.992849,11.365772 43.993109,11.365809 "
    "43.995373,11.366415 43.995458,11.366454 43.995572,11.366544 43.995645,11.366677 43.995696,11.366810 43.995720,11.367028 "
    "43.995725,11.367771 43.995745,11.367917 43.995787,11.368050 43.995858,11.368180 43.995994,11.368340 43.996163,11.368428 "
    "43.998825,11.369484 43.998952,11.369548 43.999092,11.369675 43.999197,11.369824 43.999261,11.369976 43.999295,11.370159 "
    "43.999294,11.370341 43.999256,11.370560 43.999159,11.370771 43.999035,11.370917 43.998908,11.370987 43.998732,11.371027 "
    "43.998574,11.370996 43.998379,11.370891 43.998047,11.370590 43.997458,11.369926 43.997371,11.369872 43.997272,11.369831 "
    "43.997148,11.369816 43.996577,11.369815 43.996485,11.369782 43.996316,11.369643 43.993510,11.366746 43.993408,11.366688 "
    "43.993274,11.366609 43.993166,11.366584 43.992953,11.366588 43.992831,11.366638 43.992669,11.366767 43.992556,11.366933 "
    "43.992457,11.367197 43.992439,11.367394 43.992459,11.367687 43.992529,11.367947 43.992646,11.368181 43.992820,11.368422 "
    "43.993091,11.368667 43.994472,11.369534 43.997589,11.371465 "
)


def build_loop(n=2400):
    """The circuit as n evenly spaced (north m, east m) points, with the distance along it and the curvature at each."""
    ll = [tuple(map(float, p.split(","))) for p in MUGELLO.split()]
    if ll[0] == ll[-1]:
        ll.pop()
    k = 111_320.0
    raw = [((lat - LAT0) * k, (lon - LON0) * k * math.cos(math.radians(LAT0))) for lat, lon in ll]
    # ride it the way the circuit runs, clockwise
    area = sum(raw[i][1] * raw[(i + 1) % len(raw)][0] - raw[(i + 1) % len(raw)][1] * raw[i][0] for i in range(len(raw)))
    if area > 0:
        raw.reverse()
    # a smooth curve through the surveyed points, then points at even spacing along it
    m, fine = len(raw), []
    for i in range(m):
        p0, p1, p2, p3 = raw[i - 1], raw[i], raw[(i + 1) % m], raw[(i + 2) % m]
        for j in range(40):
            t = j / 40
            fine.append(tuple(0.5 * (2 * p1[d] + (p2[d] - p0[d]) * t + (2 * p0[d] - 5 * p1[d] + 4 * p2[d] - p3[d]) * t * t
                                     + (3 * p1[d] - p0[d] - 3 * p2[d] + p3[d]) * t ** 3) for d in (0, 1)))
    cum = [0.0]
    for i in range(len(fine)):
        cum.append(cum[-1] + math.dist(fine[i], fine[(i + 1) % len(fine)]))
    pts, j = [], 0
    for i in range(n):
        want = cum[-1] * i / n
        while cum[j + 1] < want:
            j += 1
        f = (want - cum[j]) / (cum[j + 1] - cum[j])
        q0, q1 = fine[j], fine[(j + 1) % len(fine)]
        pts.append((q0[0] + (q1[0] - q0[0]) * f, q0[1] + (q1[1] - q0[1]) * f))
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
    # average over about 25 m either side, so a surveyed corner does not read as a kink
    w = 11
    curv = [sum(curv[(i + j) % n] for j in range(-w, w + 1)) / (2 * w + 1) for i in range(n)]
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
    baro_noise = random.Random(1995)     # its own stream, so adding it left the rest of the ride as it was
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
        # a hill the lap climbs and descends, 20 m either side of 290 m, as the phone's barometer sees it
        height = 20.0 * math.sin(2 * math.pi * dist / length)
        pressure = 760.0 * (1 - (290.0 + height) / 44330.8) ** 5.25588 + baro_noise.gauss(0, 0.03)
        rows.append(",".join([
            fmt(t, 3), str(int(rpm)), str(raw), fmt(deg, 1), fmt(max(0.0, inj), 3), fmt(adv, 1),
            str(int(round(water))), str(air), str(int(round(pressure / 3)) * 3), fmt(battery, 2), f"{fgstat:02X}",
            str(nearest(RPM_AXIS, int(rpm))), str(nearest(TPS_AXIS_DEG, deg)),
            fmt(g_kmh, 1), fmt(ratio, 1),
            fmt(fix[1] if fix else None, 6), fmt(fix[2] if fix else None, 6), fmt(fix[3] if fix else None, 1),
            fmt(lateral + random.gauss(0, 0.25), 2), fmt(accel + random.gauss(0, 0.25), 2), fmt(random.gauss(0, 0.3), 2),
            fmt(pressure, 1),
        ]))
        t += dt
        phase_t += dt

    out = Path(__file__).resolve().parent.parent / "docs" / "test" / "ride-fixture.csv"
    out.write_text("\n".join(rows) + "\n")
    print(f"{out}: {len(rows) - 1} rows, {t:.0f} s, loop {length:.0f} m")


if __name__ == "__main__":
    main()
