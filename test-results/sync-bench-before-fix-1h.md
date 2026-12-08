BENCH burst (500 ops per node every 60 s)
| sim time | ops, both nodes | sync msgs | sync MB | largest msg KB | saved doc KB | us per op this interval (desktop) |
|---|---|---|---|---|---|---|
| 10 min | 10000 | 42 | 1.38 | 74.6 | 34 | 207 |
| 20 min | 20000 | 84 | 2.94 | 75.6 | 68 | 229 |
| 30 min | 30000 | 124 | 4.51 | 76.1 | 133 | 256 |
| 40 min | 40000 | 164 | 6.09 | 76.6 | 177 | 273 |
| 50 min | 50000 | 204 | 7.67 | 76.6 | 221 | 291 |
| 60 min | 60000 | 244 | 9.26 | 76.6 | 261 | 319 |
BENCH per-op cost (commit + sync + apply on the peer), desktop: 262.6 us
BENCH cold load of the final 261 KB doc: 310 ms
BENCH catch-up, replica offline for the last 10 min: 4 msgs, 1664 KB total, largest 1529 KB (data channel limit 256 KB)
BENCH catch-up, brand-new replica: 4 msgs, 408 KB total, largest 335 KB (data channel limit 256 KB)
BENCH continuous (5 ops/s per node)
| sim time | ops, both nodes | sync msgs | sync MB | largest msg KB | saved doc KB | us per op this interval (desktop) |
|---|---|---|---|---|---|---|
| 10 min | 6000 | 12130 | 2.53 | 0.3 | 126 | 3137 |
| 20 min | 12000 | 24286 | 5.08 | 0.3 | 247 | 7971 |
| 30 min | 18000 | 36450 | 7.63 | 0.3 | 371 | 11552 |
| 40 min | 24000 | 48590 | 10.18 | 0.3 | 496 | 15398 |
| 50 min | 30000 | 60724 | 12.74 | 0.3 | 613 | 19463 |
| 60 min | 36000 | 72844 | 15.29 | 0.3 | 742 | 23542 |
BENCH per-op cost (commit + sync + apply on the peer), desktop: 13510.5 us
BENCH cold load of the final 742 KB doc: 216 ms
BENCH catch-up, replica offline for the last 10 min: 4 msgs, 1255 KB total, largest 1174 KB (data channel limit 256 KB)
BENCH catch-up, brand-new replica: 4 msgs, 830 KB total, largest 786 KB (data channel limit 256 KB)
