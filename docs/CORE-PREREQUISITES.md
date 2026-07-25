# Proposal-Jolt core prerequisite

`jolt.bytes` is not ready to claim its selected portable surface at proposal
Jolt commit `edd4a257`. The bounds, traversal, oracle, and Hegel gates pass, but
the runtime still treats a bare `deftype` as an extensible field map even when
the value declares no map interfaces.

JVM Clojure and proposal Jolt agree that Window and Cursor do not implement
`ILookup`. They then diverge:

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

This is not only cosmetic reflection. It leaks a Window's mutable backing array
and lets ordinary persistent-map operations construct descriptors that bypass
all checked bounds. Cursor also has collection behavior despite its selected
no-collection contract.

The runtime already has the right discriminator:
`host/chez/records.ss:167` defines `jrec-record?`, and only `defrecord`
registers its type through `register-record-type!`
(`jolt-core/clojure/core/30-macros.clj:733`). The leaking paths that still
treat every `jrec` as a record include:

- `jolt-get-dispatch` at `host/chez/collections.ss:495` and `jrec-ref` at
  `host/chez/records.ss:375`;
- the all-`jrec` count, contains, assoc, dissoc, keys/vals, and conj fallbacks
  beginning at `host/chez/records.ss:566`, `:590`, `:618`, `:635`, `:669`, and
  `:696`; and
- record-shaped printing at `host/chez/records.ss:717`.

The core fix must distinguish bare `deftype` from `defrecord`:

- bare deftype values follow JVM behavior for `get`, keyword invocation,
  `count`, `contains?`, `find`, `assoc`, `conj`, and `dissoc`;
- actual defrecords retain their map-like behavior; and
- compiled direct field access used inside a type or namespace remains
  available without becoming public `ILookup`.

There are two compiler-side guards as well. Immutable deftype method fields are
currently rebound through public `(get instance :field)` in
`jolt-core/clojure/core/30-macros.clj:478`; they must use explicit field access
before public `get` stops exposing raw fields. Record-shape materialization and
scalar replacement must also carry the record/deftype kind so an optimized
public keyword lookup cannot fold a bare-deftype field read. The relevant
scalar-replacement path begins at
`jolt-core/jolt/passes/inline.clj:438`. The supposed deftype control in
`host/chez/run-inline-body.ss:44` currently constructs a `defrecord`, so it
does not cover this distinction.

Do not repair this in `jolt.bytes` by implementing `ILookup`: that would claim
an interface and public behavior explicitly rejected by RFD 0001.

The durable differential gate is:

```bash
clojure -Srepro -M:jvm-core-prereq  # passes 15/15
bin/jnc -M:core-prereq              # currently exits 1
```

After the core slice lands, both commands must pass before the package's main
Jolt gate is considered an acceptance gate.

The core parity matrix should additionally retain a real `defrecord` with full
map behavior and a bare type that explicitly implements `ILookup`; the latter
must call its `valAt` implementation even when the lookup keyword matches a
physical field.

## Identity-hash follow-up

The explicit Window/Cursor equality methods are correct and orthogonal to this
blocker. Proposal Jolt currently implements `System/identityHashCode` using
Chez `equal-hash`, however, and a local probe observed collision-only hashes
across several distinct Windows. Collisions are legal and the mutation/map-key
controls pass, so this is not a semantic blocker. It should be fixed in core
before identity-semantic objects are used heavily as hash keys.
