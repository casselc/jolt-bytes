# Ansatz byte-window oracle spike

This bounded JVM development tool is the canonical source of the Ansatz
evidence exercised by `jolt-bytes`. It tests whether Ansatz adds useful,
independent evidence to the byte-window contract. It is not a Jolt runtime
dependency, a portable compiler, or by itself a proof that the production
`jolt.bytes/Window` implementation is correct.

The spike pins:

- Clojure `1.12.2` for elaboration and the generated-JVM differential lane;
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

`generate` and `verify` both:

1. verify the exact Maven JAR and bundled-environment digests;
2. replay all 2,997 bundled declarations through the Java kernel;
3. route Quot declarations through `TypeChecker/checkConstant`, avoiding
   Ansatz 0.2.75's `replay/replay` Quot-validation bypass;
4. install and kernel-check two geometry definitions plus endpoint and
   constructive-containment theorems over unbounded naturals;
5. walk their transitive declaration closure and reject axioms, foreign or
   partial holes, opaque declarations, Quot, unsafe declarations, missing
   bodies, and unresolved constants;
6. require the optimizer hook, codegen registry, and environment codegen
   extensions to remain empty; and
7. check every bounded row against plain arithmetic, kernel reduction, and the
   hook-free generated JVM functions.

The generated artifacts are:

- `resources/byte-window-slices-v1.edn`: all 969 valid parent descriptors and
  all 20,349 valid slices for capacities `0..16`;
- `resources/proof-closure-v1.edn`: the audited transitive proof closure; and
- `provenance.edn`: pins, digests, controls, claims, and explicit non-claims.

The manifest also records theorem-hypothesis-to-generator mapping,
conclusion-to-assertion mapping, pending runtime property and shrink-control
vars, runtime-only obligations, and SHA-256 digests of an injective,
versioned canonical encoding of the complete kernel type and value for every
local proof root. The encoder preserves literal contents, names, universe
levels, and binder information, and fails closed on metadata, free variables,
metavariables, or unknown expression forms. Pending status does not erase
stable identities.

The buggy control preserves parent `[0,1)` with empty-tail slice `[1,1)`.
`child length = end` produces child `[1,2)`, while the corrected result is the
empty child `[1,1)`. The full capacity-16 window remains the non-vacuity
control.

## Why the theorem uses constructive witnesses

The originally proposed direct theorem starts from `start <= end` and needs
`Nat.add_sub_of_le` to establish `start + (end - start) = end`. That imported
lemma's transitive proof closure crosses:

```text
Nat.add_sub_of_le -> eq_self -> eq_true -> propext
```

`propext` is an axiom, so the spike rejects that proof under its selected trust
boundary. It does not quietly whitelist the dependency.

Ansatz represents its public `foreign` escape hatch as a kernel axiom. The
closure audit therefore rejects the shared `:axiom` declaration shape, and its
negative controls exercise both semantic labels.

The accepted proof slice instead makes the arithmetic evidence explicit:

```text
start + child-length = end
end + tail = parent-length
(offset + parent-length) + room = capacity
```

From those hypotheses, Ansatz proves endpoint preservation and returns
`tail + room` as a constructive containment certificate. The bounded oracle
constructs and checks all three equalities for every one of its 20,349 rows.
This is useful proof evidence, but it is not a proof that every unbounded
inequality-domain input admits those witnesses. The manifest records the
rejected dependency path and explicitly lists that conversion as unproved.

## Trust boundary

The kernel checks the imported environment, definitions, and theorem proof
terms. The EDN is then regenerated independently and checked against kernel
reduction. This does **not** establish that Ansatz's Clojure code generator is
semantics-preserving; its output is only one differential lane. It does not
establish Nat-to-machine-integer fidelity, Jolt extraction, mutable backing
identity, alias safety, leases, concurrency, or native lifecycle behavior.

No file in this spike generates executable Hegel code. The property draft under
`pending/` is retained as historical provenance and remains outside every
classpath. The implemented runtime laws and shrink control are now owned by
`../../test/hegel/jolt/bytes/hegel_runner.clj`. From the package root,
`bin/verify-ansatz` reruns this generator and refuses any difference between
these outputs and the runtime fixtures under `test/resources`.
