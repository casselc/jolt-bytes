# Ansatz immutable Cursor oracle spike

This bounded JVM development tool is the canonical source of the Ansatz
evidence exercised by `jolt-bytes`. It tests whether Ansatz provides useful,
independent evidence for a narrow immutable read cursor over a previously
validated byte `Window`. The model is only `{limit, position}` over natural
numbers. It does not implement `jolt.bytes/Cursor`, mutate storage, or become a
Jolt runtime dependency.

The spike pins the same proof environment as the completed Window oracle:

- Clojure `1.12.2`;
- `org.replikativ/ansatz` `0.2.75`;
- source commit
  `d58b619b18f66c5cc05f684043e3d8978c568d81`;
- published JAR SHA-256
  `c07f00e04e842d8c34d042e8c272020ffea55ae9cf2bf806717290c071e400db`;
  and
- bundled `ansatz/init-medium.ndjson.gz` SHA-256
  `510395fdd65ece3e7aa3f62549071da6a3ea0136c6fcd279697172797914c60f`.

Run from this directory with Java 21 or newer:

```bash
clojure -Srepro -P
clojure -Srepro -J-Xmx4g -M:generate
clojure -Srepro -J-Xmx4g -M:verify
```

The Jolt-only portable-reference gate has no Ansatz dependency:

```bash
cd runtime-gate
joltc -M:test
clojure -Srepro -M:jvm-test
# With the proposal fork and jolt-net wrapper checkouts selected:
JOLT_PWD="$PWD" JOLT_UPSTREAM=/path/to/jolt-fork \
  /path/to/jolt-net/bin/jnc -M:hegel
```

The Hegel alias pins reviewed jolt-hegel commit
`e03127174bcaea4ffa1c0cef11bde0efa009e9dc`. It runs 500 transition cases,
500 composition/split cases, and the deliberate failure-consumption shrink
control against the portable reference. The actual `jolt.bytes` comparison
remains pending.

`generate` and `verify` both:

1. verify the exact Ansatz JAR and bundled-environment digests;
2. replay all 2,997 bundled declarations through the Java kernel, including
   explicit `TypeChecker/checkConstant` validation for Quot;
3. install and kernel-check four Cursor definitions and five admitted
   theorems;
4. audit their complete transitive closure, rejecting axioms/foreign holes,
   opaque declarations, Quot, unsafe or partial declarations, missing bodies,
   and unresolved constants;
5. require every optional optimizer and code-generation seam to remain empty;
6. exhaust all 2,601 `(limit, position, size)` rows for limits and sizes
   `0..16`, including successful and insufficient-input reads;
7. exhaust all 4,845 valid two-read compositions in that same limit domain;
   and
8. compare plain arithmetic, kernel reduction, hook-free Ansatz-generated JVM
   functions, and a separately hand-written portable Clojure reference.

The model establishes:

- inclusive acceptance exactly when `position + size <= limit`;
- advancement by exactly `size` after acceptance;
- containment through an explicit natural-number tail witness;
- failure commits the original position and exposes no partial span;
- zero-size reads are identity;
- exact-tail reads end at the limit with zero remaining; and
- two accepted reads equal one combined read, with the two spans forming an
  exact split of the combined half-open span.

The direct unbounded theorem
`remaining(next(position,size),limit) = tail`, given
`next(position,size) + tail = limit`, kernel-checks through
`Nat.add_sub_cancel_left` but is not admitted by this spike: that lemma's
80-constant closure reaches `propext`. Exact remaining and exact-tail behavior
therefore remain exhaustive bounded oracle claims, not unbounded theorem
claims.

`resources/byte-cursor-reads-v1.edn` is the bounded decision table.
`resources/cursor-proof-closure-v1.edn` records the audited proof closure.
`provenance.edn` pins their hashes, every proof root's canonical kernel-term
hash, the portable reference hash, controls, claims, and omissions.

## Controls

The same bounded violation query is empty for the corrected reference
(`:unsat`). Two deliberately wrong semantics remain observable (`:sat`):

- a failed read commits `position + size`; and
- acceptance uses `< limit`, incorrectly rejecting inclusive boundaries.

Non-vacuity witnesses retain a successful zero read, a successful full
limit-16 read, and an insufficient-input read. Trust-boundary controls also
prove that axioms/foreign declarations, opaque declarations, Quot, partial or
unsafe definitions, and optional code-generation seams would be rejected.

## Trust boundary

The kernel checks the imported environment, definitions, and theorem terms.
The EDN is regenerated and differentially checked. This is not a proof that
Ansatz code generation is semantics-preserving, nor a proof of a future
runtime implementation.

The natural-number model assumes `0 <= position <= limit` and `size >= 0`.
Negative values, invalid cursor construction, fixed-width overflow, backing
alias observation, native-memory lifetime, concurrency, allocation, and
throughput remain runtime obligations. The Cursor limit is intended to be a
separately validated Window's count; this spike does not prove the integration
between those two future runtime types.

The retained isolated runtime gate checks the portable reference and its exact
`{:limit 0 :position 0 :size 1}` shrink minimum. The draft under `pending/` is
historical provenance and remains outside every classpath. The production
Cursor comparison, composition properties, and shrink controls are now owned
by `../../test/hegel/jolt/bytes/hegel_runner.clj`. From the package root,
`bin/verify-ansatz` reruns this generator and refuses any difference between
these outputs and the runtime fixtures under `test/resources`.
