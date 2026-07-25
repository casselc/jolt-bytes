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
used proposal commit `edd4a257` and the local Chez
`10.5.0-pre-release.1` executable. Times are nanoseconds.

| Operation | JVM ns/op | Jolt ns/op | Bytes represented per operation |
| --- | ---: | ---: | ---: |
| direct array index | 61 | 425 | 1 |
| Window `nth` | 117 | 2,292 | 1 |
| Window `reduce` | 46,760 | 3,472,275 | 4,096 |
| one-byte `slice` | 218 | 9,876 | 1 |
| full-Window `slice` | 176 | 8,771 | 4,096 |
| one-byte Cursor read | 290 | 14,755 | 1 |
| full-Window Cursor read | 226 | 15,110 | 4,096 |
| explicit-offset one-byte read | 28 | 34 | 1 |
| explicit-offset full read | 85 | 48 | 4,096 |

The small and full slice timings are in the same order on each runtime even
though the full descriptor represents 4,096 bytes. Cursor read time is also
size-insensitive because it allocates a result map, Window, and Cursor without
traversing the returned bytes. These observations are consistent with O(1)
descriptor construction; timing alone is not a proof.

The explicit-offset reference shows why Cursor remains provisional: in this
microbenchmark its one-byte result-map plus two-descriptor allocation is
roughly an order of magnitude slower than explicit offset arithmetic on the
JVM and hundreds of times slower on Jolt. That is a real design signal, but not
yet a parser-level throughput result; a consumer benchmark should decide
whether the transactional value API earns its allocation cost.

The benchmark caught one concrete JVM defect before the sample above. Without
the byte-array type hint on the private element accessor, Window `nth` measured
about 8,749 ns/op and reduction about 7,180 ns/byte. Adding the hint reduced
them to about 119 ns/op and 13 ns/byte respectively while leaving Jolt
semantics unchanged. The retained benchmark protects that implementation seam
from becoming invisible, but results should be compared on the same host and
toolchain rather than against the numbers in this note.

Potential follow-up work should measure allocation and parser-level throughput.
That evidence may still change the provisional Cursor surface; it should not
change the stable Window contract.
