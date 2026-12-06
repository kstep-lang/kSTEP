package dev.kstep.constraints.planegcs

/**
 * The tagged-union "kind" values [dev.kstep.constraints.PlaneGcsSolver] encodes each
 * [dev.kstep.constraints.SketchConstraint] into before crossing the JNI boundary (see
 * [PlaneGcsBridge.nativeSolveConstraints]'s KDoc for the full wire-format table). [nativeValue]
 * MUST match `kstep_planegcs_bridge.cpp`'s own `switch` over this same integer exactly -- this enum
 * and that `switch` are two independent, hand-synchronized copies of the same contract; a mismatch
 * here silently routes a constraint to the wrong PlaneGCS constructor natively instead of failing
 * to compile, which is why every entry below is cross-referenced against `docs/adr/ADR-0007-
 * planegcs-additional-constraint-types.adoc`'s wire-format table in code review.
 *
 * Internal: this is an implementation detail of the Kotlin<->native encoding, never part of the
 * public [dev.kstep.constraints.PlaneGcsSolver] API surface.
 *
 * @property nativeValue the raw `int` sent to native code as one entry of `constraintKinds`.
 * @property scalarArity how many of the two `constraintScalars` slots this kind uses (scalar
 *   unknowns such as radii, see `docs/adr/ADR-0032`); the rest must be exactly `-1`.
 * @property arity how many of the four `constraintPoints` slots this kind actually uses; the
 *   remaining `4 - arity` slots must be encoded as exactly `-1` (see [POINT_SLOTS]).
 */
internal enum class NativeConstraintKind(
    val nativeValue: Int,
    val arity: Int,
    val scalarArity: Int = 0,
) {
    P2P_DISTANCE(nativeValue = 0, arity = 2),
    P2P_COINCIDENT(nativeValue = 1, arity = 2),
    HORIZONTAL(nativeValue = 2, arity = 2),
    VERTICAL(nativeValue = 3, arity = 2),
    POINT_ON_LINE(nativeValue = 4, arity = 3),
    PARALLEL(nativeValue = 5, arity = 4),
    PERPENDICULAR(nativeValue = 6, arity = 4),
    RADIUS(nativeValue = 7, arity = 0, scalarArity = 1),
    EQUAL_SCALAR(nativeValue = 8, arity = 0, scalarArity = 2),
    POINT_ON_CIRCLE(nativeValue = 9, arity = 2, scalarArity = 1),
    TANGENT_LINE_CIRCLE(nativeValue = 10, arity = 3, scalarArity = 1),
    TANGENT_CIRCLE_CIRCLE(nativeValue = 11, arity = 2, scalarArity = 2),
    L2L_ANGLE(nativeValue = 12, arity = 4),
    P2P_ANGLE(nativeValue = 13, arity = 2),
    COORDINATE_X(nativeValue = 14, arity = 1),
    COORDINATE_Y(nativeValue = 15, arity = 1),
    ;

    internal companion object {
        /**
         * Fixed number of point-index slots reserved per constraint in `constraintPoints`,
         * regardless of that constraint's actual [arity] -- see
         * [PlaneGcsBridge.nativeSolveConstraints]'s KDoc for why 4 was chosen: it was sized ahead
         * of need, back when the maximum arity in use was 3 (`POINT_ON_LINE`), specifically to
         * cover [PARALLEL]/[PERPENDICULAR] without a second wire-format change -- see
         * `docs/adr/ADR-0014-planegcs-parallel-and-perpendicular.adoc`, which is the first ADR to
         * actually spend that headroom (both new kinds fill all four slots).
         */
        const val POINT_SLOTS: Int = 4

        /** Sentinel written into an unused `constraintPoints` slot; see [POINT_SLOTS]. */
        const val UNUSED_POINT_SLOT: Int = -1

        /** Number of scalar-index slots per constraint in `constraintScalars`. */
        const val SCALAR_SLOTS: Int = 2

        /** Sentinel written into `constraintParams` for a kind that takes no scalar parameter. */
        const val UNUSED_PARAM: Double = 0.0
    }
}
