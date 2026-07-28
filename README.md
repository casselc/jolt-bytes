# jolt-bytes

`jolt.bytes` is a dependency-free, incubating byte-view library for Jolt and
the JVM. It is intentionally smaller than `java.nio.ByteBuffer`.

Status: the Window/Cursor implementation, exhaustive oracles, Hegel properties,
and bare-`deftype` parity gate pass against the rebased proposal-Jolt fork at
`46e1f74fc14f29283586900ef4b98c45375c0500` (upstream v0.5.7 plus the
proposal stack). The core prerequisite and its
historical failure are recorded in
[docs/CORE-PREREQUISITES.md](docs/CORE-PREREQUISITES.md). This remains an
incubating checkpoint rather than a stable release because Cursor is
provisional. The first consumer-level evidence now comes from the external
`jolt-bencode`/nREPL incubation branches: transactional framing works and a
Cursor traverses concatenated frames without rebuilding its Window, but the
allocation cost remains material enough that this API should not be frozen.

The production API currently contains:

```clojure
(window byte-array)
(window byte-array start end)
(slice window start)
(slice window start end)
(copy-into! window target-byte-array)
(copy-into! window target-byte-array target-offset)

(cursor window)
(cursor window position)
(cursor-window cursor)
(cursor-position cursor)
(remaining cursor)
(read-window cursor size)
```

`Window` is an immutable descriptor over mutable, aliased storage. Its
half-open bounds are strict, nested slices are O(1), and traversal reports
signed bytes on both Jolt and the JVM. Its equality is object identity, not
byte content. It implements exactly `Seqable`, `Counted`, `Indexed`, `IReduce`,
and `IReduceInit`; it is not `Sequential` or a persistent collection.
`copy-into!` copies the entire Window through the runtime's overlap-safe bulk
copy primitive after validating the destination range; it returns the mutated
target and never exposes the Window's backing array.

`Cursor` is provisional, has no collection protocols, and does not promise
value equality. `cursor-window` returns its exact validated Window without
exposing that Window's backing array. A successful `read-window` returns the
exact child Window and a new Cursor. Insufficient input returns no partial
Window and the exact original Cursor:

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

The generated `->Window` and `->Cursor` Vars, plus Jolt's callable type-token
Vars, are private, so ordinary namespace consumers must use the validating
constructors above. Direct host interop with the underlying classes remains an
unsupported trusted boundary and can bypass those checks.

## Local checks

This branch targets `casselc/jolt` branch
`codex/upstream-rebase-v0.5.7`, commit
`46e1f74fc14f29283586900ef4b98c45375c0500`. `bin/jnc` finds the corresponding
local rebase worktree by default or accepts an explicit `JOLT_UPSTREAM`; it
prefers the canonical `bin/jolt` launcher while retaining the legacy
`bin/joltc` shim as a fallback.

```bash
bin/jnc -M:test
bin/test-jvm
clojure -Srepro -M:jvm-core-prereq
bin/jnc -M:core-prereq
bin/jnc -A:hegel -m hegel.install
bin/jnc -M:hegel
bin/verify-copy-models
bin/jnc -M:bench jolt
clojure -Srepro -M:bench jvm
```

Both canonical base-test commands verify the vendored artifact digests before
running 132,672 assertions over all 969 valid bounded parents, 20,349 valid
Window slices, 2,601 Cursor reads, and 4,845 accepted two-read compositions.
That count includes all 825 bounded overlapping whole-Window copies through
capacity eight. Hegel then runs six scalar properties for 500 cases each plus a
300-case state machine that interleaves slicing, successful and failed reads,
and overlapping copies. It reproduces the two value-shrink controls at their
pinned minima and a one-step stateful trace for a deliberately wrong
forward-overlap model.

The claims, trust boundary, runtime-only evidence, and reproduction pins are
recorded in [docs/PROOFS-AND-ORACLES.md](docs/PROOFS-AND-ORACLES.md).
Non-gating performance evidence is recorded in
[docs/PERFORMANCE.md](docs/PERFORMANCE.md).
The hosted JVM, Linux, macOS, and native Windows evidence matrix, including
the complete Windows ARM64 Hegel gate, is recorded in
[docs/PLATFORM-COVERAGE.md](docs/PLATFORM-COVERAGE.md).

The complete JVM-only Ansatz programs that generated the Window and Cursor
evidence now live canonically in
[`spikes/ansatz-window-oracle`](spikes/ansatz-window-oracle) and
[`spikes/ansatz-cursor-oracle`](spikes/ansatz-cursor-oracle). They are
development tools, not runtime dependencies. `bin/verify-ansatz` replays both
proof environments and then requires their generated artifacts to be
byte-identical to the fixtures exercised by the JVM and Jolt suites.
