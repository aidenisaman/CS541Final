BENCH burst (500 ops per node every 60 s), 4 h, sync once per second
| sim time | ops, both nodes | sync msgs | sync MB | largest msg KB | saved doc KB | us per op this interval (desktop) |
|---|---|---|---|---|---|---|
| 40 min | 40000 | 162 | 4.59 | 57.6 | 92 | 202 |
| 80 min | 80000 | 322 | 9.37 | 57.6 | 181 | 275 |
| 120 min | 120000 | 484 | 14.15 | 57.6 | 269 | 388 |
| 160 min | 160000 | 646 | 18.93 | 57.6 | 355 | 383 |
| 200 min | 200000 | 806 | 23.71 | 57.6 | 444 | 374 |
| 240 min | 240000 | 966 | 28.53 | 58.1 | 536 | 385 |
BENCH per-op cost (commit + sync + apply on the peer), desktop: 334.5 us
BENCH cold load of the final 536 KB doc: 955 ms
BENCH catch-up, replica offline for the last 10 min: 4 msgs, 1621 KB total, largest 1044 KB (data channel limit 256 KB)
BENCH catch-up, brand-new replica: 4 msgs, 1125 KB total, largest 831 KB (data channel limit 256 KB)
BENCH continuous (5 ops/s per node), 4 h, sync once per second
| sim time | ops, both nodes | sync msgs | sync MB | largest msg KB | saved doc KB | us per op this interval (desktop) |
|---|---|---|---|---|---|---|
| 40 min | 24000 | 4800 | 4.72 | 1.0 | 448 | 1334 |
| 80 min | 48000 | 9600 | 9.52 | 1.0 | 895 | 3334 |
| 120 min | 72000 | 14400 | 14.32 | 1.0 | 1341 | 5181 |
| 160 min | 96000 | 19200 | 19.12 | 1.0 | 1786 | 7042 |
| 200 min | 120000 | 24000 | 23.93 | 1.0 | 2231 | 9079 |
| 240 min | 144000 | 28800 | 28.73 | 1.0 | 2676 | 11117 |
BENCH per-op cost (commit + sync + apply on the peer), desktop: 6181.1 us
BENCH cold load of the final 2676 KB doc: 683 ms
BENCH catch-up, replica offline for the last 10 min: 4 msgs, 1483 KB total, largest 1069 KB (data channel limit 256 KB)
BENCH catch-up, brand-new replica: 4 msgs, 3098 KB total, largest 2887 KB (data channel limit 256 KB)
