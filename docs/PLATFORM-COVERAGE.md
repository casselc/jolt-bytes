# Platform coverage

The first hosted cross-platform evidence run is
[GitHub Actions run 30275971145](https://github.com/casselc/jolt-bytes/actions/runs/30275971145)
at `ba60e5188c466826fb051013c5c42a4aa2b487e1`. All seven jobs completed
successfully on 2026-07-27.

Every Jolt lane uses the proposal core fork at
`89fe46e8a826b60b69d264fab76c864881055830` and official Chez Scheme 10.4.1.
Source-mode Windows execution disables Jolt's AOT cache and invokes native Chez
directly through `host\chez\cli.ss`.

| Target | Runtime evidence | Property/proof evidence |
| --- | --- | --- |
| JVM, Linux x86-64 | 132,672 exhaustive assertions and the core-prerequisite parity gate | Both canonical Ansatz environments replayed; generated artifacts matched runtime fixtures; all three copy models had their declared UNSAT/SAT/SAT verdicts |
| Jolt, Linux x86-64 | 15 core-prerequisite assertions and 132,672 exhaustive assertions | Six 500-case Hegel properties, one 300-case state machine, and all shrink controls |
| Jolt, Linux aarch64 | Same complete runtime suite | Same complete Hegel suite |
| Jolt, macOS arm64 | Same complete runtime suite | Same complete Hegel suite |
| Jolt, macOS x86-64 | Same complete runtime suite | Same complete Hegel suite using libhegel 0.30.1 built from its pinned source because no release asset exists for this target |
| Jolt, Windows x86-64 | Same complete runtime suite in native source mode | Same complete Hegel suite |
| Jolt, Windows ARM64 | 15 core-prerequisite assertions and all 132,672 exhaustive assertions in native `tarm64nt` source mode | The exhaustive suite exercises the same checked-in Window/Cursor oracle fixtures; native Hegel is not yet claimed |

The exhaustive count decomposes into 969 valid parents, 20,349 Window slices,
2,601 Cursor reads, 4,845 accepted two-read compositions, and 825 overlapping
copy cases. The Hegel evidence covers Window construction, nested slicing,
invalid inputs, Cursor transitions, Cursor composition, overlapping copies, and
stateful mixed operations. Its deliberately wrong shrink controls reproduced
their pinned minima without flakiness.

## Boundaries

- The Ansatz kernel and generator run on the JVM. Other targets exercise the
  byte-identical generated fixtures and portable production implementation;
  they do not run Ansatz itself.
- The Windows jobs establish native source-mode behavior, not packaged `jolt`
  binaries or AOT output.
- Windows ARM64 Hegel remains withheld until jolt-hegel can verify downloaded
  artifacts without depending on the unavailable `Get-FileHash` cmdlet. The
  runtime suite is independent of that installer and therefore remains gating.
- These jobs establish the documented Window/Cursor and copy contracts. They do
  not establish exclusive ownership of mutable backing arrays or native
  operation leases.
