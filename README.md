# jolt-bytes

`jolt.bytes` is a dependency-free, incubating byte-view library for Jolt and
the JVM. It is intentionally smaller than `java.nio.ByteBuffer`.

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

`Cursor` is provisional and has no collection protocols. A successful
`read-window` returns the exact child Window and a new Cursor. Insufficient
input returns no partial Window and the exact original Cursor:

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
clojure -Srepro -M:jvm-test
bin/jnc -A:hegel -m hegel.install
bin/jnc -M:hegel
```

The exhaustive oracle suite and Hegel properties are added in the subsequent
test commits. The provenance and limits of those checks are recorded under
`docs/`.
