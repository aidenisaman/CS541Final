BENCH burst (500 ops per node every 60 s), 1 h, sync once per second
| sim time | ops, both nodes | sync msgs | sync MB | largest msg KB | saved doc KB | us per op this interval (desktop) |
|---|---|---|---|---|---|---|
| 10 min | 10000 | 42 | 1.04 | 56.0 | 22 | 195 |
| 20 min | 20000 | 84 | 2.21 | 56.7 | 44 | 232 |
| 30 min | 30000 | 124 | 3.40 | 57.1 | 70 | 226 |
| 40 min | 40000 | 164 | 4.59 | 57.6 | 92 | 203 |
| 50 min | 50000 | 204 | 5.78 | 57.6 | 116 | 213 |
| 60 min | 60000 | 244 | 6.98 | 57.6 | 137 | 224 |
BENCH per-op cost (commit + sync + apply on the peer), desktop: 215.4 us
BENCH cold load of the final 137 KB doc: 182 ms
BENCH catch-up, replica offline for the last 10 min: 4 msgs, 1171 KB total, largest 1035 KB (data channel limit 256 KB)
BENCH catch-up, brand-new replica: 4 msgs, 285 KB total, largest 211 KB (data channel limit 256 KB)
BENCH continuous (5 ops/s per node), 1 h, sync once per second
| sim time | ops, both nodes | sync msgs | sync MB | largest msg KB | saved doc KB | us per op this interval (desktop) |
|---|---|---|---|---|---|---|
| 10 min | 6000 | 1200 | 1.17 | 1.0 | 114 | 474 |
| 20 min | 12000 | 2400 | 2.35 | 1.0 | 225 | 924 |
| 30 min | 18000 | 3600 | 3.53 | 1.0 | 337 | 1379 |
| 40 min | 24000 | 4800 | 4.72 | 1.0 | 448 | 1835 |
| 50 min | 30000 | 6000 | 5.91 | 1.0 | 561 | 2322 |
| 60 min | 36000 | 7200 | 7.12 | 1.0 | 671 | 2810 |
BENCH per-op cost (commit + sync + apply on the peer), desktop: 1624.1 us
BENCH cold load of the final 671 KB doc: 162 ms
BENCH catch-up, replica offline for the last 10 min: 4 msgs, 1166 KB total, largest 1069 KB (data channel limit 256 KB)
BENCH catch-up, brand-new replica: 4 msgs, 777 KB total, largest 724 KB (data channel limit 256 KB)
