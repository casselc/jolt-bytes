# Proposal-Jolt core prerequisite: satisfied

The bare-`deftype` prerequisite for `jolt.bytes` is satisfied by the rebased
proposal-Jolt checkout
`/home/chuck/ai-src/worktrees/jolt-upstream-rebase-v0.5.7`, branch
`codex/upstream-rebase-v0.5.7`, at commit
`46e1f74fc14f29283586900ef4b98c45375c0500`.

On 2026-07-27, hosted run
[30329818656](https://github.com/casselc/jolt-bytes/actions/runs/30329818656)
and a fresh local Jolt cache confirmed that the current fork and JVM Clojure
1.12.2 reference each pass all 15 portable controls:

```text
{:status :verified, :runtime :jolt, :controls 15, :failed []}
{:status :verified, :runtime :jvm,  :controls 15, :failed []}
```

This closes the specific core blocker described below. It does not change the
package's incubating status or make the provisional Cursor API stable.

## Historical failure

At proposal-Jolt commit
`edd4a2573b4e5d72f7fcc1252d760eea298cf6c1`, JVM Clojure and Jolt agreed that
Window and Cursor did not implement `ILookup`, but Jolt nevertheless treated a
bare `deftype` as an extensible field map:

| Expression | JVM Clojure 1.12.2 | proposal Jolt `edd4a257` |
| --- | --- | --- |
| `(get window :length :missing)` | `:missing` | the private length |
| `(:backing window :missing)` | `:missing` | the raw byte array |
| `(assoc window :length 9)` | throws | constructs an invalid Window |
| `(conj window [:extra 1])` | throws | adds a field |
| `(dissoc window :length)` | throws | returns a field map |
| `(count cursor)` | throws | `2` |
| `(get cursor :position :missing)` | `:missing` | the private position |
| `(contains? cursor :position)` | throws | `true` |
| `(find cursor :position)` | throws | `[:position 1]` |
| Cursor `assoc`/`conj`/`dissoc` | throw | operate on fields |

This was not cosmetic reflection. It leaked a Window's mutable backing array,
allowed ordinary persistent-map operations to construct descriptors that
bypassed checked bounds, and gave Cursor collection behavior rejected by its
selected contract.

## Landed core boundary

The prerequisite is retained after the upstream v0.5.7 rebase as three core
commits:

- `98c64ef267a9b71fce10b8c4db85728999ef4589`
  (`fix(runtime): preserve deftype opacity`) makes public generic operations
  distinguish an opaque bare `deftype` from a map-like `defrecord`;
- `914b366894277820ce8f71dd92ae10961bfca754`
  (`docs(proofs): model deftype record boundary`) records corrected, buggy, and
  non-vacuity models for the boundary; and
- `eb4274a4a11f82f80426be76c8f56070589e7fdf`
  (`fix(build): honor selected Chez toolchain`) makes the supporting smoke
  scripts use the selected Chez executable.

The checked-in Boolean model bounds the question to the record marker, public
versus explicit access, physical-key match, declared lookup handler, and
record-collection fallback. Its asserted violation is any opaque-slot leak,
declared-handler bypass, or fabricated record collection shape. On 2026-07-25,
Chiasmus verified:

- `deftype-record-boundary-corrected.smt2`: UNSAT counterexample query;
- `deftype-record-boundary-buggy.smt2`: SAT, witnessing all three failures for
  a bare type with a same-named physical slot and declared lookup handler; and
- `deftype-record-boundary-nonvacuity.smt2`: SAT, retaining record lookup,
  declared deftype lookup, explicit field access, and record-only collection
  fallback.

The 15 runtime controls are the semantic companion to that abstraction; the
model alone does not prove the complete Scheme runtime or compiler.

The runtime already had the required discriminator:
`host/chez/records.ss:174-175` defines `chez-record-type-tbl` and
`jrec-record?`, while `defrecord` alone calls `register-record-type!` at
`jolt-core/clojure/core/30-macros.clj:743`. The landed fix applies that
distinction at the important seams:

- `jrec-ref` at `host/chez/records.ss:392` exposes record fields, but an opaque
  `deftype` can answer only through an explicitly declared lookup interface;
- generic count, contains, assoc, dissoc, seq, and conj fallbacks are guarded
  by `jrec-record?` in `host/chez/records.ss`;
- redefining a record name as a bare `deftype` clears its record marker at
  `host/chez/records.ss:973-975`;
- immutable method fields are rebound through explicit `.-field` access at
  `jolt-core/clojure/core/30-macros.clj:479-484`; and
- scalar replacement performs public field folding only for shapes marked
  `:record?` at `jolt-core/jolt/passes/inline.clj:458`.

Core retains controls for a real `defrecord`, an opaque type, and a type whose
declared `ILookup` implementation must win even when its keyword matches a
physical slot. The direct controls are at `test/chez/unit.edn:1359-1366`, with
optimized method/lookup controls in `host/chez/run-inline-body.ss:44-82`.

Implementing `ILookup` in `jolt.bytes` would not have been an acceptable local
workaround: it would claim a public interface and behavior explicitly rejected
by Jolt RFD 0001.

## Durable gate

The package retains the differential gate:

```bash
clojure -Srepro -M:jvm-core-prereq
bin/jnc -M:core-prereq
```

The recorded Jolt acceptance run used:

```bash
env \
  JOLT_CACHE_DIR=/tmp/jolt-bytes-core-prereq.bU5q4c/jolt-cache \
  JOLT_AOT_CACHE=1 \
  CHEZ=/home/chuck/.local/chez-10.4.1/bin/scheme \
  bin/jnc -M:core-prereq
```

Both commands must remain 15/15 on any newer core proposed for this package.

## Identity-hash follow-up

The explicit Window/Cursor equality methods are correct and orthogonal to this
prerequisite. Proposal Jolt implements `System/identityHashCode` using Chez
`equal-hash`, and an earlier local probe observed collision-only hashes across
several distinct Windows. Collisions are legal and the mutation/map-key
controls pass, so this is not a semantic blocker. It remains a core performance
and distribution follow-up before identity-semantic objects are used heavily
as hash keys.
