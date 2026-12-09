// export-sketch-over-constrained.kstep.kts -- negative case (ADR-0133): a redundant dimension makes the sketch
// over-constrained; solve() fails in plain Kotlin (KSTEP-S-010, OVER_CONSTRAINED) before any solver runs.
val solved = sketch {
    val r = rectangle(0.0, 0.0, 40.0, 20.0)
    length(r.edges[0], 40.0)
}.solve()

stepFile(fileName = "never-written.step") { }
