# jolt-bytes

`jolt.bytes` is a dependency-free, incubating byte-view library for Jolt and
the JVM. It is intentionally smaller than `java.nio.ByteBuffer`.

Status: the Window/Cursor implementation, exhaustive oracles, and Hegel
properties pass, but the current proposal Jolt fails the required bare-
`deftype` parity gate. It exposes fields and map operations that the JVM
rejects, including direct access to a Window's backing array. See
[docs/CORE-PREREQUISITES.md](docs/CORE-PREREQUISITES.md). This package is
therefore a blocked checkpoint, not a completed portable release.

The production API currently contains:

```clojure
(window byte-array)
(window byte-array start end)
(slice window start)
(slice window start end)

(cursor window)
(cursor window position)
(cursor-position cursor)
(remaining cursor)
(read-window cursor size)
```

`Window` is an immutable descriptor over mutable, aliased storage. Its
half-open bounds are strict, nested slices are O(1), and traversal reports
signed bytes on both Jolt and the JVM. Its equality is object identity, not
byte content. It implements exactly `Seqable`, `Counted`, `Indexed`, `IReduce`,
and `IReduceInit`; it is not `Sequential` or a persistent collection.

`Cursor` is provisional, has no collection protocols, and does not promise
value equality. A successful `read-window` returns the exact child Window and a
new Cursor. Insufficient input returns no partial Window and the exact original
Cursor:

```clojure
{:status :ok
 :window child
 :cursor next}

{:status :insufficient-input
 :window nil
 :cursor original}
```

Callers retain responsibility for coordinating mutations through any raw-array
alias. These types establish bounds and transactional position semantics; they
do not establish exclusive ownership or native-operation leases.

## Local checks

This branch targets the proposal Jolt fork. `bin/jnc` finds
`/home/chuck/ai-src/worktrees/jolt-upstream-6-8` by default or accepts an
explicit `JOLT_UPSTREAM`.

```bash
bin/jnc -M:test
bin/test-jvm
clojure -Srepro -M:jvm-core-prereq
bin/jnc -M:core-prereq  # expected to fail on proposal commit edd4a257
bin/jnc -A:hegel -m hegel.install
bin/jnc -M:hegel
bin/jnc -M:bench jolt
clojure -Srepro -M:bench jvm
```

Both canonical base-test commands verify the vendored artifact digests before
running all 969 valid bounded parents, 20,349 valid Window slices, 2,601 Cursor
reads, and 4,845 accepted two-read compositions. Hegel then explores larger
runtime values and reproduces both deliberate buggy controls at their pinned
shrink minima.

The claims, trust boundary, runtime-only evidence, and reproduction pins are
recorded in [docs/PROOFS-AND-ORACLES.md](docs/PROOFS-AND-ORACLES.md).
Non-gating performance evidence is recorded in
[docs/PERFORMANCE.md](docs/PERFORMANCE.md).
