# Non-gating performance evidence

The benchmark is a development instrument, not a stable performance contract.
It checks that the implementation does not accidentally traverse a slice by
its requested length and makes obvious dispatch regressions visible. It does
not use a statistical harness, isolate CPU frequency, measure allocation
directly, or set pass/fail thresholds.

Run:

```bash
bin/jnc -M:bench jolt
clojure -Srepro -M:bench jvm
```

The 2026-07-25 sample ran under WSL2 on an 8-vCPU 11th-generation Intel
i7-1185G7. The JVM lane used OpenJDK 25.0.2 and Clojure 1.12.2. The Jolt lane
used proposal commit
`6278c5aea0a831405dd69480fb68b8ca1c997c37` and the official Chez 10.4.1
executable at `/home/chuck/.local/chez-10.4.1/bin/scheme`. Times are
nanoseconds. These are single bounded post-review samples, not selected best
runs.

| Operation | JVM ns/op | Jolt ns/op | Bytes represented per operation |
| --- | ---: | ---: | ---: |
| direct array index | 59 | 357 | 1 |
| Window `nth` | 116 | 5,675 | 1 |
| Window `reduce` | 48,675 | 3,905,424 | 4,096 |
| one-byte `slice` | 203 | 22,140 | 1 |
| full-Window `slice` | 70 | 22,595 | 4,096 |
| one-byte Cursor read | 224 | 31,814 | 1 |
| full-Window Cursor read | 165 | 25,862 | 4,096 |
| explicit-offset one-byte read | 38 | 34 | 1 |
| explicit-offset full read | 33 | 55 | 4,096 |

The small and full slice timings are in the same order on each runtime even
though the full descriptor represents 4,096 bytes. Cursor read time is also
size-insensitive because it allocates a result map, Window, and Cursor without
traversing the returned bytes. These observations are consistent with O(1)
descriptor construction; timing alone is not a proof.

The explicit-offset reference shows why Cursor remains provisional: in this
microbenchmark its one-byte result-map plus two-descriptor allocation is about
6 times slower than explicit offset arithmetic on the JVM and about 950 times
slower on Jolt. That is a real design signal, but not yet a parser-level
throughput result.

The external `jolt-bencode` branch now adds the first consumer benchmark. On
the same date and Chez 10.4.1 toolchain, its 98-byte nREPL-shaped frame measured
about 1,009 Jolt decodes/second from a fresh Window and 1,054 decodes/second
while advancing one Cursor through concatenated frames. That confirms the
shared-Window integration works and avoids a conspicuous concatenation
regression; it does not isolate allocation or show that Cursor beats a
well-written explicit-offset parser.

The benchmark caught one concrete JVM defect before the sample above. Without
the byte-array type hint on the private element accessor, Window `nth` measured
about 8,749 ns/op and reduction about 7,180 ns/byte. Adding the hint reduced
them to about 119 ns/op and 13 ns/byte respectively while leaving Jolt
semantics unchanged. The retained benchmark protects that implementation seam
from becoming invisible, but results should be compared on the same host and
toolchain rather than against the numbers in this note.

Potential follow-up work should measure allocation directly and compare the
same parser with an explicit-offset implementation. That evidence may still
change the provisional Cursor surface; it should not change the stable Window
contract.
