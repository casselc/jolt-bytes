# Proof and oracle evidence

This package implements the Window and provisional Cursor contracts selected
by Jolt RFD 0001. This note records what the checked artifacts establish, what
the runtime gates add, and what remains outside either claim.

## Pinned sources

The vendored proof artifacts came from `casselc/jolt` branch
`spike/ansatz-cursor-oracle`, commit
`e970912ef70895169ef146ccfc857ac16d8f29d3`. The implementation was developed
against proposal Jolt commit
`edd4a2573b4e5d72f7fcc1252d760eea298cf6c1`.

Both oracles use:

- Ansatz `0.2.75`, source commit
  `d58b619b18f66c5cc05f684043e3d8978c568d81`;
- the Ansatz JAR with SHA-256
  `c07f00e04e842d8c34d042e8c272020ffea55ae9cf2bf806717290c071e400db`;
- the bundled environment with SHA-256
  `510395fdd65ece3e7aa3f62549071da6a3ea0136c6fcd279697172797914c60f`;
  and
- a strict replay of all 2,997 environment declarations with zero errors,
  including explicit checking of all four Quot declarations.

`test/resources/jolt/bytes/oracle/sources.edn` pins every vendored path, byte
count, source path, and digest. `bin/verify-oracle-digests` checks the files
before runtime execution.

## Window claims

The accepted constructive proof closure has 47 safe declarations and excludes
axiom/foreign, opaque, Quot, partial, unsafe, missing-body, and unresolved
declarations. Its hypotheses supply child length, parent tail, and backing room
as constructive witnesses. It proves endpoint preservation and parent/backing
containment from those witnesses.

The exhaustive bounded oracle enumerates capacities `0..16`:

- 969 valid `(capacity, offset, length)` parents; and
- all 20,349 valid relative half-open slices.

The runtime gate creates the actual `jolt.bytes/Window` for every row and
checks parent length, child length, signed contents at the derived absolute
offset, parent containment, and backing containment. It separately checks the
selected collection interfaces, reduction arities and early termination,
empty/full/nested bounds, invalid-input classes, mutable alias observation,
identity equality, and signed traversal. Cursor also states identity equality
explicitly rather than exposing a runtime-dependent default.

The deliberately wrong formula `child-length = end` retains the oracle's
empty-tail witness:

```clojure
{:capacity 1 :offset 0 :length 1 :start 1 :end 1}
```

Hegel explores 500 larger, dependently generated valid descriptors, 500 nested
slices, and 500 invalid-input cases through capacity 256. The deliberate wrong
formula reproducibly shrinks back to that witness with `:flaky? false`.

## Cursor claims

The accepted constructive Cursor closure has 56 safe declarations under the
same exclusions. Over naturals it establishes inclusive acceptance,
advancement, containment from an explicit tail witness, conditional commit,
failure atomicity, zero identity, and associative advancement.

The bounded oracle exhausts:

- all 2,601 `(limit, position, size)` reads for limit and size `0..16`; and
- all 4,845 accepted two-read compositions in that limit domain.

The runtime gate constructs a real Window and Cursor for every row. Success
must produce the exact child contents and a new cursor at the committed
position. Failure must produce no Window and must return the identical
original cursor. The composition lane compares two accepted reads with one
combined read, including final position, remaining count, and concatenated
contents.

The corrected bounded violation query is UNSAT. Controls remain SAT when
failure consumes input or when exact-tail acceptance is changed from inclusive
to exclusive. Hegel explores 500 larger transitions and 500 larger
compositions; its failure-consumption control reproducibly shrinks to:

```clojure
{:limit 0 :position 0 :size 1}
```

with `:flaky? false`.

## Runtime-only evidence

The natural-number proof does not decide runtime representations or effects.
The JVM and proposal-Jolt suites therefore additionally check:

- byte-array type validation and every negative, reversed, escaping, or
  non-integer bound class;
- signed traversal despite Jolt's octet-valued raw byte-array reads;
- `nth`, empty reduction, initialized reduction, and `reduced`
  short-circuiting;
- mutable backing alias observation;
- exact Window interface declarations and absence of collection semantics from
  Cursor;
- identity rather than content equality for Window;
- invalid cursor positions and read sizes;
- exact-tail and zero reads; and
- overflow-safe rejection of a `Long/MAX_VALUE` request before position
  addition.

On the pinned proposal fork both complete suites report 131,007 assertions.
The JVM Clojure 1.12.2 lane reports the same count and result.

Those semantic suites are necessary but not sufficient for release: the
separate bare-deftype prerequisite gate currently passes 15/15 controls on the
JVM and fails 13 of them on proposal Jolt. See
[`CORE-PREREQUISITES.md`](CORE-PREREQUISITES.md). Until core distinguishes
deftype from defrecord map behavior, this package is a blocked checkpoint.

## Trust boundary and rejected claims

The Ansatz kernel checks the imported environment, local definitions, and
theorem terms. The bounded EDN is regenerated and compared with kernel
reduction and independent arithmetic. This package does not trust Ansatz's
Clojure code generator as a semantics-preserving extractor.

The direct Window inequality proof and direct exact-remaining Cursor theorem
are not admitted: their transitive closures reach the `propext` axiom. The
checked artifacts instead use constructive witnesses and bounded exhaustive
replacement claims. They do not prove:

- an unbounded inequality-to-witness conversion;
- fixed-width arithmetic in every possible runtime;
- exclusive ownership of a mutable backing array;
- native-memory lifetime or operation leases;
- thread safety, cancellation, scheduling, or durability; or
- allocation and throughput bounds.

Those limits are why the oracles are committed as evidence and test inputs,
not emitted into production code or treated as a proof-carrying executable.

## Reproduction

```bash
bin/jnc -M:test
bin/test-jvm
clojure -Srepro -M:jvm-core-prereq
bin/jnc -M:core-prereq
bin/jnc -M:hegel
```

The Hegel alias pins `jolt-hegel` commit
`e03127174bcaea4ffa1c0cef11bde0efa009e9dc`.

## Proposal-Jolt compatibility finding

An unadorned `deftype` currently has structural `=` on the pinned proposal
Jolt, while JVM Clojure gives it identity equality. Window cannot leave that
contract implicit, so Window and provisional Cursor declare `Object.equals` as
`identical?` and use `System/identityHashCode`. This keeps the package contract
portable without making a core change here. Generic default-`deftype` equality
parity remains a proposal-Jolt follow-up.
