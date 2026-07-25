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
| direct array index | 68 | 373 | 1 |
| Window `nth` | 119 | 2,078 | 1 |
| Window `reduce` | 53,862 | 2,983,237 | 4,096 |
| one-byte `slice` | 207 | 9,102 | 1 |
| full-Window `slice` | 118 | 9,237 | 4,096 |
| one-byte Cursor read | 239 | 21,061 | 1 |
| full-Window Cursor read | 116 | 22,364 | 4,096 |

The small and full slice timings are in the same order on each runtime even
though the full descriptor represents 4,096 bytes. Cursor read time is also
size-insensitive because it allocates a result map, Window, and Cursor without
traversing the returned bytes. These observations are consistent with O(1)
descriptor construction; timing alone is not a proof.

The benchmark caught one concrete JVM defect before the sample above. Without
the byte-array type hint on the private element accessor, Window `nth` measured
about 8,749 ns/op and reduction about 7,180 ns/byte. Adding the hint reduced
them to about 119 ns/op and 13 ns/byte respectively while leaving Jolt
semantics unchanged. The retained benchmark protects that implementation seam
from becoming invisible, but results should be compared on the same host and
toolchain rather than against the numbers in this note.

Potential follow-up work should measure allocation and parser-level throughput,
particularly whether a Cursor value plus result map is preferable to explicit
offset threading. That evidence may still change the provisional Cursor
surface; it should not change the stable Window contract.
