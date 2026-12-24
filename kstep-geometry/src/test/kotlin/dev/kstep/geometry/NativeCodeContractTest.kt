package dev.kstep.geometry

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/** Pins the hand-synchronized enum codes shared with `kstep_occt_bridge.cpp`. */
class NativeCodeContractTest :
    StringSpec({
        "BooleanOperation native codes match nativeBooleanOp" {
            BooleanOperation.UNION.nativeCode shouldBe 0
            BooleanOperation.CUT.nativeCode shouldBe 1
            BooleanOperation.COMMON.nativeCode shouldBe 2
        }

        "RevolveAxis native codes match nativeRevolveProfile" {
            RevolveAxis.X.nativeCode shouldBe 0
            RevolveAxis.Y.nativeCode shouldBe 1
        }

        "the revolve axis side tolerance matches the native bridge source" {
            val cpp = java.io.File("src/main/cpp/kstep_occt_bridge.cpp").readText()
            val value = Regex("""constexpr double kRevolveAxisSideTolerance = ([0-9.eE+-]+);""").find(cpp)!!
            value.groupValues[1].toDouble() shouldBe OcctKernel.REVOLVE_AXIS_SIDE_TOLERANCE

            fun constant(name: String) =
                Regex("""constexpr double $name = ([0-9.eE+-]+);""").find(cpp)!!.groupValues[1].toDouble()
            constant("kMaxConeSlenderness") shouldBe OcctKernel.MAX_CONE_SLENDERNESS
            constant("kMaxSphereRadius") shouldBe OcctKernel.MAX_SPHERE_RADIUS
            constant("kMaxTorusMajorRadius") shouldBe OcctKernel.MAX_TORUS_MAJOR_RADIUS
            constant("kMaxTorusSlenderness") shouldBe OcctKernel.MAX_TORUS_SLENDERNESS
        }

        "the B-spline surface limits match the native bridge source (ADR-0182)" {
            val cpp = java.io.File("src/main/cpp/kstep_occt_bridge.cpp").readText()

            fun intConstant(name: String) =
                Regex("""constexpr int $name = ([0-9]+);""").find(cpp)!!.groupValues[1].toInt()

            fun constant(name: String) =
                Regex("""constexpr double $name = ([0-9.eE+-]+);""").find(cpp)!!.groupValues[1].toDouble()
            intConstant("kMaxBsplinePointsPerDirection") shouldBe OcctKernel.MAX_BSPLINE_POINTS_PER_DIRECTION
            intConstant("kMaxBsplinePoints") shouldBe OcctKernel.MAX_BSPLINE_POINTS
            intConstant("kMinBsplinePointsPerDirection") shouldBe OcctKernel.MIN_BSPLINE_POINTS_PER_DIRECTION
            intConstant("kMaxBsplineDegree") shouldBe OcctKernel.MAX_BSPLINE_DEGREE
            constant("kMinBsplineWeight") shouldBe OcctKernel.MIN_BSPLINE_WEIGHT
            constant("kMaxBsplineWeight") shouldBe OcctKernel.MAX_BSPLINE_WEIGHT
            constant("kMinBsplineKnotGap") shouldBe OcctKernel.MIN_BSPLINE_KNOT_GAP
            constant("kBsplineFaceTolerance") shouldBe OcctKernel.BSPLINE_FACE_TOLERANCE
        }

        "helix limits match the native bridge source (ADR-0183)" {
            val cpp = java.io.File("src/main/cpp/kstep_occt_bridge.cpp").readText()

            fun constant(name: String) =
                Regex("""constexpr double $name = ([0-9.eE+-]+);""").find(cpp)!!.groupValues[1].toDouble()
            constant("kMaxHelixTurns") shouldBe OcctKernel.MAX_HELIX_TURNS
        }

        "cone, sphere, torus and revolve-about-line symbols exist on both sides" {
            val cpp = java.io.File("src/main/cpp/kstep_occt_bridge.cpp").readText()
            val declared =
                dev.kstep.geometry.occt.OcctBridge::class.java.declaredMethods
                    .map { it.name }
                    .toSet()
            listOf(
                "nativeMakeCone",
                "nativeMakeSphere",
                "nativeMakeTorus",
                "nativeMakeBsplineSurface",
                "nativeMakeHelix",
                "nativeRevolveProfileLine",
                "nativeRevolveProfileLineNamed",
                "nativeRevolveRegionLine",
                "nativeRevolveRegionLineNamed",
            ).forEach { name ->
                (name in declared) shouldBe true
                cpp.contains("Java_dev_kstep_geometry_occt_OcctBridge_$name(") shouldBe true
            }
        }

        "pocket query kinds and the G3 symbols match the native bridge source" {
            val cpp = java.io.File("src/main/cpp/kstep_occt_bridge.cpp").readText()

            fun constant(name: String) = Regex("""constexpr int $name = ([0-9]+);""").find(cpp)!!.groupValues[1].toInt()
            constant("kPocketKindCorner") shouldBe POCKET_KIND_CORNER
            constant("kPocketKindWall") shouldBe POCKET_KIND_WALL
            constant("kPocketKindFloor") shouldBe POCKET_KIND_FLOOR
            listOf(
                "nativePocketShapeNamed",
                "nativeDraftShapeTracked",
                "nativeThickenShapeTracked",
                "nativeRecessShape",
                "nativeRecessShapeTracked",
            ).forEach { name ->
                cpp.contains("Java_dev_kstep_geometry_occt_OcctBridge_$name(") shouldBe true
            }
        }

        "the revolution axes symbol and cap match the native bridge source" {
            val cpp = java.io.File("src/main/cpp/kstep_occt_bridge.cpp").readText()
            val declared =
                dev.kstep.geometry.occt.OcctBridge::class.java.declaredMethods
                    .map { it.name }
                    .toSet()
            ("nativeShapeRevolutionAxes" in declared) shouldBe true
            cpp.contains("Java_dev_kstep_geometry_occt_OcctBridge_nativeShapeRevolutionAxes(") shouldBe true
            Regex("""constexpr int kMaxRevolutionFaces = ([0-9]+);""").find(cpp)!!.groupValues[1].toInt() shouldBe
                OcctKernel.MAX_REVOLUTION_FACES
        }

        "recess constants match the native bridge source" {
            val cpp = java.io.File("src/main/cpp/kstep_occt_bridge.cpp").readText()

            fun constant(name: String) = Regex("""constexpr int $name = ([0-9]+);""").find(cpp)!!.groupValues[1].toInt()
            constant("kMaxRecessInputFaces") shouldBe OcctKernel.MAX_RECESS_INPUT_FACES
            constant("kMaxRecessFaces") shouldBe OcctKernel.MAX_RECESS_FACES
        }

        "open pocket constants match the native bridge source" {
            val cpp = java.io.File("src/main/cpp/kstep_occt_bridge.cpp").readText()

            fun constant(name: String) =
                Regex("""constexpr\s+\w+\s+$name\s*=\s*([0-9.eE+-]+);""").find(cpp)!!.groupValues[1].toDouble()
            constant("kPocketOpenFlag") shouldBe OcctKernel.POCKET_MODE_OPEN_FLAG.toDouble()
            constant("kMinOpenPocketFeature") shouldBe OcctKernel.MIN_OPEN_POCKET_FEATURE
            constant("kMaxOpenPocketProfilePoints") shouldBe OcctKernel.MAX_OPEN_POCKET_PROFILE_POINTS.toDouble()
            cpp.contains("mode < 0 || mode > (kPocketThrough | kPocketOpenFlag)") shouldBe true
        }

        "sweep and loft constants and symbols match the native bridge source" {
            val cpp = java.io.File("src/main/cpp/kstep_occt_bridge.cpp").readText()

            fun constant(name: String) =
                Regex("""constexpr\s+\w+\s+$name\s*=\s*([0-9.eE+-]+);""").find(cpp)!!.groupValues[1].toDouble()
            constant("kMinSweepLoftFeature") shouldBe OcctKernel.MIN_SWEEP_LOFT_FEATURE
            constant("kBooleanVerifyExtent") shouldBe OcctKernel.BOOLEAN_VERIFY_EXTENT
            constant("kBooleanVolumeTolerance") shouldBe OcctKernel.BOOLEAN_VOLUME_TOLERANCE
            constant("kMaxSweepPathSegments") shouldBe OcctKernel.MAX_SWEEP_PATH_SEGMENTS.toDouble()
            constant("kMaxSweepLateralFaces") shouldBe OcctKernel.MAX_SWEEP_LATERAL_FACES.toDouble()
            constant("kMaxSweepSlenderness") shouldBe OcctKernel.MAX_SWEEP_SLENDERNESS
            constant("kSweepBendClearance") shouldBe OcctKernel.SWEEP_BEND_CLEARANCE
            constant("kSweepTangentTolerance") shouldBe OcctKernel.SWEEP_TANGENT_TOLERANCE
            constant("kMaxLoftSections") shouldBe OcctKernel.MAX_LOFT_SECTIONS.toDouble()
            constant("kMaxLoftSegments") shouldBe OcctKernel.MAX_LOFT_SEGMENTS.toDouble()
            constant("kMaxLoftLateralFaces") shouldBe OcctKernel.MAX_LOFT_LATERAL_FACES.toDouble()
            constant("kMaxLoftSlenderness") shouldBe OcctKernel.MAX_LOFT_SLENDERNESS
            constant("kMaxLoftScaleRatio") shouldBe OcctKernel.MAX_LOFT_SCALE_RATIO
            val declared =
                dev.kstep.geometry.occt.OcctBridge::class.java.declaredMethods
                    .map { it.name }
                    .toSet()
            listOf("nativeSweepRegion", "nativeLoft", "nativeSweepRegionNamed", "nativeLoftNamed").forEach { name ->
                (name in declared) shouldBe true
                cpp.contains("Java_dev_kstep_geometry_occt_OcctBridge_$name(") shouldBe true
            }
        }

        "loft naming query strides and the naming limits match the native bridge source (ADR-0129)" {
            val cpp = java.io.File("src/main/cpp/kstep_occt_bridge.cpp").readText()

            fun constant(name: String) =
                Regex("""constexpr\s+\w+\s+$name\s*=\s*(\d+)""").find(cpp)!!.groupValues[1].toInt()
            constant("kLoftVertexQueryStride") shouldBe 3
            constant("kLoftSegmentQueryStride") shouldBe 7
            constant("kMaxNamingVertices") shouldBe OcctKernel.MAX_NAMING_SOURCES
            constant("kMaxNamingSegments") shouldBe OcctKernel.MAX_NAMING_SOURCES
            val queries =
                resolveLoftSources(
                    listOf(
                        LoftSection(ProfileLoop(listOf(ProfileSegment.Circle(ProfilePoint(0.0, 0.0), 1.0))), 0.0),
                        LoftSection(ProfileLoop(listOf(ProfileSegment.Circle(ProfilePoint(0.0, 0.0), 1.0))), 1.0),
                    ),
                    listOf(LoftEdge(0, 0), LoftEdge(1, 0)),
                )
            queries.segmentQuery().size shouldBe 2 * constant("kLoftSegmentQueryStride")
        }

        "derived naming constants match the native bridge source" {
            val cpp = java.io.File("src/main/cpp/kstep_occt_bridge.cpp").readText()

            fun constant(name: String) =
                Regex("""constexpr\s+\w+\s+$name\s*=\s*(\d+)""").find(cpp)!!.groupValues[1].toInt()
            constant("kMaxDerivedQueries") shouldBe OcctKernel.MAX_DERIVED_QUERIES
            constant("kDerivedKindEdge") shouldBe DERIVED_KIND_EDGE
            constant("kDerivedKindFace") shouldBe DERIVED_KIND_FACE
            DERIVED_KIND_EDGE shouldBe 0
            DERIVED_KIND_FACE shouldBe 1
            constant("kMaxHistoryInts") shouldBe OcctKernel.MAX_HISTORY_INTS
            OcctKernel.MAX_DERIVED_QUERIES shouldBe 4096
            OcctKernel.MAX_NAMING_SOURCES shouldBe 1024
        }

        "shell and query constants match the native bridge source" {
            val cpp = java.io.File("src/main/cpp/kstep_occt_bridge.cpp").readText()

            fun constant(name: String) =
                Regex("""constexpr\s+\w+\s+$name\s*=\s*(\d+)""").find(cpp)!!.groupValues[1].toInt()
            constant("kShellInward") shouldBe ShellDirection.INWARD.nativeCode
            constant("kShellOutward") shouldBe ShellDirection.OUTWARD.nativeCode
            constant("kMaxShellInputFaces") shouldBe OcctKernel.MAX_SHELL_INPUT_FACES
            constant("kMaxShellOpenFaces") shouldBe OcctKernel.MAX_SHELL_OPEN_FACES
            constant("kMaxNearestCandidates") shouldBe OcctKernel.MAX_NEAREST_CANDIDATES
            constant("kMaxQueryVertices") shouldBe OcctKernel.MAX_QUERY_VERTICES
            constant("kDistanceKindEdge") shouldBe dev.kstep.geometry.select.SubShapeKind.EDGE.nativeCode
            constant("kDistanceKindFace") shouldBe dev.kstep.geometry.select.SubShapeKind.FACE.nativeCode
        }
    })
