# Proof and oracle evidence

This package implements the Window and provisional Cursor contracts selected
by Jolt RFD 0001. This note records what the checked artifacts establish, what
the runtime gates add, and what remains outside either claim.

## Pinned sources

The original proof artifacts came from `casselc/jolt` branch
`spike/ansatz-cursor-oracle`, commit
`e970912ef70895169ef146ccfc857ac16d8f29d3`. Their complete generator sources,
proof closures, bounded decision tables, portable reference, and immutable
provenance now live in this repository under
`spikes/ansatz-window-oracle` and `spikes/ansatz-cursor-oracle`; the old Jolt
worktree is provenance, not a build input. The implementation was developed
against the original proposal stack and revalidated after its upstream v0.5.7
rebase against
`/home/chuck/ai-src/worktrees/jolt-upstream-rebase-v0.5.7`, branch
`codex/upstream-rebase-v0.5.7`, at proposal-Jolt commit
`46e1f74fc14f29283586900ef4b98c45375c0500`. The proof-source custody and
runtime surface are present through package commit
`a07ebf0f84c81f9f3a172aa1ac3887c0ef04b743`.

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

`test/resources/jolt/bytes/oracle/sources.edn` pins the original source commit,
every canonical generator and portable-reference path and digest, plus every
generated artifact byte count and digest.
`bin/verify-oracle-sync` requires the generator outputs and runtime fixtures to
be byte-identical, then `bin/verify-oracle-digests` checks the committed
evidence before runtime execution. `bin/verify-ansatz` performs a fresh strict
kernel replay and differential verification for both oracles before running
those synchronization gates.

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
- the exact eight-Var public namespace surface, with generated raw constructors
  and Jolt's callable type tokens private;
- identity rather than content equality for Window;
- invalid cursor positions and read sizes;
- exact-tail and zero reads; and
- overflow-safe rejection of a `Long/MAX_VALUE` request before position
  addition.

On the pinned proposal fork both complete suites report 132,672 assertions.
The JVM Clojure 1.12.2 lane reports the same count and result.

The separate bare-deftype prerequisite gate also passes 15/15 controls on both
the JVM and the pinned proposal Jolt. The core boundary fix, historical
failures, source anchors, and bounded corrected/buggy/non-vacuity models are
recorded in [`CORE-PREREQUISITES.md`](CORE-PREREQUISITES.md). This removes the
previous core blocker; it does not stabilize the provisional Cursor API.

## Core representation-boundary evidence

Core commit `98c64ef267a9b71fce10b8c4db85728999ef4589` distinguishes
opaque bare `deftype` values from map-like `defrecord` values at public runtime
and compiler-optimization seams. Commit
`914b366894277820ce8f71dd92ae10961bfca754` records a bounded Boolean
counterexample query and its controls under
`test/chez/formal/deftype-record-boundary-*.smt2`.

The modeled domain contains the record marker, public versus explicit access,
physical-key match, declared `ILookup`, and record-collection fallback. A
violation is defined bidirectionally as a private-slot leak, lookup-handler
bypass, or fabricated record collection shape. Chiasmus verification on
2026-07-25 reports:

- corrected counterexample query: UNSAT;
- deliberately shape-first implementation: SAT, with an opaque type leaking its
  slot, bypassing its declared handler, and receiving record fallback; and
- non-vacuity control: SAT, with record lookup, declared lookup, explicit field
  access, and record-only collection behavior all reachable.

This is a bounded abstraction, not a proof of the Scheme implementation. The
portable 15/15 differential gate and the 132,672-assertion JVM/Jolt suites are
its executable semantic companions.

## Whole-Window copy

`copy-into!` composes a validated Window with core's overlap-safe
`System/arraycopy`. It validates the target offset and compares the source
length with the remaining target capacity before adding them, avoiding a
fixed-width overflow-shaped false success.

The bounded model in
`proofs/models/window-copy-bounds-corrected.smt2` asks for any source or
destination range escape after the implementation accepts. Chiasmus/Z3 reports
UNSAT with this core:

```text
source_window_definition
validated_source_window
destination_definition
evaluator_definition
escape_definition
violation_definition
violation_query
```

The one-fault control omits the destination length-fit check and remains SAT:
a one-byte valid source copied at offset zero into a zero-capacity target.
The non-vacuity model is SAT with a nonempty exact-tail in-place overlap:
capacity `3`, source `[0,2)`, and target offset `1`.

These arithmetic models establish only range geometry. The JVM/Jolt bounded
runtime gate executes all 825 valid in-place cases through capacity `8` against
snapshot/memmove semantics. Hegel adds 500 larger overlapping cases. Core's
`System/arraycopy` implementation and mutable aliases remain runtime trust
boundaries.

## Stateful composition

A separate 300-case Hegel state machine starts from a fresh mutable backing,
Window, Cursor, and immutable octet model for every case. Its stable rules
interleave:

- overlap-safe copies anywhere in the backing array;
- accepted Cursor reads from the current Window;
- deliberately oversized reads which must leave the exact Cursor unchanged;
  and
- nested slicing followed by a freshly positioned Cursor.

After every applied rule, the invariant compares the complete mutable backing
with a snapshot-copy model, the aliased Window with the corresponding model
subvector, and Cursor position/remaining state with the current Window. The
pinned run also requires observed copy-then-read and copy-then-slice traces, so
the lane cannot pass by exercising each operation only in isolation.

Its semantic control substitutes a forward byte-at-a-time overlap model for
snapshot semantics. Hegel reproducibly shrinks that failure to the single rule
trace `[:copy-forward]` with `:flaky? false`. This is runtime composition
evidence, not a new theorem: it joins the existing Cursor transition proof and
copy geometry models at their mutable-alias trust boundary.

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
- validity of values manufactured through direct host constructors or explicit
  field interop outside the public Clojure API;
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
bin/verify-copy-models
bin/verify-oracle-sync
bin/verify-ansatz
```

The Hegel alias pins the public `chucklehead-dev/jolt-hegel` repository at
`c406e6a85e9902dd89a42a3abce3d6161e5cd406`.

## Proposal-Jolt compatibility finding

The pinned core now makes an unadorned `deftype` opaque to generic map
operations, but it still gives two separately constructed same-field values
structural `=`, while JVM Clojure gives them identity equality. Window cannot
leave that contract implicit, so Window and provisional Cursor declare
`Object.equals` as `identical?` and use `System/identityHashCode`. Generic
default-`deftype` equality parity remains a proposal-Jolt follow-up.

The package also marks the generated `->Window` and `->Cursor` Vars private.
Because Jolt represents each type token as a callable Var while the JVM
resolves it as a Class, the package conditionally marks Jolt's `Window` and
`Cursor` type-token Vars private too. That protects the advertised Clojure
namespace surface, not the representation against deliberate direct class
construction or reflection; such host interop is outside the checked API
contract.
