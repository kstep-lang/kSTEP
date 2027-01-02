// kSTEP OCCT JNI bridge.
//
// A deliberately small, hand-written JNI shim around a system-installed OpenCASCADE Technology
// (OCCT) library -- see docs/adr/ADR-0005-occt-jni-bridge.adoc for why this exists instead of a
// generated binding (JavaCPP, occjava, Panama/FFM), what it covers in this wave (a box primitive,
// its B-Rep topology/volume, and STEP export), and OCCT's own license/provenance. kSTEP does not
// vendor OCCT itself anywhere in this repository -- this file only *links against* a system
// installation (Ubuntu `libocct-*-dev` packages) at build time; see kstep-geometry/build.gradle.kts.
//
// Every exported function below is `extern "C"` (no C++ name mangling -- JNI symbol resolution is
// by an exact, JNI-convention-mangled name computed from the *Java* declaring class and method
// name; see the `Java_dev_kstep_geometry_occt_OcctBridge_*` names below, and note that `OcctBridge`
// is a plain Kotlin `object` without `@JvmStatic`/`companion object`, so every native method is an
// *instance* method taking a `jobject` second parameter -- verify with
// `nm -D --defined-only <library>.so` after any signature change) and follows two invariants
// throughout:
//
//   1. No C++ exception ever crosses back across the JNI boundary. Standard_Failure (OCCT's own
//      exception hierarchy), std::exception, and a bare `catch (...)` are all caught inside every
//      exported function and translated into a Java exception via throwJava() before returning --
//      an uncaught C++ exception propagating out of a JNI-called function is undefined behavior
//      (typically process abort()), not something Java code could ever catch.
//   2. Every native shape handle is validated against g_shapes before use. An unknown/stale handle
//      throws a Java IllegalStateException and the function returns immediately -- the raw pointer
//      is NEVER dereferenced in that case, so a caller passing a bad handle cannot crash the JVM
//      (see lookupOrThrow()/nativeReleaseShape() below).
//
// Deliberately NOT called anywhere in this file: OSD::SetSignal(). It installs OS-level signal
// handlers that collide with the JVM's own SIGSEGV/SIGBUS handlers, turning a recoverable OCCT
// error into a JVM crash instead of a catchable exception -- the opposite of invariant 1 above.
#include <jni.h>

#include <algorithm>
#include <cmath>
#include <new>
#include <cstdint>
#ifndef M_PI
#define M_PI 3.14159265358979323846
#endif
#include <mutex>
#include <sstream>
#include <string>
#include <unordered_map>

#include <BRepAdaptor_Curve.hxx>
#include <BRepAdaptor_Surface.hxx>
#include <BRepAlgoAPI_Check.hxx>
#include <BRepBndLib.hxx>
#include <BRepBuilderAPI_Copy.hxx>
#include <BRepBuilderAPI_MakeEdge.hxx>
#include <BRepExtrema_DistShapeShape.hxx>
#include <BRep_Builder.hxx>
#include <TopoDS_Compound.hxx>
#include <BRepBuilderAPI_MakeShape.hxx>
#include <BRepBuilderAPI_MakeWire.hxx>
#include <GC_MakeArcOfCircle.hxx>
#include <GCPnts_AbscissaPoint.hxx>
#include <GeomAbs_CurveType.hxx>
#include <GeomAbs_SurfaceType.hxx>
#include <Geom_TrimmedCurve.hxx>
#include <gp_Circ.hxx>
#include <gp_Cylinder.hxx>
#include <limits>
#include <gp_Cone.hxx>
#include <gp_Torus.hxx>
#include <GeomAbs_Shape.hxx>
#include <Geom_CylindricalSurface.hxx>
#include <Geom2d_Line.hxx>
#include <gp_Ax3.hxx>
#include <gp_Dir2d.hxx>
#include <BRepBuilderAPI_MakeSolid.hxx>
#include <gp_Sphere.hxx>
#include <gp_Lin.hxx>
#include <gp_Pln.hxx>
#include <BRepAlgoAPI_BooleanOperation.hxx>
#include <BRepAlgoAPI_Common.hxx>
#include <BRepAlgoAPI_Cut.hxx>
#include <BRepAlgoAPI_Fuse.hxx>
#include <BRepAlgoAPI_Section.hxx>
#include <BRepBuilderAPI_MakeFace.hxx>
#include <Geom_BSplineSurface.hxx>
#include <TColgp_Array2OfPnt.hxx>
#include <TColStd_Array2OfReal.hxx>
#include <TColStd_Array1OfReal.hxx>
#include <TColStd_Array1OfInteger.hxx>
#include <BRepBuilderAPI_MakeVertex.hxx>
#include <TopoDS_Vertex.hxx>
#include <BRepBuilderAPI_MakePolygon.hxx>
#include <BRepBuilderAPI_Transform.hxx>
#include <BRepCheck_Analyzer.hxx>
#include <BRepFilletAPI_MakeChamfer.hxx>
#include <BRepFilletAPI_MakeFillet.hxx>
#include <BRepGProp.hxx>
#include <BRepLib_ToolTriangulatedShape.hxx>
#include <BRepMesh_IncrementalMesh.hxx>
#include <BRepOffsetAPI_MakePipe.hxx>
#include <BRepOffsetAPI_MakeThickSolid.hxx>
#include <BRepOffsetAPI_ThruSections.hxx>
#include <Geom_Circle.hxx>
#include <BRepClass_FaceClassifier.hxx>
#include <BRepIntCurveSurface_Inter.hxx>
#include <BRepLProp_SLProps.hxx>
#include <BRepClass3d_SolidClassifier.hxx>
#include <Geom_Curve.hxx>
#include <GeomAPI_ProjectPointOnCurve.hxx>
#include <BRepOffsetAPI_DraftAngle.hxx>
#include <BRepOffset_MakeOffset.hxx>
#include <Draft_ErrorStatus.hxx>
#include <BRepPrimAPI_MakeBox.hxx>
#include <BRepPrimAPI_MakeCone.hxx>
#include <BRepPrimAPI_MakeCylinder.hxx>
#include <BRepPrimAPI_MakePrism.hxx>
#include <BRepPrimAPI_MakeRevol.hxx>
#include <BRepPrimAPI_MakeSphere.hxx>
#include <BRepPrimAPI_MakeTorus.hxx>
#include <BRepTools.hxx>
#include <BRepTools_WireExplorer.hxx>
#include <BRep_Tool.hxx>
#include <gp_Pnt2d.hxx>
#include <Geom2d_Curve.hxx>
#include <Bnd_Box.hxx>
#include <GProp_GProps.hxx>
#include <IFSelect_ReturnStatus.hxx>
#include <Interface_Static.hxx>
#include <Poly_Connect.hxx>
#include <Poly_Triangle.hxx>
#include <Poly_Triangulation.hxx>
#include <Precision.hxx>
#include <STEPControl_StepModelType.hxx>
#include <Message.hxx>
#include <Message_Messenger.hxx>
#include <Message_SequenceOfPrinters.hxx>
#include <STEPControl_Writer.hxx>
#include <STEPCAFControl_Writer.hxx>
#include <STEPConstruct.hxx>
#include <StepRepr_RepresentationItem.hxx>
#include <Transfer_FinderProcess.hxx>
#include <XSControl_TransferWriter.hxx>
#include <XSControl_WorkSession.hxx>
#include <Quantity_ColorRGBA.hxx>
#include <set>
#include <type_traits>
#include <Standard_Failure.hxx>
#include <Standard_Version.hxx>
#include <TopAbs_ShapeEnum.hxx>
#include <TopExp.hxx>
#include <TopoDS_Iterator.hxx>
#include <TopExp_Explorer.hxx>
#include <HLRBRep_Algo.hxx>
#include <HLRBRep_HLRToShape.hxx>
#include <HLRAlgo_Projector.hxx>
#include <GCPnts_TangentialDeflection.hxx>
#include <BRepLib.hxx>
#include <BRep_Tool.hxx>
#include <TopoDS.hxx>
#include <TopoDS_Edge.hxx>
#include <stdexcept>
#include <TopLoc_Location.hxx>
#include <TopTools_IndexedDataMapOfShapeListOfShape.hxx>
#include <TopTools_IndexedMapOfShape.hxx>
#include <TopTools_ListOfShape.hxx>
#include <TopoDS.hxx>
#include <TopoDS_Edge.hxx>
#include <TopoDS_Face.hxx>
#include <TopoDS_Shape.hxx>
#include <TopoDS_Solid.hxx>
#include <TopoDS_Wire.hxx>
#include <gp.hxx>
#include <gp_Ax1.hxx>
#include <gp_Ax2.hxx>
#include <gp_Dir.hxx>
#include <gp_Pnt.hxx>
#include <gp_Trsf.hxx>
#include <gp_Vec.hxx>
#include <gp_Vec3f.hxx>

// Welle K (STEP import, ADR-0030): XCAF document reading.
#include <Interface_InterfaceModel.hxx>
#include <STEPCAFControl_Reader.hxx>
#include <StepData_StepModel.hxx>
#include <StepData_UndefinedEntity.hxx>
#include <StepAP214_AppliedDocumentReference.hxx>
#include <StepBasic_Document.hxx>
#include <STEPConstruct_UnitContext.hxx>
#include <STEPControl_Reader.hxx>
#include <StepBasic_ProductDefinition.hxx>
#include <StepGeom_GeomRepContextAndGlobUnitAssCtxAndGlobUncertaintyAssCtx.hxx>
#include <StepGeom_GeometricRepresentationContextAndGlobalUnitAssignedContext.hxx>
#include <StepRepr_GlobalUnitAssignedContext.hxx>
#include <StepRepr_ProductDefinitionUsage.hxx>
#include <TColStd_HSequenceOfExtendedString.hxx>
#include <TColStd_SequenceOfAsciiString.hxx>
#include <Quantity_Color.hxx>
#include <XCAFDoc_ColorTool.hxx>
#include <XCAFDoc_ColorType.hxx>
#include <XCAFDoc_LayerTool.hxx>
#include <StepBasic_ProductDefinitionWithAssociatedDocuments.hxx>
#include <StepVisual_ColourSpecification.hxx>
#include <StepVisual_PresentationLayerAssignment.hxx>
#include <StepVisual_SurfaceStyleRenderingWithProperties.hxx>
#include <StepVisual_PresentationStyleAssignment.hxx>
#include <StepVisual_StyledItem.hxx>
#include <StepVisual_OverRidingStyledItem.hxx>
#include <StepRepr_MappedItem.hxx>
#include <StepRepr_Representation.hxx>
#include <StepRepr_RepresentationMap.hxx>
#include <StepRepr_HArray1OfRepresentationItem.hxx>
#include <StepShape_ConnectedFaceSet.hxx>
#include <StepVisual_SurfaceSideStyle.hxx>
#include <StepVisual_SurfaceStyleTransparent.hxx>
#include <StepVisual_FillAreaStyle.hxx>
#include <StepVisual_HArray1OfRenderingPropertiesSelect.hxx>
#include <StepVisual_PresentationStyleSelect.hxx>
#include <StepVisual_SurfaceStyleElementSelect.hxx>
#include <StepVisual_SurfaceStyleFillArea.hxx>
#include <StepVisual_SurfaceStyleUsage.hxx>
#include <TCollection_AsciiString.hxx>
#include <TCollection_ExtendedString.hxx>
#include <TDF_Label.hxx>
#include <TDF_LabelSequence.hxx>
#include <TDF_Tool.hxx>
#include <TDataStd_Name.hxx>
#include <TDocStd_Document.hxx>
#include <UnitsMethods_LengthUnit.hxx>
#include <XCAFApp_Application.hxx>
#include <XCAFDoc_DocumentTool.hxx>
#include <XCAFDoc_ShapeTool.hxx>

#include <memory>
#include <vector>

namespace {

// Guards BOTH the JVM-side handle registry below (g_shapes/g_nextHandle) AND every call into
// Interface_Static -- OCCT's "write.step.schema" configuration is process-global mutable state
// (Interface_Static.hxx), not per-STEPControl_Writer-instance, so setting the schema and running
// the writer must be one atomic critical section across all threads. As a documented consequence,
// nativeWriteStep calls from different threads are fully serialized with each other AND with
// handle registration/release -- see OcctShape.writeStepFile's KDoc on the Kotlin side, which
// repeats this for callers who never read this file.
//
// Use-after-free fix: g_mutex now covers the *entire* lifetime of every dereference of a
// TopoDS_Shape*, not just the registry lookup. Every exported function that touches a shape
// (nativeShapeCounts, nativeShapeVolume, nativeWriteStep) finds the pointer AND runs every OCCT
// call that dereferences it inside the SAME lock_guard scope; nativeReleaseShape erases the
// handle from g_shapes under that same lock before its `delete` runs. That makes "erase from
// registry" and "any in-flight use of the shape" mutually exclusive: a reader can only ever
// observe a shape that is still registered (because releasing removes it from the map first, also
// under the lock), and a release can only run after every reader that already had the pointer has
// finished using it (because that use happened inside the reader's own critical section). See
// findShapeLocked()/throwUnknownHandle() below and every caller of them for the pattern: the
// not-found path still throws OUTSIDE the lock (see lookupOrThrow()'s historical comment, kept
// below, on why -- FindClass can trigger arbitrary Java code, which must never run while this
// thread holds a plain, non-recursive std::mutex it might then try to re-acquire).
std::mutex g_mutex;
std::unordered_map<jlong, TopoDS_Shape*> g_shapes;
jlong g_nextHandle = 1;

/**
 * Throws a Java exception of the given class with the given message onto `env`. Does NOT unwind
 * the C++ call stack the way a C++ `throw` would -- the caller must still return immediately
 * afterward without touching any JNI-observable state further; the pending exception is only
 * delivered to the Java caller once the native function actually returns.
 */
void throwJava(JNIEnv* env, const char* className, const std::string& message) {
    jclass cls = env->FindClass(className);
    if (cls != nullptr) {
        env->ThrowNew(cls, message.c_str());
        env->DeleteLocalRef(cls);
    }
    // If FindClass itself failed, a pending exception (typically NoClassDefFoundError) is
    // already set on env by the JVM -- nothing further to do here.
}

/**
 * Looks up a shape by handle. MUST be called with g_mutex already held by the caller, for exactly
 * as long as the returned pointer is going to be dereferenced -- see the use-after-free note on
 * g_mutex's declaration above. Returns nullptr if the handle is unknown; the caller must check for
 * that and, once it has released the lock, report it via throwUnknownHandle() below (never while
 * still holding g_mutex).
 */
TopoDS_Shape* findShapeLocked(jlong handle) {
    auto it = g_shapes.find(handle);
    return it != g_shapes.end() ? it->second : nullptr;
}

/**
 * Throws the standard "unknown handle" IllegalStateException. Callers MUST NOT hold g_mutex when
 * calling this -- throwJava() calls JNIEnv::FindClass, which can trigger JVM class loading and
 * therefore arbitrary Java code. Calling it while still holding g_mutex would risk that code path
 * blocking on g_mutex itself (e.g. a Cleaner action concurrently running nativeReleaseShape()),
 * which g_mutex being a plain, non-recursive std::mutex could turn into a deadlock.
 */
void throwUnknownHandle(JNIEnv* env, jlong handle) {
    std::ostringstream msg;
    msg << "Unknown native OCCT shape handle: " << handle;
    throwJava(env, "java/lang/IllegalStateException", msg.str());
}

/** Heap-allocates a copy of `shape`, registers it under a fresh handle, and returns that handle. */
jlong registerShape(TopoDS_Shape&& shape) {
    auto* heapShape = new TopoDS_Shape(std::move(shape));
    std::lock_guard<std::mutex> lock(g_mutex);
    jlong handle = g_nextHandle++;
    g_shapes[handle] = heapShape;
    return handle;
}

/** Same as registerShape, for a caller that ALREADY holds g_mutex (never call from inside one). */
jlong registerShapeLocked(TopoDS_Shape&& shape) {
    auto* heapShape = new TopoDS_Shape(std::move(shape));
    jlong handle = g_nextHandle++;
    g_shapes[handle] = heapShape;
    return handle;
}

// ------------------------------------------------------------------------------------------
// Welle K (STEP import). See docs/adr/ADR-0030-read-geometry.adoc.
// ------------------------------------------------------------------------------------------
constexpr int kImportKindPart = 0;
constexpr int kImportKindAssembly = 1;
constexpr int kImportKindComponent = 2;
constexpr int kMaxReportedUnknownTypes = 20;
constexpr int kImportLimitCount = 6;

struct ImportNode {
    int kind = kImportKindPart;
    int parent = -1;
    int referred = -1;
    int freeRoot = 0;
    int rigid = 1;
    std::u16string name;
    double m[12] = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0};
    int shapeSlot = -1;
};

constexpr int kStyleTargetPart = 0;
constexpr int kStyleTargetSolid = 1;
constexpr int kStyleTargetFace = 2;
constexpr int kStyleTargetEdge = 3;  // ADR-0042: ColorCurv on an edge sub-shape
constexpr int kStyleTargetInstance = 4;  // ADR-0044: surface colour on an assembly component (node = the COMPONENT node)
constexpr int kMaxLayerNames = 1024;      // distinct layer names per file
constexpr int kMaxLayersPerTarget = 16;   // layer names reported per part / body / face
constexpr int kMaxStyleRecords = 250000;  // colour records and layer references, each; bounded by the face limit
constexpr int kMaxAssemblyDepth = 32;     // hand-synchronized with StepImportLimits.MAX_ASSEMBLY_DEPTH
constexpr int kMaxUnitNames = 8;
// Pre-Transfer caps (ADR-0038): OCCT's ReadLayers / ReadColors search the existing layer / colour labels
// linearly for every record, so the Transfer cost grows quadratically with the number of layer assignments
// and distinct colour entities (measured: 80k layers = 41 s, 20k colours = 2.2 s). Counted by type BEFORE
// Transfer(); above the cap the read fails with `limit:` (KSTEP-I-010). Hand-synchronized with
// StepImportLimits.MAX_LAYER_ASSIGNMENTS and MAX_COLOUR_DEFINITIONS.
constexpr int kMaxLayerAssignments = 4096;
constexpr int kMaxColourDefinitions = 10000;
// OCCT's colour table is keyed by RGBA, so distinct (COLOUR_RGB x SURFACE_STYLE_TRANSPARENT) pairs also make
// ReadColors quadratic (measured: 80k distinct pairs from 2000 colours = 67 s). Every distinct pair comes from one
// SURFACE_STYLE_RENDERING_WITH_PROPERTIES, so that record and the transparency record are capped as well.
// Hand-synchronized with StepImportLimits.MAX_TRANSPARENCY_DEFINITIONS and MAX_RENDERING_PROPERTY_RECORDS.
constexpr int kMaxTransparencyDefinitions = 10000;
constexpr int kMaxRenderingPropertyRecords = 10000;
// ReadColors calls XCAFDoc_ColorTool::AddColor -> FindColor (a linear scan of the colour table) once per STYLED_ITEM,
// so the cost is (styled items) x (table size); the caps above bound only the table (up to colours + renderings
// entries). STYLED_ITEM (and OVER_RIDING_STYLED_ITEM, via IsKind) is therefore capped outright and the product
// styled items x (colour definitions + rendering records) is capped as well (measured: 40k x 20k = 15 s).
// Hand-synchronized with StepImportLimits.MAX_STYLED_ITEMS and MAX_STYLED_ITEM_COLOUR_WORK.
constexpr int kMaxStyledItems = 200000;
constexpr long long kMaxStyledItemColourWork = 100000000LL;
// OCCT's colour reader walks the whole style list of a styled item's PRESENTATION_STYLE_ASSIGNMENT / SURFACE_SIDE_STYLE
// once per styled item, and a list may repeat one reference at ~6 bytes per entry, so the cost is (styled items) x
// (list length) with a tiny colour table (measured: 10k items x 200k entries = 53 s). Real files use 1-3 entries.
// The same cap applies to the fill-style list of a FILL_AREA_STYLE and the property list of a
// SURFACE_STYLE_RENDERING_WITH_PROPERTIES, the two remaining lists the colour reader walks.
// Hand-synchronized with StepImportLimits.MAX_STYLE_LIST_LENGTH.
constexpr int kMaxStyleListLength = 64;
// The per-list cap alone does not bound the colour reader: it walks STYLED_ITEM -> PSA -> SURFACE_SIDE_STYLE ->
// FILL_AREA_STYLE as nested loops, so four lists of 64 multiply to 64^4 = 16.7M steps per styled item (measured:
// 100 such items = 15 s). The pre-scan therefore sums the weighted expansion cost of every styled item (memoised per
// entity, linear in the file) and caps the total. Real files cost 1-3 per styled item; the budget is 50 per item at
// the styled-item cap. Measured: about 1 s of colour-reader work per 100M units, so a file right at the budget adds
// about 0.1 s (whole CLI run 0.6-0.7 s) (ADR-0038).
// Hand-synchronized with StepImportLimits.MAX_STYLE_EXPANSION_WORK.
constexpr long long kMaxStyleExpansionWork = 10000000LL;
// Part occurrences after expanding the assembly DAG; hand-synchronized with StepImportLimits.MAX_EXPANDED_OCCURRENCES.
// Checked on the typed usage graph BEFORE Transfer(), because OCCT expands a diamond chain (two usages of the same
// child per level) during the transfer already (measured: 28 levels = 69 s before the Kotlin-side check fired).
constexpr long long kMaxExpandedOccurrences = 10000LL;
// Worker-model wave (ADR-0038): three more cheap typed checks BEFORE Transfer(). They are a fast path for
// structured errors, not the guarantee; the `kstep import` worker subprocess bounds time and memory regardless.
// OVER_RIDING_STYLED_ITEM chains: OCCT follows the overridden item recursively (a self reference or a deep chain
// crashed the process, a 2000-deep chain made the colour reader quadratic). Real files use depth 1.
// Hand-synchronized with StepImportLimits.MAX_OVERRIDE_DEPTH.
constexpr int kMaxOverrideDepth = 16;
// MAPPED_ITEM -> REPRESENTATION_MAP -> representation graph: OCCT expands it recursively during the transfer (deep
// chains and cycles crashed the process, diamonds ran into the 60 s bound). Depth uses kMaxAssemblyDepth; the number
// of mapped-item expansions (path multiplicity) is capped here.
// Hand-synchronized with StepImportLimits.MAX_MAPPED_ITEM_EXPANSIONS.
constexpr long long kMaxMappedItemExpansions = 10000LL;
// Sum of the face-list lengths of all shells; a fixed bound (not the caller's face limit), equal to the default face
// limit. Hand-synchronized with StepImportLimits.MAX_TOTAL_FACES.
constexpr int kMaxShellFaceReferences = 250000;

struct ImportColor {
    int node;
    int target;
    int sub;  // 0-based face / solid index within the part, 0 for the part itself
    double r, g, b;
    double a;  // opacity 0..1 (ADR-0042); 1.0 for edge colours (CURVE_STYLE has no transparency)
};

struct ImportLayerRef {
    int node;
    int target;
    int sub;
    int nameIndex;
};

struct ImportSession {
    std::vector<ImportNode> nodes;
    std::vector<TopoDS_Shape> partShapes;
    int entityCount = 0;
    int unknownEntityCount = 0;
    int freeRootCount = 0;
    std::vector<std::string> unknownTypes;
    // Welle R (ADR-0038): colours, layers and the declared length unit, copied out of the XCAF document
    // inside readXcafLocked (the document is closed when that function returns).
    std::vector<ImportColor> colors;
    std::vector<ImportLayerRef> layerRefs;
    std::vector<std::u16string> layerNames;
    int styleUnattached = 0;
    int styleInstanceIgnored = 0;
    int styleTruncated = 0;
    int unitState = 0;  // 0 declared, 1 missing, 2 mixed
    double unitFactorToMm = 1.0;
    std::vector<std::string> unitNames;
};

// Guarded by g_mutex. Handles come from g_nextHandle (shared with shapes, so they never collide).
std::unordered_map<jlong, ImportSession*> g_imports;


// ------------------------------------------------------------------------------------------
// Geometrie Welle 5a (extrude + fillet) additions below. See
// docs/adr/ADR-0008-occt-feature-operations.adoc.
// ------------------------------------------------------------------------------------------

// Mirror dev.kstep.geometry.OcctKernel's Kotlin-side constants of the same name. This file is
// reachable directly (dev.kstep.geometry.occt.OcctBridge is a public object, per this file's own
// header comment and OcctBridge.kt's KDoc), so every bound enforced on the Kotlin side is
// re-enforced here independently -- see OcctFeatureOperationsTest's T-19 for the regression test
// that these native checks hold even when OcctKernel's own validation is bypassed via reflection.
// Kept as plain constants, not shared with Kotlin, the same hand-synchronized-pair pattern
// ADR-0007 already uses for NativeConstraintKind -- see that ADR's Decision section.
constexpr int kMinProfilePoints = 3;
constexpr int kMaxProfilePoints = 512;
constexpr double kMaxAbsCoordinate = 1e7;
constexpr double kMinDimension = 1e-7;
constexpr double kMaxDimension = 1e7;
constexpr int kMaxFilletInputFaces = 200;
constexpr int kMaxFilletEdges = 64;
constexpr double kMinFilletRadius = 1e-7;
constexpr double kMaxFilletRadius = 1e7;

// ------------------------------------------------------------------------------------------
// Welle J (geometry operations: booleans, cylinder, revolve, chamfer, transform). See
// docs/adr/ADR-0029-geometry-operations.adoc for the measurements behind every limit below.
// Hand-synchronized with the constants of the same name in dev.kstep.geometry.OcctKernel.
// ------------------------------------------------------------------------------------------
constexpr double kMinChamferDistance = 1e-7;
constexpr double kMaxChamferDistance = 1e7;
constexpr int kMaxChamferEdges = 64;
constexpr int kMaxChamferInputFaces = 150;  // 64-edge chamfer: 113 ms @102 faces, 317 ms @200 faces (OCCT 7.9.3)
constexpr int kMaxBooleanInputFaces = 200;  // worst boolean at 200 faces: 132 ms (OCCT 7.9.3)
// Welle H1b (ADR-0125): a boolean whose smaller operand has a bounding-box edge below this is verified against the
// operands at sample points (BRepAlgoAPI loses tools of about 1e-5 and smaller without any error).
constexpr double kBooleanVerifyExtent = 1e-3;
// Relative volume tolerance of the same check: |V(result) - V(operands)| must satisfy the CSG volume bounds up to
// this fraction of the larger operand (measured noise of valid results: below 1e-12).
constexpr double kBooleanVolumeTolerance = 1e-9;
constexpr double kMinRevolveAngleDeg = 1e-4;
constexpr double kMaxRevolveAngleDeg = 360.0;
constexpr int kMaxRevolveProfilePoints = 512;  // 360 deg revolve of 512 points: 44 ms, 26 774 triangles
constexpr double kMinDirectionLength = 1e-9;
// Welle G1 (ADR-0107): a profile point closer than this to an arbitrary revolve axis line counts as ON the axis.
constexpr double kRevolveAxisSideTolerance = 1e-9;
// A slender conical face makes OCCT's mesher explode (r 1->2 over height 1e7: tens of GB); see ADR-0107.
constexpr double kMaxConeSlenderness = 1000.0;
constexpr double kMaxSphereRadius = 5e6;
constexpr double kMaxTorusMajorRadius = 5e6;
constexpr double kMaxTorusSlenderness = 1000.0;
constexpr double kMaxHelixTurns = 1000.0;
// ADR-0182: B-spline surface patch limits. Hand-synchronized with OcctKernel.MAX_BSPLINE_* (NativeCodeContractTest).
constexpr int kMaxBsplinePointsPerDirection = 64;
constexpr int kMaxBsplinePoints = 4096;
constexpr int kMinBsplinePointsPerDirection = 2;
constexpr int kMaxBsplineDegree = 8;
constexpr double kMinBsplineWeight = 1e-3;
constexpr double kMaxBsplineWeight = 1e3;
constexpr double kMinBsplineKnotGap = 1e-9;
constexpr double kBsplineFaceTolerance = 1e-7;
constexpr double kOrthonormalTolerance = 1e-9;

// ------------------------------------------------------------------------------------------
// Viewer-Welle 1 (triangulation) additions below. See
// docs/adr/ADR-0010-occt-triangulation-and-viewer.adoc.
// ------------------------------------------------------------------------------------------

// Speicher-Guard fuer den JNI-Rueckgabe-Array (9 Doubles je Dreieck = 72 B). Gemessen (OCCT
// 7.9.2, siehe ADR-0010): der teuerste ueber kSTEPs oeffentliche API erreichbare Shape -- ein
// 198-Eck-Prisma (200 Faces = kMaxFilletInputFaces) mit 64 Fillets (= kMaxFilletEdges) --
// ergibt 6 332 Dreiecke in 52,6 ms. 130 000 sind ~20x davon (9,4 MB), dieselbe
// "messen, dann Kopffreiheit lassen"-Methode wie kMaxProfilePoints. Die ZEIT-Schranke ist
// nicht dieser Wert, sondern transitiv kMaxFilletInputFaces/kMaxProfilePoints -- mirrors
// dev.kstep.geometry.OcctKernel.MAX_TRIANGLES (hand-synchronized pair, same pattern
// ADR-0007's NativeConstraintKind already uses).
// Welle J (ADR-0029): the 6 332 figure above is outdated -- a 512-point revolve reaches 26 774
// triangles (measured, OCCT 7.9.3), still ~5x below this cap.
constexpr jint kMaxTriangles = 130000;

// ------------------------------------------------------------------------------------------
// Viewer-Folge-Welle (smooth per-vertex normals). See docs/adr/ADR-0018-smooth-vertex-normals.adoc.
// ------------------------------------------------------------------------------------------

// Below this length, a per-vertex normal extracted from OCCT's own Poly_Triangulation is treated
// as degenerate and the triangle's flat face normal is substituted instead -- see
// nativeShapeTriangles's normal-extraction pass below. Same order of magnitude as
// DEGENERATE_NORMAL_LENGTH_EPSILON in kstep-render's GlbWriter.kt (independent, Kotlin-side
// degenerate-normal guard over user-supplied TriangleMesh data -- this one guards the native
// OCCT-computed normal instead).
constexpr double kMinNormalLength = 1e-9;

// Kein Qualitaetsparameter an der API-Grenze -- die Abweichung wird nativ aus der
// Bounding-Box-Diagonale abgeleitet. Ein Aufrufer mit deflection=1e-9 WAERE der DoS.
constexpr double kMeshDeflectionFactor = 0.005;
constexpr double kMinMeshDeflection = 1e-5;
constexpr double kMinRelativeDeflection = 0.0005;  // Welle AB: finest accepted caller tolerance = diagonal / 2000
constexpr double kMaxMeshDeflection = 1e3;
constexpr double kMeshAngularDeflection = 0.5;
// ADR-0165: finer angular deflection used ONLY by the 2D preview entry points (SVG/PNG). Export, import and the 3D
// viewers keep kMeshAngularDeflection. Fixed -- never caller-controlled.
constexpr double kPreviewMeshAngularDeflection = 0.2;

/**
 * RAII wrapper around JNIEnv::GetDoubleArrayElements/ReleaseDoubleArrayElements. Always releases
 * with JNI_ABORT (discard any temporary copy, no write-back) -- every array this bridge reads
 * through this guard is input-only. `elements()` returns nullptr if the underlying array itself
 * was nullptr, OR if the JVM reports an OutOfMemoryError (in which case that error is already
 * pending on `env`) -- the caller must check for nullptr and return immediately in that case.
 * Copied verbatim (module-appropriate namespace only) from
 * kstep-constraints/src/main/cpp/kstep_planegcs_bridge.cpp's identical guard -- see that file for
 * the original. A third copy (this bridge's second RAII-guard pair after that one) is the trigger
 * point named in ADR-0008 for pulling both into a shared header across the two Gradle modules.
 */
class DoubleArrayGuard {
public:
    DoubleArrayGuard(JNIEnv* env, jdoubleArray array) : env_(env), array_(array), elements_(nullptr) {
        if (array_ != nullptr) {
            elements_ = env_->GetDoubleArrayElements(array_, nullptr);
        }
    }
    ~DoubleArrayGuard() {
        if (elements_ != nullptr) {
            env_->ReleaseDoubleArrayElements(array_, elements_, JNI_ABORT);
        }
    }
    DoubleArrayGuard(const DoubleArrayGuard&) = delete;
    DoubleArrayGuard& operator=(const DoubleArrayGuard&) = delete;

    jdouble* elements() const { return elements_; }

private:
    JNIEnv* env_;
    jdoubleArray array_;
    jdouble* elements_;
};

/** Same as DoubleArrayGuard, for jintArray/GetIntArrayElements. */
class IntArrayGuard {
public:
    IntArrayGuard(JNIEnv* env, jintArray array) : env_(env), array_(array), elements_(nullptr) {
        if (array_ != nullptr) {
            elements_ = env_->GetIntArrayElements(array_, nullptr);
        }
    }
    ~IntArrayGuard() {
        if (elements_ != nullptr) {
            env_->ReleaseIntArrayElements(array_, elements_, JNI_ABORT);
        }
    }
    IntArrayGuard(const IntArrayGuard&) = delete;
    IntArrayGuard& operator=(const IntArrayGuard&) = delete;

    jint* elements() const { return elements_; }

private:
    JNIEnv* env_;
    jintArray array_;
    jint* elements_;
};

/**
 * Ruft BRepTools::Clean(shape) im Destruktor -- also auf JEDEM Pfad, auch bei einer
 * Standard_Failure aus BRepMesh_IncrementalMesh heraus.
 *
 * Grund: BRepMesh_IncrementalMesh MUTIERT die Eingabe-Shape (die Triangulierung wird in der
 * TShape abgelegt). Ohne dieses Aufraeumen bliebe ein in g_shapes registrierter, nach aussen
 * "unveraenderlicher" Shape nach jedem Viewer-Aufruf dauerhaft groesser, und niemand saehe es
 * -- genau der "Resource-Leak bei nativen Meshes" der Sicherheits-Pruefliste des Projekts (CONTRIBUTING.adoc, Abschnitt "Code"). Preis:
 * erneutes Meshen bei jedem Aufruf (gemessen 0,3-0,9 ms fuer Box/Fillet). Fuer eine statische
 * Einzeldarstellung ist das kein Preis.
 *
 * OCCTs Clean() entfernt polygonale Repraesentationen NICHT, wenn sie die einzige
 * Repraesentation der Shape sind (BRepTools.hxx) -- ein rein tesselierter Shape wird also nicht
 * beschaedigt. In kSTEP kann dieser Fall heute ohnehin nicht auftreten (es gibt nur den
 * STEP-Writer-Pfad, keinen Importer).
 */
class TriangulationCleanupGuard {
public:
    explicit TriangulationCleanupGuard(const TopoDS_Shape* shape) : shape_(shape) {}
    ~TriangulationCleanupGuard() {
        if (shape_ != nullptr) {
            try {
                BRepTools::Clean(*shape_);
            } catch (...) {
                // Destruktor darf nie werfen.
            }
        }
    }
    TriangulationCleanupGuard(const TriangulationCleanupGuard&) = delete;
    TriangulationCleanupGuard& operator=(const TriangulationCleanupGuard&) = delete;

private:
    const TopoDS_Shape* shape_;
};

// ------------------------------------------------------------------------------------------
// Welle J shared helpers. Every function below that reports an error does so through throwJava()
// and returns false; the caller must then return immediately. None of them ever touches g_mutex.
// ------------------------------------------------------------------------------------------

/**
 * Reads, validates and copies an x,y-pair profile array into `out`. Error texts are prefixed with
 * `fnName` and are word-for-word the ones nativeExtrudeProfile always produced (tests assert on
 * substrings of them).
 */
bool readProfileXy(JNIEnv* env, jdoubleArray profileXy, int maxPoints, const char* fnName, std::vector<double>& out) {
    const std::string fn(fnName);
    if (profileXy == nullptr) {
        throwJava(env, "java/lang/NullPointerException", fn + ": profileXy must not be null");
        return false;
    }
    jsize length = env->GetArrayLength(profileXy);
    if (length % 2 != 0) {
        throwJava(
            env,
            "java/lang/IllegalArgumentException",
            fn + ": profileXy length must be even (x,y pairs), got " + std::to_string(length));
        return false;
    }
    jsize pointCount = length / 2;
    if (pointCount < kMinProfilePoints || pointCount > maxPoints) {
        throwJava(
            env,
            "java/lang/IllegalArgumentException",
            fn + ": profile must have between " + std::to_string(kMinProfilePoints) + " and " +
                std::to_string(maxPoints) + " points, got " + std::to_string(pointCount));
        return false;
    }
    DoubleArrayGuard guard(env, profileXy);
    const jdouble* xy = guard.elements();
    if (xy == nullptr) {
        return false;  // OutOfMemoryError already pending
    }
    for (jsize i = 0; i < pointCount; ++i) {
        double x = xy[i * 2];
        double y = xy[i * 2 + 1];
        if (!std::isfinite(x) || !std::isfinite(y) || std::abs(x) > kMaxAbsCoordinate ||
            std::abs(y) > kMaxAbsCoordinate) {
            throwJava(
                env,
                "java/lang/IllegalArgumentException",
                fn + ": profile[" + std::to_string(i) + "] must be finite and within +/-" +
                    std::to_string(kMaxAbsCoordinate) + ", got (" + std::to_string(x) + ", " + std::to_string(y) + ")");
            return false;
        }
    }
    // See the long comment in the original nativeExtrudeProfile history (ADR-0008): MakePolygon
    // silently drops points within Precision::Confusion() of their predecessor, so reject them
    // up front with the same tolerance.
    const double confusionSquared = Precision::SquareConfusion();
    for (jsize i = 0; i < pointCount; ++i) {
        jsize next = (i + 1) % pointCount;
        double dx = xy[i * 2] - xy[next * 2];
        double dy = xy[i * 2 + 1] - xy[next * 2 + 1];
        if (dx * dx + dy * dy <= confusionSquared) {
            throwJava(
                env,
                "java/lang/IllegalArgumentException",
                fn + ": profile has coincident (or near-coincident, within " + std::to_string(Precision::Confusion()) +
                    ") consecutive points at index " + std::to_string(i));
            return false;
        }
    }
    out.assign(xy, xy + length);
    return true;
}

/** Builds the planar face (XY plane) of a validated profile. Throws IllegalArgumentException on failure. */
bool buildProfileFace(JNIEnv* env, const std::vector<double>& xy, const char* fnName, TopoDS_Face& out) {
    const std::string fn(fnName);
    BRepBuilderAPI_MakePolygon polygonMaker;
    for (size_t i = 0; i + 1 < xy.size(); i += 2) {
        polygonMaker.Add(gp_Pnt(xy[i], xy[i + 1], 0.0));
    }
    polygonMaker.Close();
    if (!polygonMaker.IsDone()) {
        throwJava(env, "java/lang/IllegalArgumentException", fn + ": failed to close polygon");
        return false;
    }
    TopoDS_Wire wire = polygonMaker.Wire();
    BRepBuilderAPI_MakeFace faceMaker(wire, Standard_True);
    if (!faceMaker.IsDone()) {
        throwJava(
            env,
            "java/lang/IllegalArgumentException",
            fn + ": failed to build a planar face from the profile (BRepBuilderAPI_FaceError=" +
                std::to_string(static_cast<int>(faceMaker.Error())) + ") -- profile may be non-planar or self-intersecting");
        return false;
    }
    out = faceMaker.Face();
    return true;
}

/** Number of TopAbs_SOLID sub-shapes (pure read; callers hold g_mutex if `shape` is registry-owned). */
int countSolids(const TopoDS_Shape& shape) {
    int n = 0;
    for (TopExp_Explorer ex(shape, TopAbs_SOLID); ex.More(); ex.Next()) {
        ++n;
    }
    return n;
}

/** Returns the first solid contained in `shape` (callers have checked countSolids() == 1). */
TopoDS_Shape unwrapSingleSolid(const TopoDS_Shape& shape) {
    TopExp_Explorer ex(shape, TopAbs_SOLID);
    return ex.More() ? TopoDS_Shape(ex.Current()) : shape;
}

/**
 * ADR-0110 (measured, spike O9): MakeThickSolidByJoin with a POSITIVE offset (OUTWARD shell) returns a solid flagged
 * REVERSED. Its volume is correct, but BRepFilletAPI_MakeFillet / MakeChamfer ignore the flag and build an invalid,
 * negative solid. For the blend algorithms only, a REVERSED solid is re-wrapped as a FORWARD solid holding the same
 * shells with their composed orientation: the same TShapes, so every edge index, history and Generated() lookup is
 * unchanged. The registered shape itself is not touched. Callers hold g_mutex.
 */
TopoDS_Shape blendOperand(const TopoDS_Shape& shape) {
    if (shape.ShapeType() != TopAbs_SOLID || shape.Orientation() != TopAbs_REVERSED) {
        return shape;
    }
    BRep_Builder builder;
    TopoDS_Solid forward;
    builder.MakeSolid(forward);
    for (TopExp_Explorer ex(shape, TopAbs_SHELL); ex.More(); ex.Next()) {
        builder.Add(forward, ex.Current());
    }
    return forward;
}

/** Number of TopAbs_SHELL sub-shapes (pure read; callers hold g_mutex if `shape` is registry-owned). */
int countShells(const TopoDS_Shape& shape) {
    int n = 0;
    for (TopExp_Explorer ex(shape, TopAbs_SHELL); ex.More(); ex.Next()) {
        ++n;
    }
    return n;
}

/** Outcome of runSolidChecks(): pure data, so the check can run under g_mutex and be reported after. */
struct SolidCheckResult {
    bool valid = true;
    bool positiveVolume = true;
};

/**
 * BRepCheck validity + positive volume, WITHOUT throwing. Results of booleans/chamfers/fillets
 * share untouched sub-shapes (TShapes) with registered operands, and nativeShapeTriangles mutates
 * those (triangulate, then Clean) under g_mutex -- so for such results this MUST run while
 * g_mutex is held. Never calls throwJava.
 */
SolidCheckResult runSolidChecks(const TopoDS_Shape& shape) {
    SolidCheckResult r;
    BRepCheck_Analyzer analyzer(shape);
    if (!analyzer.IsValid()) {
        r.valid = false;
        return r;
    }
    GProp_GProps props;
    BRepGProp::VolumeProperties(shape, props);
    r.positiveVolume = props.Mass() > 0.0;
    return r;
}

/**
 * Mandatory post-check on a not-yet-registered result that shares NO sub-shapes with any
 * registered shape (e.g. a freshly built revolve). Throws a Java exception of `exClass` and
 * returns false when it fails. Must be called without g_mutex held (throwJava).
 */
bool postCheckSolid(JNIEnv* env, const TopoDS_Shape& shape, const char* fnName, const char* exClass) {
    const std::string fn(fnName);
    const SolidCheckResult r = runSolidChecks(shape);
    if (!r.valid) {
        throwJava(env, exClass, fn + ": resulting solid failed OCCT's own validity check");
        return false;
    }
    if (!r.positiveVolume) {
        throwJava(env, exClass, fn + ": resulting solid has zero volume");
        return false;
    }
    return true;
}

/**
 * Checks a freshly built single face (ADR-0182): OCCT validity, exactly one face, positive area. Throws a Java
 * exception of class [exClass] and returns false when it fails. Must be called without g_mutex held.
 */
bool postCheckFace(JNIEnv* env, const TopoDS_Shape& shape, const char* fnName, const char* exClass) {
    const std::string fn(fnName);
    int faces = 0;
    for (TopExp_Explorer ex(shape, TopAbs_FACE); ex.More(); ex.Next()) {
        ++faces;
    }
    if (faces != 1) {
        throwJava(env, exClass, fn + ": result does not have exactly one face");
        return false;
    }
    if (!BRepCheck_Analyzer(shape).IsValid()) {
        throwJava(env, exClass, fn + ": resulting face failed OCCT's own validity check");
        return false;
    }
    GProp_GProps props;
    BRepGProp::SurfaceProperties(shape, props);
    if (!(props.Mass() > kMinDimension * kMinDimension)) {
        throwJava(env, exClass, fn + ": resulting face has zero area (degenerate patch)");
        return false;
    }
    return true;
}

/**
 * Checks a freshly built helix (ADR-0183): the shape is one edge or a wire of exactly one edge, no faces, OCCT validity,
 * a 3D curve on the edge and a positive length. Throws a Java exception of class [exClass] and returns false when it
 * fails. Must be called without g_mutex held.
 */
bool postCheckEdge(JNIEnv* env, const TopoDS_Shape& shape, const char* fnName, const char* exClass) {
    const std::string fn(fnName);
    int faces = 0;
    for (TopExp_Explorer ex(shape, TopAbs_FACE); ex.More(); ex.Next()) {
        ++faces;
    }
    int edges = 0;
    TopoDS_Edge edge;
    for (TopExp_Explorer ex(shape, TopAbs_EDGE); ex.More(); ex.Next()) {
        ++edges;
        edge = TopoDS::Edge(ex.Current());
    }
    if (faces != 0 || edges != 1 || (shape.ShapeType() != TopAbs_EDGE && shape.ShapeType() != TopAbs_WIRE)) {
        throwJava(env, exClass, fn + ": result is not exactly one edge");
        return false;
    }
    if (!BRepCheck_Analyzer(shape).IsValid()) {
        throwJava(env, exClass, fn + ": resulting edge failed OCCT's own validity check");
        return false;
    }
    Standard_Real first = 0.0;
    Standard_Real last = 0.0;
    if (BRep_Tool::Curve(edge, first, last).IsNull()) {
        throwJava(env, exClass, fn + ": resulting edge has no 3D curve");
        return false;
    }
    GProp_GProps props;
    BRepGProp::LinearProperties(shape, props);
    if (!(props.Mass() > kMinDimension)) {
        throwJava(env, exClass, fn + ": resulting edge has zero length");
        return false;
    }
    return true;
}

}  // namespace

// ------------------------------------------------------------------------------------------
// Welle L (stable edge selection + sketch regions). See docs/adr/ADR-0031-sketch-dsl-and-edge-selection.adoc.
// Hand-synchronized with dev.kstep.geometry.OcctKernel's MAX_QUERY_EDGES/MAX_QUERY_FACES and with
// dev.kstep.geometry.ProfileRegion's limits.
// ------------------------------------------------------------------------------------------
constexpr int kMaxQueryEdges = 20000;
constexpr int kMaxQueryFaces = 10000;
constexpr int kEdgeRecord = 20;
constexpr int kFaceRecord = 12;
constexpr size_t kMaxHistoryInts = 2000000;
constexpr int kMaxRegionLoops = 64;
constexpr int kMaxRegionSegments = 512;
constexpr int kSegmentRecord = 6;
constexpr double kRegionContinuityTolerance = 1e-7;
constexpr int kFateKept = 0;
constexpr int kFateModified = 1;
constexpr int kFateDeleted = 2;
constexpr int kFateLost = 3;

/**
 * Face counterpart of the per-edge loop of encodeEdgeHistory (ADR-0134, spike scripts/interop/spike_face_naming.cpp):
 * appends `[operandCount, (faceCount, {status, imageCount, images...}*)*]`, 0-based indices into
 * `TopExp::MapShapes(result, TopAbs_FACE)`. Same order as for edges: Modified, then identity, then IsDeleted (the
 * blend algorithms report IsDeleted for surviving shapes). Returns false when the section would exceed `limit`.
 */
bool appendFaceFates(
    BRepBuilderAPI_MakeShape& maker, const std::vector<const TopoDS_Shape*>& operands, const TopoDS_Shape& result,
    size_t limit, std::vector<jint>& out) {
    TopTools_IndexedMapOfShape resultFaces;
    TopExp::MapShapes(result, TopAbs_FACE, resultFaces);
    out.push_back(static_cast<jint>(operands.size()));
    for (const TopoDS_Shape* operand : operands) {
        TopTools_IndexedMapOfShape faces;
        TopExp::MapShapes(*operand, TopAbs_FACE, faces);
        out.push_back(static_cast<jint>(faces.Extent()));
        for (int i = 1; i <= faces.Extent(); ++i) {
            const TopoDS_Shape& face = faces(i);
            std::vector<jint> images;
            int status = kFateLost;
            try {
                const TopTools_ListOfShape& modified = maker.Modified(face);
                for (TopTools_ListOfShape::Iterator it(modified); it.More(); it.Next()) {
                    if (it.Value().ShapeType() != TopAbs_FACE) continue;
                    int idx = resultFaces.FindIndex(it.Value());
                    if (idx > 0) {
                        jint image = static_cast<jint>(idx - 1);
                        bool seen = false;
                        for (jint known : images) seen = seen || known == image;
                        if (!seen) images.push_back(image);
                    }
                }
                if (!images.empty()) {
                    status = kFateModified;
                } else if (modified.IsEmpty()) {
                    int idx = resultFaces.FindIndex(face);
                    if (idx > 0) {
                        status = kFateKept;
                        images.push_back(static_cast<jint>(idx - 1));
                    } else if (maker.IsDeleted(face)) {
                        status = kFateDeleted;
                    }
                } else if (maker.IsDeleted(face)) {
                    status = kFateDeleted;
                }
            } catch (const Standard_Failure&) {
                images.clear();
                status = kFateLost;  // a failing query makes this one face LOST, never a crash
            }
            out.push_back(status);
            out.push_back(static_cast<jint>(images.size()));
            for (jint image : images) out.push_back(image);
            if (out.size() > limit) return false;
        }
    }
    return true;
}

/**
 * Encodes, per operand edge, what the modelling algorithm `maker` did to it, expressed as 0-based
 * indices into the edge map of `result` (`TopExp::MapShapes(result, TopAbs_EDGE)`; that order is
 * deterministic for one TopoDS_Shape, and `result` is exactly the shape later registered).
 * Layout: [operandCount, (edgeCount, {status, imageCount, images...}*)*], optionally followed by the same layout for
 * faces (ADR-0134; absent when it would not fit).
 * MUST run while g_mutex is held (operands and result share TShapes with registry shapes).
 * Returns false if the encoding would exceed kMaxHistoryInts. Never throws a Java exception.
 */
bool encodeEdgeHistory(
    BRepBuilderAPI_MakeShape& maker, const std::vector<const TopoDS_Shape*>& operands, const TopoDS_Shape& result,
    std::vector<jint>& out) {
    TopTools_IndexedMapOfShape resultEdges;
    TopExp::MapShapes(result, TopAbs_EDGE, resultEdges);
    out.clear();
    out.push_back(static_cast<jint>(operands.size()));
    for (const TopoDS_Shape* operand : operands) {
        TopTools_IndexedMapOfShape edges;
        TopExp::MapShapes(*operand, TopAbs_EDGE, edges);
        out.push_back(static_cast<jint>(edges.Extent()));
        for (int i = 1; i <= edges.Extent(); ++i) {
            const TopoDS_Shape& edge = edges(i);
            std::vector<jint> images;
            int status = kFateLost;
            // Order matters: BRepFilletAPI_MakeFillet/MakeChamfer report IsDeleted()==true for edges
            // that are in fact still present in the result (verified on a box with one filleted edge:
            // 8 of 12 edges were "deleted" although 7 of them survive), so IsDeleted() is consulted
            // only when the edge has neither a recorded successor nor survives by identity.
            const TopTools_ListOfShape& modified = maker.Modified(edge);
            for (TopTools_ListOfShape::Iterator it(modified); it.More(); it.Next()) {
                if (it.Value().ShapeType() != TopAbs_EDGE) continue;
                int idx = resultEdges.FindIndex(it.Value());
                if (idx > 0) {
                    jint image = static_cast<jint>(idx - 1);
                    bool seen = false;
                    for (jint known : images) seen = seen || known == image;
                    if (!seen) images.push_back(image);
                }
            }
            if (!images.empty()) {
                status = kFateModified;
            } else if (modified.IsEmpty()) {
                int idx = resultEdges.FindIndex(edge);
                if (idx > 0) {
                    status = kFateKept;
                    images.push_back(static_cast<jint>(idx - 1));
                } else if (maker.IsDeleted(edge)) {
                    status = kFateDeleted;
                }
            } else if (maker.IsDeleted(edge)) {
                status = kFateDeleted;
            }
            out.push_back(status);
            out.push_back(static_cast<jint>(images.size()));
            for (jint image : images) out.push_back(image);
            if (out.size() > kMaxHistoryInts) return false;
        }
    }
    // ADR-0134: the face section follows the edge section. It never makes the edge history fail: if it does not fit,
    // it is cut off again and the payload simply ends after the edge section (no face history).
    const size_t edgeSectionEnd = out.size();
    if (!appendFaceFates(maker, operands, result, kMaxHistoryInts, out)) out.resize(edgeSectionEnd);
    return true;
}

/** Copies `history` into a new jintArray stored at outHistory[0]. Returns false with a pending JVM exception. */
bool publishHistory(JNIEnv* env, jobjectArray outHistory, const std::vector<jint>& history) {
    jintArray arr = env->NewIntArray(static_cast<jsize>(history.size()));
    if (arr == nullptr) return false;
    env->SetIntArrayRegion(arr, 0, static_cast<jsize>(history.size()), history.data());
    if (env->ExceptionCheck()) return false;
    env->SetObjectArrayElement(outHistory, 0, arr);
    env->DeleteLocalRef(arr);
    return !env->ExceptionCheck();
}

/** Validates the out-holder of a *Tracked entry point. Returns false with a pending exception. */
bool checkHistoryHolder(JNIEnv* env, jobjectArray outHistory, const char* fnName) {
    const std::string fn(fnName);
    if (outHistory == nullptr) {
        throwJava(env, "java/lang/NullPointerException", fn + ": outHistory must not be null");
        return false;
    }
    if (env->GetArrayLength(outHistory) < 1) {
        throwJava(env, "java/lang/IllegalArgumentException", fn + ": outHistory must have at least one slot");
        return false;
    }
    return true;
}

// ------------------------------------------------------------------------------------------
// Welle N2 (derived-edge naming, ADR-0034). Hand-synchronized with
// dev.kstep.geometry.OcctKernel.MAX_DERIVED_QUERIES.
// ------------------------------------------------------------------------------------------
constexpr int kMaxDerivedQueries = 4096;
constexpr int kDerivedKindEdge = 0;
constexpr int kDerivedKindFace = 1;

/** One sub-shape of an operand whose generated successors are requested: (operand slot, kind, 0-based index). */
struct DerivedQuery {
    int slot;
    int kind;
    int index;
};

/**
 * Reads and validates the `(slot, kind, index)` triples of a derived-naming entry point. `operandCount` is 1 for
 * fillet/chamfer and 2 for booleans. Returns false with a pending Java exception. Must run before the lock.
 */
bool readDerivedQueries(
    JNIEnv* env, jintArray queries, int operandCount, const char* fnName, std::vector<DerivedQuery>& out) {
    const std::string fn(fnName);
    if (queries == nullptr) {
        throwJava(env, "java/lang/NullPointerException", fn + ": queries must not be null");
        return false;
    }
    const jsize len = env->GetArrayLength(queries);
    if (len < 3 || len % 3 != 0 || len / 3 > kMaxDerivedQueries) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            fn + ": queries must hold between 1 and " + std::to_string(kMaxDerivedQueries) + " (slot, kind, index) triples");
        return false;
    }
    std::vector<jint> raw(static_cast<size_t>(len));
    env->GetIntArrayRegion(queries, 0, len, raw.data());
    if (env->ExceptionCheck()) return false;
    out.clear();
    out.reserve(static_cast<size_t>(len / 3));
    for (jsize i = 0; i < len; i += 3) {
        const jint slot = raw[i];
        const jint kind = raw[i + 1];
        const jint index = raw[i + 2];
        if (slot < 0 || slot >= operandCount || (kind != kDerivedKindEdge && kind != kDerivedKindFace) || index < 0) {
            throwJava(env, "java/lang/IllegalArgumentException", fn + ": malformed derived query #" + std::to_string(i / 3));
            return false;
        }
        out.push_back(DerivedQuery{static_cast<int>(slot), static_cast<int>(kind), static_cast<int>(index)});
    }
    return true;
}

/**
 * Returns the ordinal of the first query whose index lies outside its operand, or -1. Reads the operands, so it
 * MUST run while g_mutex is held, and before the modelling algorithm runs.
 */
int firstBadDerivedQuery(const std::vector<DerivedQuery>& queries, const std::vector<const TopoDS_Shape*>& operands) {
    std::vector<int> edgeCount(operands.size()), faceCount(operands.size());
    for (size_t k = 0; k < operands.size(); ++k) {
        TopTools_IndexedMapOfShape edges, faces;
        TopExp::MapShapes(*operands[k], TopAbs_EDGE, edges);
        TopExp::MapShapes(*operands[k], TopAbs_FACE, faces);
        edgeCount[k] = edges.Extent();
        faceCount[k] = faces.Extent();
    }
    for (size_t q = 0; q < queries.size(); ++q) {
        const DerivedQuery& d = queries[q];
        const int extent = d.kind == kDerivedKindEdge ? edgeCount[d.slot] : faceCount[d.slot];
        if (d.index >= extent) return static_cast<int>(q);
    }
    return -1;
}

/**
 * Encodes, per query, what `maker.Generated(sub-shape)` produced, as 0-based indices into the edge and face maps of
 * `result`. Layout: `[queryCount, (edgeCount, edgeIdx..., faceCount, faceIdx...)*]`. Vertices and everything that is
 * not part of the result are ignored. MUST run while g_mutex is held (operands and result share TShapes with
 * registry shapes), after the queries were range-checked by firstBadDerivedQuery(). Returns false if the encoding
 * would exceed kMaxHistoryInts. Never throws a Java exception.
 */
bool encodeDerivedGeneration(
    BRepBuilderAPI_MakeShape& maker, const std::vector<const TopoDS_Shape*>& operands, const TopoDS_Shape& result,
    const std::vector<DerivedQuery>& queries, std::vector<jint>& out) {
    TopTools_IndexedMapOfShape resultEdges, resultFaces;
    TopExp::MapShapes(result, TopAbs_EDGE, resultEdges);
    TopExp::MapShapes(result, TopAbs_FACE, resultFaces);
    std::vector<TopTools_IndexedMapOfShape> operandEdges(operands.size()), operandFaces(operands.size());
    for (size_t k = 0; k < operands.size(); ++k) {
        TopExp::MapShapes(*operands[k], TopAbs_EDGE, operandEdges[k]);
        TopExp::MapShapes(*operands[k], TopAbs_FACE, operandFaces[k]);
    }
    out.clear();
    out.push_back(static_cast<jint>(queries.size()));
    for (const DerivedQuery& d : queries) {
        const TopoDS_Shape& sub = d.kind == kDerivedKindEdge ? operandEdges[d.slot](d.index + 1) : operandFaces[d.slot](d.index + 1);
        std::vector<jint> edgeImages, faceImages;
        const TopTools_ListOfShape& generated = maker.Generated(sub);
        for (TopTools_ListOfShape::Iterator it(generated); it.More(); it.Next()) {
            const TopoDS_Shape& g = it.Value();
            std::vector<jint>* target = nullptr;
            int idx = 0;
            if (g.ShapeType() == TopAbs_EDGE) {
                idx = resultEdges.FindIndex(g);
                target = &edgeImages;
            } else if (g.ShapeType() == TopAbs_FACE) {
                idx = resultFaces.FindIndex(g);
                target = &faceImages;
            }
            if (target == nullptr || idx <= 0) continue;
            const jint image = static_cast<jint>(idx - 1);
            bool seen = false;
            for (jint known : *target) seen = seen || known == image;
            if (!seen) target->push_back(image);
        }
        out.push_back(static_cast<jint>(edgeImages.size()));
        for (jint image : edgeImages) out.push_back(image);
        out.push_back(static_cast<jint>(faceImages.size()));
        for (jint image : faceImages) out.push_back(image);
        if (out.size() > kMaxHistoryInts) return false;
    }
    return true;
}

// ------------------------------------------------------------------------------------------
// Welle G3 (ADR-0109): pocket wall / corner / floor provenance and one-to-one history of draft and thicken.
// The pocket kinds are hand-synchronized with dev.kstep.geometry.POCKET_KIND_*.
// ------------------------------------------------------------------------------------------
constexpr int kPocketKindCorner = 0;
constexpr int kPocketKindWall = 1;
constexpr int kPocketKindFloor = 2;

/** Reads the `(slot, kind, index)` triples of nativePocketShapeNamed (slot 0, kind 0..2). Runs before the lock. */
bool readPocketQueries(JNIEnv* env, jintArray queries, const char* fnName, std::vector<DerivedQuery>& out) {
    const std::string fn(fnName);
    if (queries == nullptr) {
        throwJava(env, "java/lang/NullPointerException", fn + ": queries must not be null");
        return false;
    }
    const jsize len = env->GetArrayLength(queries);
    if (len < 3 || len % 3 != 0 || len / 3 > kMaxDerivedQueries) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            fn + ": queries must hold between 1 and " + std::to_string(kMaxDerivedQueries) + " (slot, kind, index) triples");
        return false;
    }
    std::vector<jint> raw(static_cast<size_t>(len));
    env->GetIntArrayRegion(queries, 0, len, raw.data());
    if (env->ExceptionCheck()) return false;
    out.clear();
    out.reserve(static_cast<size_t>(len / 3));
    for (jsize i = 0; i < len; i += 3) {
        if (raw[i] != 0 || raw[i + 1] < kPocketKindCorner || raw[i + 1] > kPocketKindFloor || raw[i + 2] < 0) {
            throwJava(env, "java/lang/IllegalArgumentException", fn + ": malformed pocket query #" + std::to_string(i / 3));
            return false;
        }
        out.push_back(DerivedQuery{static_cast<int>(raw[i]), static_cast<int>(raw[i + 1]), static_cast<int>(raw[i + 2])});
    }
    return true;
}

/** Appends the 0-based index of `shape` in `edges` to `images` if it is an edge of the result and not yet listed. */
static void addResultEdge(const TopTools_IndexedMapOfShape& edges, const TopoDS_Shape& shape, std::vector<jint>& images) {
    if (shape.IsNull() || shape.ShapeType() != TopAbs_EDGE) return;
    const int idx = edges.FindIndex(shape);
    if (idx <= 0) return;
    const jint image = static_cast<jint>(idx - 1);
    for (jint known : images) {
        if (known == image) return;
    }
    images.push_back(image);
}

/**
 * Per pocket query the edges of `result` that stem from the profile (ADR-0109). Corner: the prism edge swept from
 * profile vertex `index`, itself or cut.Modified. Wall: cut.Generated(the prism face swept from profile edge
 * `index`). Floor: the far copy of profile edge `index` (prism.LastShape), itself or cut.Modified. Same layout as
 * encodeDerivedGeneration (face count always 0). `profileVertices` / `profileEdges` are the sub-shapes of the tool
 * profile in profile order. MUST run while g_mutex is held. Returns false beyond kMaxHistoryInts.
 */
bool encodePocketGeneration(
    BRepAlgoAPI_Cut& cut, BRepPrimAPI_MakePrism& prism, const std::vector<TopoDS_Shape>& profileVertices,
    const std::vector<TopoDS_Shape>& profileEdges, const TopoDS_Shape& result, const std::vector<DerivedQuery>& queries,
    std::vector<jint>& out) {
    TopTools_IndexedMapOfShape resultEdges;
    TopExp::MapShapes(result, TopAbs_EDGE, resultEdges);
    auto addImages = [&](const TopoDS_Shape& edge, std::vector<jint>& images) {
        addResultEdge(resultEdges, edge, images);
        const TopTools_ListOfShape& modified = cut.Modified(edge);
        for (TopTools_ListOfShape::Iterator it(modified); it.More(); it.Next()) addResultEdge(resultEdges, it.Value(), images);
    };
    out.clear();
    out.push_back(static_cast<jint>(queries.size()));
    for (const DerivedQuery& d : queries) {
        std::vector<jint> images;
        const size_t index = static_cast<size_t>(d.index);
        if (d.kind == kPocketKindFloor) {
            const TopoDS_Shape last = prism.LastShape(profileEdges.at(index));
            if (!last.IsNull() && last.ShapeType() == TopAbs_EDGE) addImages(last, images);
        } else {
            const bool corner = d.kind != kPocketKindWall;  // floor was handled above
            // Copied: the maker may reuse the list it returns for the next query.
            const TopTools_ListOfShape swept = prism.Generated(corner ? profileVertices.at(index) : profileEdges.at(index));
            for (TopTools_ListOfShape::Iterator it(swept); it.More(); it.Next()) {
                if (corner) {
                    if (it.Value().ShapeType() == TopAbs_EDGE) addImages(it.Value(), images);
                } else if (it.Value().ShapeType() == TopAbs_FACE) {
                    const TopTools_ListOfShape& section = cut.Generated(it.Value());
                    for (TopTools_ListOfShape::Iterator s(section); s.More(); s.Next()) addResultEdge(resultEdges, s.Value(), images);
                }
            }
        }
        out.push_back(static_cast<jint>(images.size()));
        for (jint image : images) out.push_back(image);
        out.push_back(0);  // no face images
        if (out.size() > kMaxHistoryInts) return false;
    }
    return true;
}

/**
 * Edge history of an operation that is only trusted when it is strictly one-to-one (draft, thicken; ADR-0109).
 * `imagesOf(edge, resultEdges, images)` collects the candidate images of one input edge and `deleted(edge)` says
 * whether the algorithm reports it deleted. Exactly one image is KEPT (the very same edge) or MODIFIED; none is
 * DELETED or LOST; several are LOST; and if two input edges claim the same image, all of them are LOST -- never
 * guessed. Same layout as encodeEdgeHistory with one operand. MUST run while g_mutex is held; a Standard_Failure
 * of a single query makes that edge LOST. Returns false beyond kMaxHistoryInts.
 */
template <typename ImagesOf, typename Deleted>
bool appendOneToOneSection(
    TopAbs_ShapeEnum type, const TopoDS_Shape& input, const TopoDS_Shape& result, ImagesOf imagesOf, Deleted deleted, size_t limit,
    std::vector<jint>& out) {
    TopTools_IndexedMapOfShape inputShapes, resultShapes;
    TopExp::MapShapes(input, type, inputShapes);
    TopExp::MapShapes(result, type, resultShapes);
    if (static_cast<size_t>(inputShapes.Extent()) * 3 + 2 > limit) return false;
    std::vector<std::vector<jint>> images(static_cast<size_t>(inputShapes.Extent()));
    std::vector<int> uses(static_cast<size_t>(resultShapes.Extent()), 0);
    std::vector<bool> gone(static_cast<size_t>(inputShapes.Extent()), false);
    for (int i = 1; i <= inputShapes.Extent(); ++i) {
        std::vector<jint>& own = images[static_cast<size_t>(i - 1)];
        try {
            imagesOf(inputShapes(i), resultShapes, own);
            if (own.empty()) gone[static_cast<size_t>(i - 1)] = deleted(inputShapes(i));
        } catch (const Standard_Failure&) {
            own.clear();
        }
        for (jint image : own) ++uses[static_cast<size_t>(image)];
    }
    out.push_back(1);
    out.push_back(static_cast<jint>(inputShapes.Extent()));
    for (int i = 1; i <= inputShapes.Extent(); ++i) {
        const std::vector<jint>& own = images[static_cast<size_t>(i - 1)];
        const bool unique = own.size() == 1 && uses[static_cast<size_t>(own[0])] == 1;
        if (unique) {
            out.push_back(resultShapes(static_cast<int>(own[0] + 1)).IsSame(inputShapes(i)) ? kFateKept : kFateModified);
            out.push_back(1);
            out.push_back(own[0]);
        } else {
            out.push_back(own.empty() && gone[static_cast<size_t>(i - 1)] ? kFateDeleted : kFateLost);
            out.push_back(0);
        }
        if (out.size() > limit) return false;
    }
    return true;
}

template <typename ImagesOf, typename Deleted>
bool encodeOneToOneHistory(
    const TopoDS_Shape& input, const TopoDS_Shape& result, ImagesOf imagesOf, Deleted deleted, std::vector<jint>& out) {
    out.clear();
    return appendOneToOneSection(TopAbs_EDGE, input, result, imagesOf, deleted, kMaxHistoryInts, out);
}

/** Appends the 0-based index of `shape` in `faces` to `images` if it is a face of the result and not yet listed. */
static void addResultFace(const TopTools_IndexedMapOfShape& faces, const TopoDS_Shape& shape, std::vector<jint>& images) {
    if (shape.IsNull() || shape.ShapeType() != TopAbs_FACE) return;
    const int idx = faces.FindIndex(shape);
    if (idx <= 0) return;
    const jint image = static_cast<jint>(idx - 1);
    for (jint known : images) {
        if (known == image) return;
    }
    images.push_back(image);
}

/** One parsed sketch-region loop; samples are a polygon approximation used for orientation/axis checks. */
struct RegionLoop {
    TopoDS_Wire wire;
    double signedArea = 0.0;
    std::vector<gp_Pnt> samples;
};

/**
 * Builds the wire of loop `l` (`n` segments starting at `segIndex`, which is advanced) in the plane z, with its
 * samples and signed area. `fail` reports an IllegalArgumentException and returns false. Shared by
 * buildRegionFace (z = 0) and the loft sections (ADR-0108).
 */
template <typename Fail>
bool buildLoopWire(
    Fail& fail, const std::vector<jint>& kinds, const std::vector<double>& data, int& segIndex, int n, int l, double z,
    RegionLoop& loop) {
    BRepBuilderAPI_MakeWire wireMaker;
    gp_Pnt firstStart;
    gp_Pnt previousEnd;
    for (int k = 0; k < n; ++k, ++segIndex) {
        const double* d = &data[static_cast<size_t>(segIndex) * kSegmentRecord];
        const int kind = kinds[segIndex];
        if (kind == 2) {
            if (n != 1) return fail("a circle segment must be the only segment of its loop");
            double r = d[2];
            if (r < kMinDimension || r > kMaxDimension) {
                return fail("circle radius must be within [" + std::to_string(kMinDimension) + ", " + std::to_string(kMaxDimension) + "]");
            }
            gp_Circ circ(gp_Ax2(gp_Pnt(d[0], d[1], z), gp::DZ()), r);
            BRepBuilderAPI_MakeEdge edgeMaker(circ);
            if (!edgeMaker.IsDone()) return fail("failed to build a circle edge");
            wireMaker.Add(edgeMaker.Edge());
            for (int i = 0; i < 32; ++i) {
                double a = 2.0 * M_PI * i / 32.0;
                loop.samples.push_back(gp_Pnt(d[0] + r * std::cos(a), d[1] + r * std::sin(a), z));
            }
            firstStart = gp_Pnt(d[0] + r, d[1], z);
            previousEnd = firstStart;
        } else if (kind == 0 || kind == 1) {
            gp_Pnt a(d[0], d[1], z);
            gp_Pnt b = kind == 0 ? gp_Pnt(d[2], d[3], z) : gp_Pnt(d[4], d[5], z);
            if (k == 0) {
                firstStart = a;
            } else if (a.Distance(previousEnd) > kRegionContinuityTolerance) {
                return fail("loop " + std::to_string(l) + " is not continuous at segment " + std::to_string(k));
            }
            if (a.Distance(b) <= Precision::Confusion()) {
                return fail("segment " + std::to_string(segIndex) + " has coincident start and end");
            }
            if (kind == 0) {
                BRepBuilderAPI_MakeEdge edgeMaker(a, b);
                if (!edgeMaker.IsDone()) return fail("failed to build a line edge");
                wireMaker.Add(edgeMaker.Edge());
                loop.samples.push_back(a);
            } else {
                gp_Pnt m(d[2], d[3], z);
                GC_MakeArcOfCircle arcMaker(a, m, b);
                if (!arcMaker.IsDone()) return fail("segment " + std::to_string(segIndex) + " is not a valid three-point arc (collinear points?)");
                Handle(Geom_TrimmedCurve) arc = arcMaker.Value();
                BRepBuilderAPI_MakeEdge edgeMaker(arc, arc->FirstParameter(), arc->LastParameter());
                if (!edgeMaker.IsDone()) return fail("failed to build an arc edge");
                wireMaker.Add(edgeMaker.Edge());
                for (int i = 0; i < 16; ++i) {
                    double u = arc->FirstParameter() + (arc->LastParameter() - arc->FirstParameter()) * i / 16.0;
                    loop.samples.push_back(arc->Value(u));
                }
            }
            previousEnd = b;
        } else {
            return fail("segment kind must be 0 (line), 1 (arc) or 2 (circle), got " + std::to_string(kind));
        }
    }
    if (n > 1 && previousEnd.Distance(firstStart) > kRegionContinuityTolerance) {
        return fail("loop " + std::to_string(l) + " is not closed");
    }
    if (!wireMaker.IsDone()) {
        return fail("failed to assemble loop " + std::to_string(l) + " into a wire (BRepBuilderAPI_WireError=" + std::to_string(static_cast<int>(wireMaker.Error())) + ")");
    }
    loop.wire = wireMaker.Wire();
    double area = 0.0;
    for (size_t i = 0; i < loop.samples.size(); ++i) {
        const gp_Pnt& p = loop.samples[i];
        const gp_Pnt& q = loop.samples[(i + 1) % loop.samples.size()];
        area += p.X() * q.Y() - q.X() * p.Y();
    }
    loop.signedArea = area / 2.0;
    if (std::abs(loop.signedArea) <= 1e-12) return fail("loop " + std::to_string(l) + " encloses no area");
    return true;
}

/**
 * Validates and builds the planar face (XY plane) of a region: an outer loop plus optional holes.
 * Layout: loopSizes[l] = segment count of loop l; segKinds[s] in {0 line, 1 arc, 2 circle};
 * segData has kSegmentRecord doubles per segment (line: x1 y1 x2 y2; arc: x1 y1 xm ym x2 y2;
 * circle: cx cy r). Loop 0 is the outer contour. Orientation is normalised natively (outer CCW,
 * holes CW). `allSamples` receives every sampled boundary point (for the revolve axis check).
 * Error texts use IllegalArgumentException; returns false with a pending exception.
 */
bool buildRegionFace(
    JNIEnv* env, jintArray loopSizesArr, jintArray segKindsArr, jdoubleArray segDataArr, const char* fnName,
    TopoDS_Face& out, std::vector<gp_Pnt>& allSamples) {
    const std::string fn(fnName);
    auto fail = [&](const std::string& msg) {
        throwJava(env, "java/lang/IllegalArgumentException", fn + ": " + msg);
        return false;
    };
    if (loopSizesArr == nullptr || segKindsArr == nullptr || segDataArr == nullptr) {
        throwJava(env, "java/lang/NullPointerException", fn + ": region arrays must not be null");
        return false;
    }
    jsize loopCount = env->GetArrayLength(loopSizesArr);
    jsize segCount = env->GetArrayLength(segKindsArr);
    jsize dataLength = env->GetArrayLength(segDataArr);
    if (loopCount < 1 || loopCount > kMaxRegionLoops) {
        return fail("region must have between 1 and " + std::to_string(kMaxRegionLoops) + " loops, got " + std::to_string(loopCount));
    }
    if (segCount < 1 || segCount > kMaxRegionSegments) {
        return fail(
            "region must have between 1 and " + std::to_string(kMaxRegionSegments) + " segments, got " +
            std::to_string(segCount));
    }
    if (static_cast<long long>(dataLength) != static_cast<long long>(segCount) * kSegmentRecord) {
        return fail("segData length must be " + std::to_string(kSegmentRecord) + " x segment count");
    }
    std::vector<jint> loopSizes(loopCount);
    std::vector<jint> kinds(segCount);
    std::vector<double> data(dataLength);
    env->GetIntArrayRegion(loopSizesArr, 0, loopCount, loopSizes.data());
    env->GetIntArrayRegion(segKindsArr, 0, segCount, kinds.data());
    env->GetDoubleArrayRegion(segDataArr, 0, dataLength, data.data());
    if (env->ExceptionCheck()) return false;
    long long total = 0;
    for (jint size : loopSizes) {
        if (size < 1) return fail("every loop must have at least one segment");
        total += size;
    }
    if (total != segCount) return fail("loop sizes must sum to the segment count");
    for (double v : data) {
        if (!std::isfinite(v) || std::abs(v) > kMaxAbsCoordinate) {
            return fail("segment data must be finite and within +/-" + std::to_string(kMaxAbsCoordinate));
        }
    }

    std::vector<RegionLoop> loops;
    int segIndex = 0;
    for (jsize l = 0; l < loopCount; ++l) {
        RegionLoop loop;
        if (!buildLoopWire(fail, kinds, data, segIndex, loopSizes[l], static_cast<int>(l), 0.0, loop)) return false;
        for (const gp_Pnt& p : loop.samples) allSamples.push_back(p);
        loops.push_back(std::move(loop));
    }
    // Outer contour counter-clockwise (face normal +Z), holes clockwise.
    TopoDS_Wire outer = loops[0].wire;
    if (loops[0].signedArea < 0.0) outer.Reverse();
    BRepBuilderAPI_MakeFace faceMaker(outer, Standard_True);
    if (!faceMaker.IsDone()) {
        return fail("failed to build a planar face from the outer loop (BRepBuilderAPI_FaceError=" + std::to_string(static_cast<int>(faceMaker.Error())) + ")");
    }
    for (size_t l = 1; l < loops.size(); ++l) {
        TopoDS_Wire hole = loops[l].wire;
        if (loops[l].signedArea > 0.0) hole.Reverse();
        faceMaker.Add(hole);
    }
    if (!faceMaker.IsDone()) return fail("failed to add a hole loop to the face");
    out = faceMaker.Face();
    return true;
}

// ------------------------------------------------------------------------------------------
// Welle N (persistent naming of generated edges). See docs/adr/ADR-0033-persistent-naming-and-undo.adoc.
// Hand-synchronized with dev.kstep.geometry.OcctKernel.MAX_NAMING_SOURCES.
// ------------------------------------------------------------------------------------------
constexpr int kMaxNamingVertices = 1024;
constexpr int kMaxNamingSegments = 1024;
constexpr double kNamingTolerance = 1e-6;

/** Coordinate queries of one named sweep: vertices (x y) and segments (sx sy ex ey mx my; mid may be NaN). */
struct NamingQuery {
    std::vector<double> vertices;
    std::vector<double> segments;
};

/** Reads and validates the two query arrays of a *Named entry point. Returns false with a pending exception. */
bool readNamingQuery(JNIEnv* env, jdoubleArray verticesArr, jdoubleArray segmentsArr, const char* fnName, NamingQuery& out) {
    const std::string fn(fnName);
    if (verticesArr == nullptr || segmentsArr == nullptr) {
        throwJava(env, "java/lang/NullPointerException", fn + ": naming queries must not be null");
        return false;
    }
    jsize vLen = env->GetArrayLength(verticesArr);
    jsize sLen = env->GetArrayLength(segmentsArr);
    if (vLen % 2 != 0 || vLen / 2 > kMaxNamingVertices) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            fn + ": vertex query must be x,y pairs with at most " + std::to_string(kMaxNamingVertices) + " points");
        return false;
    }
    if (sLen % 6 != 0 || sLen / 6 > kMaxNamingSegments) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            fn + ": segment query must be 6 values per segment with at most " + std::to_string(kMaxNamingSegments) +
                " segments");
        return false;
    }
    if (vLen + sLen == 0) {
        throwJava(env, "java/lang/IllegalArgumentException", fn + ": naming query must not be empty");
        return false;
    }
    out.vertices.assign(static_cast<size_t>(vLen), 0.0);
    out.segments.assign(static_cast<size_t>(sLen), 0.0);
    if (vLen > 0) env->GetDoubleArrayRegion(verticesArr, 0, vLen, out.vertices.data());
    if (sLen > 0) env->GetDoubleArrayRegion(segmentsArr, 0, sLen, out.segments.data());
    if (env->ExceptionCheck()) return false;
    auto bad = [](double v) { return !std::isfinite(v) || std::abs(v) > kMaxAbsCoordinate; };
    for (double v : out.vertices) {
        if (bad(v)) {
            throwJava(env, "java/lang/IllegalArgumentException", fn + ": naming query coordinates must be finite and bounded");
            return false;
        }
    }
    for (size_t s = 0; s + 5 < out.segments.size(); s += 6) {
        for (size_t k = 0; k < 4; ++k) {
            if (bad(out.segments[s + k])) {
                throwJava(env, "java/lang/IllegalArgumentException", fn + ": naming query coordinates must be finite and bounded");
                return false;
            }
        }
        const double mx = out.segments[s + 4];
        const double my = out.segments[s + 5];
        const bool midAbsent = std::isnan(mx) && std::isnan(my);
        if (!midAbsent && (bad(mx) || bad(my))) {
            throwJava(env, "java/lang/IllegalArgumentException", fn + ": naming query midpoint must be finite or absent");
            return false;
        }
    }
    return true;
}

/** Adds the result-edge index of every non-degenerated edge inside `s` to `images` (deduplicated). */
void collectResultEdges(const TopoDS_Shape& s, const TopTools_IndexedMapOfShape& resultEdges, std::vector<jint>& images) {
    for (TopExp_Explorer ex(s, TopAbs_EDGE); ex.More(); ex.Next()) {
        if (BRep_Tool::Degenerated(TopoDS::Edge(ex.Current()))) continue;
        int idx = resultEdges.FindIndex(ex.Current());
        if (idx <= 0) continue;
        jint image = static_cast<jint>(idx - 1);
        bool seen = false;
        for (jint known : images) seen = seen || known == image;
        if (!seen) images.push_back(image);
    }
}

/** Adds the result-face index of every face inside `s` to `images` (deduplicated). */
void collectResultFaces(const TopoDS_Shape& s, const TopTools_IndexedMapOfShape& resultFaces, std::vector<jint>& images) {
    for (TopExp_Explorer ex(s, TopAbs_FACE); ex.More(); ex.Next()) {
        int idx = resultFaces.FindIndex(ex.Current());
        if (idx <= 0) continue;
        jint image = static_cast<jint>(idx - 1);
        bool seen = false;
        for (jint known : images) seen = seen || known == image;
        if (!seen) images.push_back(image);
    }
}

/** The result faces that have an edge of `s` on their boundary (deduplicated), via `ancestors` = EDGE -> FACE map. */
void collectAncestorFaces(
    const TopoDS_Shape& s, const TopTools_IndexedDataMapOfShapeListOfShape& ancestors,
    const TopTools_IndexedMapOfShape& resultFaces, std::vector<jint>& images) {
    for (TopExp_Explorer ex(s, TopAbs_EDGE); ex.More(); ex.Next()) {
        int a = ancestors.FindIndex(ex.Current());
        if (a <= 0) continue;
        for (TopTools_ListOfShape::Iterator it(ancestors.FindFromIndex(a)); it.More(); it.Next()) {
            int idx = resultFaces.FindIndex(it.Value());
            if (idx <= 0) continue;
            jint image = static_cast<jint>(idx - 1);
            bool seen = false;
            for (jint known : images) seen = seen || known == image;
            if (!seen) images.push_back(image);
        }
    }
}

/** `a` without the elements of `b`. */
std::vector<jint> withoutAny(const std::vector<jint>& a, const std::vector<jint>& b) {
    std::vector<jint> out;
    for (jint x : a) {
        if (std::find(b.begin(), b.end(), x) == b.end()) out.push_back(x);
    }
    return out;
}

/** Finds the unique vertex of `verts` within tolerance of (x, y). 0 = found, 1 = none, 2 = ambiguous. */
int findNamingVertex(const TopTools_IndexedMapOfShape& verts, double x, double y, int& index) {
    int found = 0;
    for (int i = 1; i <= verts.Extent(); ++i) {
        const TopoDS_Vertex& v = TopoDS::Vertex(verts(i));
        gp_Pnt p = BRep_Tool::Pnt(v);
        double tol = std::max(kNamingTolerance, BRep_Tool::Tolerance(v));
        if (std::hypot(p.X() - x, p.Y() - y) <= tol) {
            ++found;
            index = i;
        }
    }
    return found == 0 ? 1 : (found == 1 ? 0 : 2);
}

/**
 * Finds the unique edge of `edges` whose end vertices (both in `verts`) are the vertices at the segment query
 * `d` = (sx, sy, ex, ey, mx, my) and, if the midpoint is given, that passes within tolerance of (mx, my, z). 0 = found;
 * 2 with `error` set when nothing or several edges match.
 */
int matchProfileSegment(
    const TopTools_IndexedMapOfShape& verts, const TopTools_IndexedMapOfShape& edges, const double* d, double z,
    size_t queryIndex, TopoDS_Edge& matched, std::string& error) {
    int vs = 0;
    int ve = 0;
    int a = findNamingVertex(verts, d[0], d[1], vs);
    int b = findNamingVertex(verts, d[2], d[3], ve);
    if (a != 0 || b != 0) {
        error = std::string("segment query ") + std::to_string(queryIndex) +
            " has an end point that matches no unique vertex of the profile face";
        return 2;
    }
    const bool hasMid = !std::isnan(d[4]);
    int matches = 0;
    for (int e = 1; e <= edges.Extent(); ++e) {
        const TopoDS_Edge edge = TopoDS::Edge(edges(e));
        TopoDS_Vertex v1;
        TopoDS_Vertex v2;
        TopExp::Vertices(edge, v1, v2);
        if (v1.IsNull() || v2.IsNull()) continue;
        int i1 = verts.FindIndex(v1);
        int i2 = verts.FindIndex(v2);
        if (!((i1 == vs && i2 == ve) || (i1 == ve && i2 == vs))) continue;
        if (hasMid) {
            BRepBuilderAPI_MakeVertex midMaker(gp_Pnt(d[4], d[5], z));
            BRepExtrema_DistShapeShape dist(edge, midMaker.Vertex());
            if (!dist.IsDone() || dist.Value() > kNamingTolerance) continue;
        }
        ++matches;
        matched = edge;
    }
    if (matches != 1) {
        error = std::string("segment query ") + std::to_string(queryIndex) +
            (matches == 0 ? " matches no edge of the profile face" : " is ambiguous (several edges match)");
        return 2;
    }
    return 0;
}

/** The result edges of the shapes `Generated(edge)` made by `maker` that also lie in the first / last cap. */
template <class Maker>
void collectCapImages(
    Maker& maker, const TopoDS_Edge& edge, const TopTools_IndexedMapOfShape& resultEdges, std::vector<jint>& starts,
    std::vector<jint>& ends) {
    std::vector<jint> lateral;
    const TopTools_ListOfShape& generated = maker.Generated(edge);
    for (TopTools_ListOfShape::Iterator it(generated); it.More(); it.Next()) {
        collectResultEdges(it.Value(), resultEdges, lateral);
    }
    std::vector<jint> first;
    std::vector<jint> last;
    collectResultEdges(maker.FirstShape(), resultEdges, first);
    collectResultEdges(maker.LastShape(), resultEdges, last);
    auto contains = [](const std::vector<jint>& v, jint x) { return std::find(v.begin(), v.end(), x) != v.end(); };
    for (jint i : first) {
        if (contains(lateral, i)) starts.push_back(i);
    }
    for (jint i : last) {
        if (contains(lateral, i)) ends.push_back(i);
    }
}

/**
 * Encodes, for a freshly swept `face`, the images of the queried vertices (SIDE edges, `Generated(vertex)`) and
 * segments (START / END copies, `FirstShape(edge)` / `LastShape(edge)`) as indices into the edge map of `result`.
 * Layout: [vCount, (n, idx...)*, sCount, (nStart, idx..., nEnd, idx...)*, 1, (nSide, idx..., nStart, idx..., nEnd,
 * idx...)*] (face indices into the face map of `result`, one triple per segment query, ADR-0134). The face and the freshly built sweep share no
 * TShape with a registered shape, so no lock is needed. Returns 0 on success, 1 if the encoding is too large, 2 with
 * `error` set when a query does not match the face (an unknown PointAt / SegmentAt, or ambiguous).
 */
template <class Maker>
int encodeGeneration(
    Maker& maker, const TopoDS_Face& face, const NamingQuery& q, const TopoDS_Shape& result, std::vector<jint>& out,
    std::string& error) {
    TopTools_IndexedMapOfShape faceVerts;
    TopTools_IndexedMapOfShape faceEdges;
    TopTools_IndexedMapOfShape resultEdges;
    TopExp::MapShapes(face, TopAbs_VERTEX, faceVerts);
    TopExp::MapShapes(face, TopAbs_EDGE, faceEdges);
    TopExp::MapShapes(result, TopAbs_EDGE, resultEdges);
    // ADR-0134: face images per segment query, appended after the edge section (see the layout above).
    TopTools_IndexedMapOfShape resultFaces;
    TopTools_IndexedDataMapOfShapeListOfShape edgeToFaces;
    TopExp::MapShapes(result, TopAbs_FACE, resultFaces);
    TopExp::MapShapesAndAncestors(result, TopAbs_EDGE, TopAbs_FACE, edgeToFaces);
    std::vector<jint> faceBlock;
    out.clear();
    const size_t vCount = q.vertices.size() / 2;
    out.push_back(static_cast<jint>(vCount));
    for (size_t i = 0; i < vCount; ++i) {
        int vi = 0;
        int status = findNamingVertex(faceVerts, q.vertices[2 * i], q.vertices[2 * i + 1], vi);
        if (status != 0) {
            error = std::string("vertex query ") + std::to_string(i) +
                (status == 1 ? " matches no vertex of the profile face" : " is ambiguous (two vertices within tolerance)");
            return 2;
        }
        std::vector<jint> images;
        const TopTools_ListOfShape& generated = maker.Generated(faceVerts(vi));
        for (TopTools_ListOfShape::Iterator it(generated); it.More(); it.Next()) {
            if (it.Value().ShapeType() != TopAbs_EDGE) continue;
            collectResultEdges(it.Value(), resultEdges, images);
        }
        out.push_back(static_cast<jint>(images.size()));
        for (jint image : images) out.push_back(image);
        if (out.size() > kMaxHistoryInts) return 1;
    }
    const size_t sCount = q.segments.size() / 6;
    out.push_back(static_cast<jint>(sCount));
    for (size_t i = 0; i < sCount; ++i) {
        const double* d = &q.segments[i * 6];
        TopoDS_Edge matched;
        if (matchProfileSegment(faceVerts, faceEdges, d, 0.0, i, matched, error) != 0) return 2;
        std::vector<jint> starts;
        std::vector<jint> ends;
        if constexpr (std::is_same<Maker, BRepOffsetAPI_MakePipe>::value) {
            // MakePipe has no FirstShape(edge) / LastShape(edge): the start and end copies of a profile edge are
            // the edges of the first / last cap that also belong to the lateral faces generated from that edge
            // (ADR-0129, spike S1..S7).
            collectCapImages(maker, matched, resultEdges, starts, ends);
        } else {
            collectResultEdges(maker.FirstShape(matched), resultEdges, starts);
            collectResultEdges(maker.LastShape(matched), resultEdges, ends);
        }
        out.push_back(static_cast<jint>(starts.size()));
        for (jint image : starts) out.push_back(image);
        out.push_back(static_cast<jint>(ends.size()));
        for (jint image : ends) out.push_back(image);
        if (out.size() > kMaxHistoryInts) return 1;
        // SIDE = faces generated from the edge; START / END = the cap faces carrying the first / last copy of the edge.
        // A face that carries BOTH copies (an edge on a revolve axis) is no cap of one end and is dropped (ADR-0134, G3b).
        std::vector<jint> sideFaces;
        const TopTools_ListOfShape& generatedFaces = maker.Generated(matched);
        for (TopTools_ListOfShape::Iterator it(generatedFaces); it.More(); it.Next()) {
            collectResultFaces(it.Value(), resultFaces, sideFaces);
        }
        std::vector<jint> startFaces;
        std::vector<jint> endFaces;
        if (!sideFaces.empty()) {
            if constexpr (std::is_same<Maker, BRepOffsetAPI_MakePipe>::value) {
                collectResultFaces(maker.FirstShape(), resultFaces, startFaces);
                collectResultFaces(maker.LastShape(), resultFaces, endFaces);
            } else {
                std::vector<jint> firstAnc;
                std::vector<jint> lastAnc;
                collectAncestorFaces(maker.FirstShape(matched), edgeToFaces, resultFaces, firstAnc);
                collectAncestorFaces(maker.LastShape(matched), edgeToFaces, resultFaces, lastAnc);
                startFaces = withoutAny(withoutAny(firstAnc, sideFaces), lastAnc);
                endFaces = withoutAny(withoutAny(lastAnc, sideFaces), firstAnc);
            }
        }
        faceBlock.push_back(static_cast<jint>(sideFaces.size()));
        for (jint image : sideFaces) faceBlock.push_back(image);
        faceBlock.push_back(static_cast<jint>(startFaces.size()));
        for (jint image : startFaces) faceBlock.push_back(image);
        faceBlock.push_back(static_cast<jint>(endFaces.size()));
        for (jint image : endFaces) faceBlock.push_back(image);
        if (out.size() + 1 + faceBlock.size() > kMaxHistoryInts) return 1;
    }
    out.push_back(1);  // face section present
    out.insert(out.end(), faceBlock.begin(), faceBlock.end());
    return 0;
}

// Welle G1 (ADR-0107): a revolve axis line in the profile's XY plane, direction normalised.
struct RevolveLine2d {
    double ox, oy, dx, dy;
};

// Validates BEFORE any gp_Dir is built (a null vector would raise Standard_ConstructionError). Returns false with a
// pending IllegalArgumentException.
static bool readRevolveLine(
    JNIEnv* env, double ox, double oy, double dx, double dy, const std::string& fn, RevolveLine2d& out) {
    if (!std::isfinite(ox) || !std::isfinite(oy) || std::abs(ox) > kMaxAbsCoordinate ||
        std::abs(oy) > kMaxAbsCoordinate) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            fn + ": axis origin must be finite and within +/-" + std::to_string(kMaxAbsCoordinate));
        return false;
    }
    const double length = std::hypot(dx, dy);
    if (!std::isfinite(dx) || !std::isfinite(dy) || !std::isfinite(length) || length < kMinDirectionLength) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            fn + ": axis direction must be finite with length >= " + std::to_string(kMinDirectionLength));
        return false;
    }
    out = RevolveLine2d{ox, oy, dx / length, dy / length};
    return true;
}

// Signed distance of (x, y) from the axis line.
static inline double sideOf(const RevolveLine2d& line, double x, double y) {
    return (x - line.ox) * line.dy - (y - line.oy) * line.dx;
}

static gp_Ax1 toAx1(const RevolveLine2d& line) {
    return gp_Ax1(gp_Pnt(line.ox, line.oy, 0.0), gp_Dir(line.dx, line.dy, 0.0));
}

// All points on one side of the line (on the line is fine) and within the largest allowed rotation radius.
static bool checkLineSides(
    JNIEnv* env, const RevolveLine2d& line, const std::vector<std::pair<double, double>>& points,
    const std::string& fn, const char* what) {
    bool anyPositive = false;
    bool anyNegative = false;
    for (const auto& p : points) {
        const double s = sideOf(line, p.first, p.second);
        if (!(std::abs(s) <= kMaxAbsCoordinate)) {
            throwJava(
                env, "java/lang/IllegalArgumentException",
                fn + ": " + what + " must stay within " + std::to_string(kMaxAbsCoordinate) + " of the axis line");
            return false;
        }
        if (s > kRevolveAxisSideTolerance) anyPositive = true;
        if (s < -kRevolveAxisSideTolerance) anyNegative = true;
    }
    if (anyPositive && anyNegative) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            fn + ": " + what + " crosses the rotation axis line (all points must be on one side)");
        return false;
    }
    return true;
}

/**
 * The ONE construction path of every extrude/revolve of a planar face (plain and named): builds the sweep and, if
 * `q` is set, the generation map. Returns false with a pending Java exception.
 */
bool buildSweep(
    JNIEnv* env, const TopoDS_Face& face, bool revolve, double height, double angleDeg, const gp_Ax1& rotationAxis,
    const NamingQuery* q,
    TopoDS_Shape& result, std::vector<jint>& map) {
    std::string error;
    int status = 0;
    if (!revolve) {
        BRepPrimAPI_MakePrism maker(face, gp_Vec(0.0, 0.0, height));
        maker.Build();
        if (!maker.IsDone()) {
            throwJava(env, "java/lang/IllegalStateException", "BRepPrimAPI_MakePrism did not complete");
            return false;
        }
        result = TopoDS_Shape(maker.Shape());
        if (q != nullptr) status = encodeGeneration(maker, face, *q, result, map, error);
    } else {
        // Full revolution uses the angle-less overload (a closed solid); passing 2*pi can leave seam artefacts.
        const bool full = std::abs(angleDeg - 360.0) <= 1e-9;
        if (full) {
            BRepPrimAPI_MakeRevol maker(face, rotationAxis);
            maker.Build();
            if (!maker.IsDone()) {
                throwJava(env, "java/lang/IllegalStateException", "BRepPrimAPI_MakeRevol did not complete");
                return false;
            }
            result = TopoDS_Shape(maker.Shape());
            if (q != nullptr) status = encodeGeneration(maker, face, *q, result, map, error);
        } else {
            BRepPrimAPI_MakeRevol maker(face, rotationAxis, angleDeg * M_PI / 180.0);
            maker.Build();
            if (!maker.IsDone()) {
                throwJava(env, "java/lang/IllegalStateException", "BRepPrimAPI_MakeRevol did not complete");
                return false;
            }
            result = TopoDS_Shape(maker.Shape());
            if (q != nullptr) status = encodeGeneration(maker, face, *q, result, map, error);
        }
    }
    if (status == 1) {
        throwJava(env, "java/lang/IllegalArgumentException", "generation map exceeds the size limit");
        return false;
    }
    if (status == 2) {
        // A user-supplied PointAt / SegmentAt that matches nothing is an argument error.
        throwJava(env, "java/lang/IllegalArgumentException", "generation map: " + error);
        return false;
    }
    return true;
}

extern "C" {

namespace {
// Detaches OCCT's default message printers for its lifetime. See the call site in
// nativeWriteStep for why.
struct PrinterSilencer {
    Handle(Message_Messenger) messenger;
    Message_SequenceOfPrinters saved;
    PrinterSilencer() : messenger(Message::DefaultMessenger()) {
        if (!messenger.IsNull()) {
            saved = messenger->Printers();
            messenger->ChangePrinters().Clear();
        }
    }
    ~PrinterSilencer() {
        if (!messenger.IsNull()) {
            messenger->ChangePrinters() = saved;
        }
    }
    PrinterSilencer(const PrinterSilencer&) = delete;
    PrinterSilencer& operator=(const PrinterSilencer&) = delete;
};

// These helpers use C++ types in their signatures, so they must not have C linkage.
extern "C++" {
/** Closes the XCAF document on EVERY path: XCAFApp_Application keeps documents alive otherwise. */
struct XcafDocumentGuard {
    Handle(XCAFApp_Application) app;
    Handle(TDocStd_Document) doc;
    ~XcafDocumentGuard() {
        try {
            if (!app.IsNull() && !doc.IsNull()) {
                app->Close(doc);
            }
        } catch (...) {
        }
    }
};

std::string sanitizeTypeName(const char* raw) {
    std::string out;
    if (raw == nullptr) return out;
    for (const char* c = raw; *c != '\0' && out.size() < 64; ++c) {
        char ch = *c;
        if (ch >= 'a' && ch <= 'z') ch = static_cast<char>(ch - 'a' + 'A');
        if ((ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9') || ch == '_') out.push_back(ch);
    }
    return out;
}

std::u16string labelName(const TDF_Label& label, int maxChars) {
    Handle(TDataStd_Name) n;
    if (!label.FindAttribute(TDataStd_Name::GetID(), n)) return std::u16string();
    const TCollection_ExtendedString& ext = n->Get();
    int len = ext.Length();
    if (len > maxChars) len = maxChars;
    std::u16string out;
    out.reserve(static_cast<size_t>(len));
    const Standard_ExtString raw = ext.ToExtString();
    for (int i = 0; i < len; ++i) {
        const char16_t ch = static_cast<char16_t>(raw[i]);
        if (ch < 0x20 || (ch >= 0x7f && ch <= 0x9f)) continue;  // control characters never reach output
        out.push_back(ch);
    }
    return out;
}

std::string labelEntry(const TDF_Label& label) {
    TCollection_AsciiString e;
    TDF_Tool::Entry(label, e);
    return std::string(e.ToCString());
}

int countFaces(const TopoDS_Shape& shape) {
    TopTools_IndexedMapOfShape faces;
    TopExp::MapShapes(shape, TopAbs_FACE, faces);
    return faces.Extent();
}


std::u16string sanitizeExtString(const TCollection_ExtendedString& ext, int maxChars) {
    int len = ext.Length();
    if (len > maxChars) len = maxChars;
    std::u16string out;
    out.reserve(static_cast<size_t>(len));
    const Standard_ExtString raw = ext.ToExtString();
    for (int i = 0; i < len; ++i) {
        const char16_t ch = static_cast<char16_t>(raw[i]);
        if (ch < 0x20 || (ch >= 0x7f && ch <= 0x9f)) continue;  // control characters never reach output
        out.push_back(ch);
    }
    return out;
}

std::string sanitizeUnitName(const TCollection_AsciiString& raw) {
    std::string out;
    for (int i = 1; i <= raw.Length() && out.size() < 32; ++i) {
        const char ch = raw.Value(i);
        if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9') || ch == '_' ||
            ch == '-' || ch == '.' || ch == ' ') {
            out.push_back(ch);
        }
    }
    return out;
}

/**
 * Typed length-unit check (ADR-0038), BEFORE Transfer(): a context whose length unit cannot be resolved
 * (conversion factor zero, negative, not finite) makes OCCT produce garbage geometry (bounding box of 1e100),
 * so such a file is rejected here. A file without any length unit is not an error: OCCT reads it as
 * millimetres and the importer reports it.
 */
bool inspectLengthUnits(
    STEPCAFControl_Reader& reader, const Handle(Interface_InterfaceModel)& model, ImportSession& out,
    std::string& errClass, std::string& errMsg) {
    const int entityCount = model->NbEntities();
    bool haveFactor = false;
    bool mixed = false;
    double first = 1.0;
    for (int i = 1; i <= entityCount; ++i) {
        Handle(Standard_Transient) ent = model->Value(i);
        if (ent.IsNull()) continue;
        Handle(StepRepr_GlobalUnitAssignedContext) guac;
        Handle(StepGeom_GeometricRepresentationContextAndGlobalUnitAssignedContext) a =
            Handle(StepGeom_GeometricRepresentationContextAndGlobalUnitAssignedContext)::DownCast(ent);
        if (!a.IsNull()) guac = a->GlobalUnitAssignedContext();
        Handle(StepGeom_GeomRepContextAndGlobUnitAssCtxAndGlobUncertaintyAssCtx) b =
            Handle(StepGeom_GeomRepContextAndGlobUnitAssCtxAndGlobUncertaintyAssCtx)::DownCast(ent);
        if (!b.IsNull()) guac = b->GlobalUnitAssignedContext();
        if (guac.IsNull()) continue;
        STEPConstruct_UnitContext ctx;
        // The status only describes the LAST unit of the context (e.g. mass or time yields 11 because
        // SiUnitNameFactor knows only metre/radian/steradian), so it says nothing about the length unit and
        // is deliberately ignored; only a resolved length factor is judged below.
        ctx.ComputeFactors(guac);
        if (!ctx.LengthDone()) continue;  // no length unit in this context
        const double f = ctx.LengthFactor();
        if (!std::isfinite(f) || f <= 0.0) {
            errClass = "java/lang/IllegalArgumentException";
            errMsg = "unit: the file's length unit cannot be resolved (conversion factor is not a positive number)";
            return false;
        }
        if (!haveFactor) {
            haveFactor = true;
            first = f;
        } else if (std::abs(f - first) > 1e-9 * std::max(1.0, std::abs(first))) {
            mixed = true;
        }
    }
    if (!haveFactor) {
        out.unitState = 1;
        out.unitFactorToMm = std::nan("");
    } else {
        out.unitState = mixed ? 2 : 0;
        out.unitFactorToMm = first;
    }
    TColStd_SequenceOfAsciiString lens, angs, sols;
    reader.ChangeReader().FileUnits(lens, angs, sols);
    for (int i = 1; i <= lens.Length() && static_cast<int>(out.unitNames.size()) < kMaxUnitNames; ++i) {
        std::string n = sanitizeUnitName(lens.Value(i));
        if (n.empty()) continue;
        bool dup = false;
        for (const auto& e : out.unitNames) dup = dup || e == n;
        if (!dup) out.unitNames.push_back(n);
    }
    return true;
}

/**
 * Product-structure depth and cycle check over the typed usage entities, BEFORE Transfer() (ADR-0038):
 * OCCT transfers NAUO chains recursively, so a chain of several thousand levels (a few MB of text, below
 * every other limit) could exhaust the native stack. Iterative post-order DFS; the longest chain of usages
 * is compared with maxDepth. A cycle is reported WITHOUT the `limit:` prefix (read_failed, as before).
 */
bool checkStructureDepth(
    const Handle(Interface_InterfaceModel)& model, int maxDepth, long long maxOccurrences, std::string& errClass,
    std::string& errMsg) {
    const int n = model->NbEntities();
    std::vector<std::vector<int>> children(static_cast<size_t>(n) + 1);
    bool any = false;
    for (int i = 1; i <= n; ++i) {
        Handle(StepRepr_ProductDefinitionUsage) use = Handle(StepRepr_ProductDefinitionUsage)::DownCast(model->Value(i));
        if (use.IsNull()) continue;
        Handle(StepBasic_ProductDefinition) from = use->RelatingProductDefinition();
        if (from.IsNull()) from = use->RelatingProductDefinitionAP242().ProductDefinition();
        Handle(StepBasic_ProductDefinition) to = use->RelatedProductDefinition();
        if (to.IsNull()) to = use->RelatedProductDefinitionAP242().ProductDefinition();
        if (from.IsNull() || to.IsNull()) continue;
        const int a = model->Number(from);
        const int b = model->Number(to);
        if (a <= 0 || b <= 0) continue;
        children[static_cast<size_t>(a)].push_back(b);
        any = true;
    }
    if (!any) return true;
    std::vector<char> color(static_cast<size_t>(n) + 1, 0);  // 0 white, 1 grey, 2 black
    std::vector<int> height(static_cast<size_t>(n) + 1, 0);
    // Part occurrences below a node after expansion: 1 for a leaf, else the sum over the child EDGES (a duplicated
    // usage counts twice), saturated just above the limit. A diamond chain doubles per level while the height grows
    // by one, so the depth check alone lets 2^31 occurrences through.
    std::vector<long long> leaves(static_cast<size_t>(n) + 1, 0);
    std::vector<char> hasParent(static_cast<size_t>(n) + 1, 0);
    for (int v = 1; v <= n; ++v) {
        for (int c : children[static_cast<size_t>(v)]) hasParent[static_cast<size_t>(c)] = 1;
    }
    long long occurrences = 0;
    int longest = 0;
    std::vector<std::pair<int, size_t>> stack;
    for (int root = 1; root <= n; ++root) {
        if (color[static_cast<size_t>(root)] != 0 || children[static_cast<size_t>(root)].empty()) continue;
        stack.emplace_back(root, 0);
        color[static_cast<size_t>(root)] = 1;
        while (!stack.empty()) {
            auto& top = stack.back();
            const int v = top.first;
            const auto& ch = children[static_cast<size_t>(v)];
            if (top.second < ch.size()) {
                const int c = ch[top.second++];
                if (color[static_cast<size_t>(c)] == 1) {
                    errClass = "java/lang/IllegalArgumentException";
                    errMsg = "cyclic product structure: an assembly contains itself";
                    return false;
                }
                if (color[static_cast<size_t>(c)] == 0) {
                    color[static_cast<size_t>(c)] = 1;
                    stack.emplace_back(c, 0);
                }
            } else {
                int h = 0;
                long long below = ch.empty() ? 1 : 0;
                for (int c : ch) {
                    h = std::max(h, height[static_cast<size_t>(c)] + 1);
                    below = std::min(below + leaves[static_cast<size_t>(c)], maxOccurrences + 1);
                }
                height[static_cast<size_t>(v)] = h;
                leaves[static_cast<size_t>(v)] = below;
                longest = std::max(longest, h);
                color[static_cast<size_t>(v)] = 2;
                stack.pop_back();
            }
        }
        if (longest > maxDepth) {
            errClass = "java/lang/IllegalArgumentException";
            errMsg = "limit: assembly depth " + std::to_string(longest) + " exceeds " + std::to_string(maxDepth);
            return false;
        }
    }
    // Sum over the top-level assemblies (no parent); stand-alone parts are bounded by the part limit.
    for (int v = 1; v <= n; ++v) {
        if (hasParent[static_cast<size_t>(v)] || children[static_cast<size_t>(v)].empty()) continue;
        occurrences = std::min(occurrences + leaves[static_cast<size_t>(v)], maxOccurrences + 1);
    }
    if (occurrences > maxOccurrences) {
        errClass = "java/lang/IllegalArgumentException";
        errMsg = "limit: more than " + std::to_string(maxOccurrences) + " part occurrences after expansion";
        return false;
    }
    return true;
}

/**
 * Weighted expansion cost of the colour reader BEFORE Transfer() (ADR-0038). OCCT walks, per styled item, its
 * PRESENTATION_STYLE_ASSIGNMENTs, their style selects, the SURFACE_SIDE_STYLE elements of each SURFACE_STYLE_USAGE
 * and the fill styles of each FILL_AREA_STYLE (or the properties of a rendering) as nested loops. The cost of one
 * styled item is therefore sum over PSA ( sum over styles ( sum over side-style elements ( max(1, inner list) ) ) ),
 * at least 1. PSA and SURFACE_SIDE_STYLE costs are memoised per entity number, so the scan is linear in the file even
 * when every styled item shares one deep chain. Runs after the per-list caps, so every factor is <= 64 and the total
 * fits in 64 bits without saturation. Above kMaxStyleExpansionWork the read fails with `limit:` (KSTEP-I-010).
 */
bool checkStyleExpansionWork(const Handle(Interface_InterfaceModel)& model, std::string& errClass, std::string& errMsg) {
    const int n = model->NbEntities();
    std::vector<long long> memo(static_cast<size_t>(n) + 1, -1);
    auto sideCost = [&](const Handle(StepVisual_SurfaceSideStyle)& sss) -> long long {
        const int id = model->Number(sss);
        if (id > 0 && memo[static_cast<size_t>(id)] >= 0) return memo[static_cast<size_t>(id)];
        long long c = 0;
        for (int i = 1; i <= sss->NbStyles(); ++i) {
            const StepVisual_SurfaceStyleElementSelect sel = sss->StylesValue(i);
            long long inner = 1;
            Handle(StepVisual_SurfaceStyleFillArea) ssfa = sel.SurfaceStyleFillArea();
            if (!ssfa.IsNull() && !ssfa->FillArea().IsNull()) {
                inner = std::max(1, ssfa->FillArea()->NbFillStyles());
            } else {
                Handle(StepVisual_SurfaceStyleRenderingWithProperties) rwp =
                    Handle(StepVisual_SurfaceStyleRenderingWithProperties)::DownCast(sel.Value());
                if (!rwp.IsNull() && !rwp->Properties().IsNull()) inner = std::max(1, rwp->Properties()->Length());
            }
            c += inner;
        }
        c = std::max(1LL, c);
        if (id > 0) memo[static_cast<size_t>(id)] = c;
        return c;
    };
    auto psaCost = [&](const Handle(StepVisual_PresentationStyleAssignment)& psa) -> long long {
        const int id = model->Number(psa);
        if (id > 0 && memo[static_cast<size_t>(id)] >= 0) return memo[static_cast<size_t>(id)];
        long long c = 0;
        for (int i = 1; i <= psa->NbStyles(); ++i) {
            const StepVisual_PresentationStyleSelect sel = psa->StylesValue(i);
            Handle(StepVisual_SurfaceStyleUsage) ssu = sel.SurfaceStyleUsage();
            c += (!ssu.IsNull() && !ssu->Style().IsNull()) ? sideCost(ssu->Style()) : 1;
        }
        c = std::max(1LL, c);
        if (id > 0) memo[static_cast<size_t>(id)] = c;
        return c;
    };
    long long work = 0;
    for (int i = 1; i <= n; ++i) {
        Handle(StepVisual_StyledItem) item = Handle(StepVisual_StyledItem)::DownCast(model->Value(i));
        if (item.IsNull()) continue;
        long long c = 0;
        for (int j = 1; j <= item->NbStyles(); ++j) {
            const Handle(StepVisual_PresentationStyleAssignment)& psa = item->StylesValue(j);
            c += psa.IsNull() ? 1 : psaCost(psa);
        }
        work += std::max(1LL, c);
        if (work > kMaxStyleExpansionWork) {
            errClass = "java/lang/IllegalArgumentException";
            errMsg = "limit: style expansion work exceeds " + std::to_string(kMaxStyleExpansionWork);
            return false;
        }
    }
    return true;
}

/**
 * Typed count of layer assignments and colour definitions BEFORE Transfer() (ADR-0038). The linear label
 * search inside OCCT's layer / colour readers makes the transfer quadratic in these counts, and the
 * process-global g_mutex is held meanwhile, so an unbounded count is a CPU denial of service.
 */
bool checkStyleRecordCounts(const Handle(Interface_InterfaceModel)& model, std::string& errClass, std::string& errMsg) {
    const int n = model->NbEntities();
    int layers = 0;
    int colours = 0;
    int transparencies = 0;
    int renderings = 0;
    int styledItems = 0;
    for (int i = 1; i <= n; ++i) {
        Handle(Standard_Transient) ent = model->Value(i);
        if (ent.IsNull()) continue;
        if (ent->IsKind(STANDARD_TYPE(StepVisual_PresentationLayerAssignment))) {
            if (++layers > kMaxLayerAssignments) {
                errClass = "java/lang/IllegalArgumentException";
                errMsg = "limit: layer assignment count exceeds " + std::to_string(kMaxLayerAssignments);
                return false;
            }
        } else if (ent->IsKind(STANDARD_TYPE(StepVisual_ColourSpecification))) {
            if (++colours > kMaxColourDefinitions) {
                errClass = "java/lang/IllegalArgumentException";
                errMsg = "limit: colour definition count exceeds " + std::to_string(kMaxColourDefinitions);
                return false;
            }
        } else if (ent->IsKind(STANDARD_TYPE(StepVisual_SurfaceStyleTransparent))) {
            // OCCT 7.9.2 (Ubuntu 26.04) aborts the process with "stack smashing detected" while reading a
            // transparency above 1 (alpha below 0) or a non-finite one, and no release clamps the value. A file whose
            // transparency lies outside 0..1 is not valid AP242 anyway, so it is refused before Transfer().
            const double transparency =
                static_cast<double>(Handle(StepVisual_SurfaceStyleTransparent)::DownCast(ent)->Transparency());
            if (!std::isfinite(transparency) || transparency < 0.0 || transparency > 1.0) {
                errClass = "java/lang/IllegalArgumentException";
                errMsg = "limit: SURFACE_STYLE_TRANSPARENT value is not a finite number in 0..1";
                return false;
            }
            if (++transparencies > kMaxTransparencyDefinitions) {
                errClass = "java/lang/IllegalArgumentException";
                errMsg = "limit: colour definition count (transparency) exceeds " +
                         std::to_string(kMaxTransparencyDefinitions);
                return false;
            }
        } else if (ent->IsKind(STANDARD_TYPE(StepVisual_SurfaceStyleRenderingWithProperties))) {
            if (++renderings > kMaxRenderingPropertyRecords) {
                errClass = "java/lang/IllegalArgumentException";
                errMsg = "limit: colour definition count (rendering) exceeds " +
                         std::to_string(kMaxRenderingPropertyRecords);
                return false;
            }
        } else if (ent->IsKind(STANDARD_TYPE(StepVisual_StyledItem))) {
            if (++styledItems > kMaxStyledItems) {
                errClass = "java/lang/IllegalArgumentException";
                errMsg = "limit: styled item count exceeds " + std::to_string(kMaxStyledItems);
                return false;
            }
            if (Handle(StepVisual_StyledItem)::DownCast(ent)->NbStyles() > kMaxStyleListLength) {
                errClass = "java/lang/IllegalArgumentException";
                errMsg = "limit: style list length exceeds " + std::to_string(kMaxStyleListLength);
                return false;
            }
        } else if (ent->IsKind(STANDARD_TYPE(StepVisual_PresentationStyleAssignment))) {
            if (Handle(StepVisual_PresentationStyleAssignment)::DownCast(ent)->NbStyles() > kMaxStyleListLength) {
                errClass = "java/lang/IllegalArgumentException";
                errMsg = "limit: style list length exceeds " + std::to_string(kMaxStyleListLength);
                return false;
            }
        } else if (ent->IsKind(STANDARD_TYPE(StepVisual_SurfaceSideStyle))) {
            if (Handle(StepVisual_SurfaceSideStyle)::DownCast(ent)->NbStyles() > kMaxStyleListLength) {
                errClass = "java/lang/IllegalArgumentException";
                errMsg = "limit: style list length exceeds " + std::to_string(kMaxStyleListLength);
                return false;
            }
        } else if (ent->IsKind(STANDARD_TYPE(StepVisual_FillAreaStyle))) {
            if (Handle(StepVisual_FillAreaStyle)::DownCast(ent)->NbFillStyles() > kMaxStyleListLength) {
                errClass = "java/lang/IllegalArgumentException";
                errMsg = "limit: style list length exceeds " + std::to_string(kMaxStyleListLength);
                return false;
            }
        }
        // Not an else-branch: SURFACE_STYLE_RENDERING_WITH_PROPERTIES is counted above already.
        Handle(StepVisual_SurfaceStyleRenderingWithProperties) rwp =
            Handle(StepVisual_SurfaceStyleRenderingWithProperties)::DownCast(ent);
        if (!rwp.IsNull() && !rwp->Properties().IsNull() && rwp->Properties()->Length() > kMaxStyleListLength) {
            errClass = "java/lang/IllegalArgumentException";
            errMsg = "limit: style list length exceeds " + std::to_string(kMaxStyleListLength);
            return false;
        }
    }
    if (styledItems > 0 && !checkStyleExpansionWork(model, errClass, errMsg)) return false;
    // Every styled item scans the whole colour table once; the table holds at most colours + renderings entries.
    const long long work = static_cast<long long>(styledItems) * (static_cast<long long>(colours) + renderings);
    if (work > kMaxStyledItemColourWork) {
        errClass = "java/lang/IllegalArgumentException";
        errMsg = "limit: styled item colour work " + std::to_string(work) + " exceeds " +
                 std::to_string(kMaxStyledItemColourWork);
        return false;
    }
    return true;
}

/**
 * OVER_RIDING_STYLED_ITEM chains BEFORE Transfer() (ADR-0038): follows OverRiddenStyle() from every overriding item,
 * memoised per entity number (linear in the file). A cycle (including a self reference) or a chain deeper than
 * kMaxOverrideDepth fails with `limit:` (KSTEP-I-010).
 */
bool checkOverrideChains(const Handle(Interface_InterfaceModel)& model, std::string& errClass, std::string& errMsg) {
    const int n = model->NbEntities();
    std::vector<int> depth(static_cast<size_t>(n) + 1, -1);  // -1 unknown, -2 on the current path
    std::vector<int> path;
    for (int i = 1; i <= n; ++i) {
        if (depth[static_cast<size_t>(i)] >= 0) continue;
        if (Handle(StepVisual_OverRidingStyledItem)::DownCast(model->Value(i)).IsNull()) continue;
        path.clear();
        int cur = i;
        int base = 0;
        while (true) {
            Handle(StepVisual_OverRidingStyledItem) ovr =
                Handle(StepVisual_OverRidingStyledItem)::DownCast(model->Value(cur));
            if (ovr.IsNull()) break;  // a plain STYLED_ITEM ends the chain
            if (depth[static_cast<size_t>(cur)] >= 0) {
                base = depth[static_cast<size_t>(cur)];
                break;
            }
            if (depth[static_cast<size_t>(cur)] == -2) {
                errClass = "java/lang/IllegalArgumentException";
                errMsg = "limit: cyclic over-riding styled item chain";
                return false;
            }
            depth[static_cast<size_t>(cur)] = -2;
            path.push_back(cur);
            if (static_cast<int>(path.size()) > kMaxOverrideDepth) {
                errClass = "java/lang/IllegalArgumentException";
                errMsg = "limit: over-riding styled item chain deeper than " + std::to_string(kMaxOverrideDepth);
                return false;
            }
            Handle(StepVisual_StyledItem) next = ovr->OverRiddenStyle();
            const int nextId = next.IsNull() ? 0 : model->Number(next);
            if (nextId <= 0) break;
            cur = nextId;
        }
        for (auto it = path.rbegin(); it != path.rend(); ++it) depth[static_cast<size_t>(*it)] = ++base;
        if (base > kMaxOverrideDepth) {
            errClass = "java/lang/IllegalArgumentException";
            errMsg = "limit: over-riding styled item chain deeper than " + std::to_string(kMaxOverrideDepth);
            return false;
        }
    }
    return true;
}

/**
 * MAPPED_ITEM graph BEFORE Transfer() (ADR-0038): an edge runs from a representation to the representation that one
 * of its MAPPED_ITEMs maps (through the REPRESENTATION_MAP); a repeated item is a repeated edge. Post-order DFS, O(V+E):
 * a cycle, a height above maxDepth or more than maxExpansions mapped-item expansions (path multiplicity, saturated)
 * fail with `limit:` (KSTEP-I-010).
 */
bool checkMappedItems(
    const Handle(Interface_InterfaceModel)& model, int maxDepth, long long maxExpansions, std::string& errClass,
    std::string& errMsg) {
    const int n = model->NbEntities();
    std::vector<std::vector<int>> children(static_cast<size_t>(n) + 1);
    bool any = false;
    for (int i = 1; i <= n; ++i) {
        Handle(StepRepr_Representation) rep = Handle(StepRepr_Representation)::DownCast(model->Value(i));
        if (rep.IsNull() || rep->Items().IsNull()) continue;
        const Handle(StepRepr_HArray1OfRepresentationItem)& items = rep->Items();
        for (int j = items->Lower(); j <= items->Upper(); ++j) {
            Handle(StepRepr_MappedItem) mi = Handle(StepRepr_MappedItem)::DownCast(items->Value(j));
            if (mi.IsNull() || mi->MappingSource().IsNull()) continue;
            Handle(StepRepr_Representation) mapped = mi->MappingSource()->MappedRepresentation();
            const int b = mapped.IsNull() ? 0 : model->Number(mapped);
            if (b <= 0) continue;
            children[static_cast<size_t>(i)].push_back(b);
            any = true;
        }
    }
    if (!any) return true;
    std::vector<char> color(static_cast<size_t>(n) + 1, 0);  // 0 white, 1 grey, 2 black
    std::vector<int> height(static_cast<size_t>(n) + 1, 0);
    std::vector<long long> expansions(static_cast<size_t>(n) + 1, 0);
    std::vector<char> hasParent(static_cast<size_t>(n) + 1, 0);
    for (int v = 1; v <= n; ++v) {
        for (int c : children[static_cast<size_t>(v)]) hasParent[static_cast<size_t>(c)] = 1;
    }
    std::vector<std::pair<int, size_t>> stack;
    for (int root = 1; root <= n; ++root) {
        if (color[static_cast<size_t>(root)] != 0 || children[static_cast<size_t>(root)].empty()) continue;
        stack.emplace_back(root, 0);
        color[static_cast<size_t>(root)] = 1;
        while (!stack.empty()) {
            auto& top = stack.back();
            const int v = top.first;
            const auto& ch = children[static_cast<size_t>(v)];
            if (top.second < ch.size()) {
                const int c = ch[top.second++];
                if (color[static_cast<size_t>(c)] == 1) {
                    errClass = "java/lang/IllegalArgumentException";
                    errMsg = "limit: cyclic mapped item (a representation maps itself)";
                    return false;
                }
                if (color[static_cast<size_t>(c)] == 0) {
                    color[static_cast<size_t>(c)] = 1;
                    stack.emplace_back(c, 0);
                }
            } else {
                int h = 0;
                long long below = 0;
                for (int c : ch) {
                    h = std::max(h, height[static_cast<size_t>(c)] + 1);
                    below = std::min(below + 1 + expansions[static_cast<size_t>(c)], maxExpansions + 1);
                }
                if (h > maxDepth) {
                    errClass = "java/lang/IllegalArgumentException";
                    errMsg = "limit: mapped item depth " + std::to_string(h) + " exceeds " + std::to_string(maxDepth);
                    return false;
                }
                height[static_cast<size_t>(v)] = h;
                expansions[static_cast<size_t>(v)] = below;
                color[static_cast<size_t>(v)] = 2;
                stack.pop_back();
            }
        }
    }
    long long total = 0;
    for (int v = 1; v <= n; ++v) {
        if (hasParent[static_cast<size_t>(v)] || children[static_cast<size_t>(v)].empty()) continue;
        total = std::min(total + expansions[static_cast<size_t>(v)], maxExpansions + 1);
    }
    if (total > maxExpansions) {
        errClass = "java/lang/IllegalArgumentException";
        errMsg = "limit: more than " + std::to_string(maxExpansions) + " mapped item expansions";
        return false;
    }
    return true;
}

/**
 * Sum of the face-list lengths of all CONNECTED_FACE_SETs (CLOSED_SHELL, OPEN_SHELL) BEFORE Transfer() (ADR-0038): a
 * shell may repeat one face reference cheaply, and OCCT's shell transfer grows faster than linearly in the list length
 * (measured: 300k references 26 s). The sum is capped at kMaxShellFaceReferences; above it the read fails with `limit:`.
 */
bool checkShellFaceReferences(const Handle(Interface_InterfaceModel)& model, std::string& errClass, std::string& errMsg) {
    const long long maxFaces = kMaxShellFaceReferences;
    const int n = model->NbEntities();
    long long total = 0;
    for (int i = 1; i <= n; ++i) {
        Handle(StepShape_ConnectedFaceSet) cfs = Handle(StepShape_ConnectedFaceSet)::DownCast(model->Value(i));
        if (cfs.IsNull()) continue;
        total += cfs->NbCfsFaces();
        if (total > maxFaces) {
            errClass = "java/lang/IllegalArgumentException";
            errMsg = "limit: shell face references exceed " + std::to_string(maxFaces);
            return false;
        }
    }
    return true;
}

int internLayerName(ImportSession& out, const std::u16string& name) {
    for (size_t i = 0; i < out.layerNames.size(); ++i) {
        if (out.layerNames[i] == name) return static_cast<int>(i);
    }
    if (static_cast<int>(out.layerNames.size()) >= kMaxLayerNames) return -1;
    out.layerNames.push_back(name);
    return static_cast<int>(out.layerNames.size()) - 1;
}

bool labelColor(
    const Handle(XCAFDoc_ColorTool)& colorTool, const TDF_Label& label, bool& curveOnly, double& r, double& g,
    double& b, double& a) {
    // The RGBA overload reads the transparency too (SURFACE_STYLE_TRANSPARENT, ADR-0042); the Quantity_Color overload
    // used before silently dropped it.
    Quantity_ColorRGBA c;
    curveOnly = false;
    if (colorTool->GetColor(label, XCAFDoc_ColorSurf, c) || colorTool->GetColor(label, XCAFDoc_ColorGen, c)) {
        // Quantity_Color stores LINEAR RGB since OCCT 7.5; the file value (COLOUR_RGB) is sRGB (ADR-0038).
        c.GetRGB().Values(r, g, b, Quantity_TOC_sRGB);
        a = static_cast<double>(c.Alpha());
        return true;
    }
    Quantity_Color curve;
    curveOnly = colorTool->GetColor(label, XCAFDoc_ColorCurv, curve);
    return false;
}

/** The ColorCurv colour of a label (sRGB); false if it has none. Opaque by construction (CURVE_STYLE). */
bool labelCurveColor(const Handle(XCAFDoc_ColorTool)& colorTool, const TDF_Label& label, double& r, double& g, double& b) {
    Quantity_Color c;
    if (!colorTool->GetColor(label, XCAFDoc_ColorCurv, c)) return false;
    c.Values(r, g, b, Quantity_TOC_sRGB);
    return true;
}

void recordStyle(
    ImportSession& out, const Handle(XCAFDoc_ColorTool)& colorTool, const Handle(XCAFDoc_LayerTool)& layerTool,
    const TDF_Label& label, int node, int target, int sub, int maxName) {
    double r = 0, g = 0, b = 0, a = 1;
    bool curveOnly = false;
    if (labelColor(colorTool, label, curveOnly, r, g, b, a)) {
        if (static_cast<int>(out.colors.size()) >= kMaxStyleRecords) {
            out.styleTruncated++;
        } else {
            out.colors.push_back(ImportColor{node, target, sub, r, g, b, a});
        }
    } else if (curveOnly) {
        out.styleUnattached++;
    }
    Handle(TColStd_HSequenceOfExtendedString) layers;
    if (!layerTool->GetLayers(label, layers) || layers.IsNull()) return;
    int taken = 0;
    for (int i = 1; i <= layers->Length(); ++i) {
        if (taken >= kMaxLayersPerTarget || static_cast<int>(out.layerRefs.size()) >= kMaxStyleRecords) {
            out.styleTruncated++;
            break;
        }
        const std::u16string name = sanitizeExtString(layers->Value(i), maxName);
        if (name.empty()) continue;
        const int idx = internLayerName(out, name);
        if (idx < 0) {
            out.styleTruncated++;
            continue;
        }
        out.layerRefs.push_back(ImportLayerRef{node, target, sub, idx});
        ++taken;
    }
}

/** Colours and layers of one PART: the part label itself plus its FACE / SOLID / SHELL sub-shape labels. */
void collectPartStyles(
    ImportSession& out, const Handle(XCAFDoc_ColorTool)& colorTool, const Handle(XCAFDoc_LayerTool)& layerTool,
    const TDF_Label& label, int node, const TopoDS_Shape& shape, int maxName) {
    recordStyle(out, colorTool, layerTool, label, node, kStyleTargetPart, 0, maxName);
    TDF_LabelSequence subs;
    XCAFDoc_ShapeTool::GetSubShapes(label, subs);
    if (subs.Length() == 0) return;
    TopTools_IndexedMapOfShape faces, solids, edges;
    TopExp::MapShapes(shape, TopAbs_FACE, faces);
    TopExp::MapShapes(shape, TopAbs_SOLID, solids);
    TopExp::MapShapes(shape, TopAbs_EDGE, edges);
    TopTools_IndexedDataMapOfShapeListOfShape shellToSolids;
    TopExp::MapShapesAndAncestors(shape, TopAbs_SHELL, TopAbs_SOLID, shellToSolids);
    for (int k = 1; k <= subs.Length(); ++k) {
        const TDF_Label sub = subs.Value(k);
        const TopoDS_Shape ss = XCAFDoc_ShapeTool::GetShape(sub);
        if (ss.IsNull()) continue;
        int target = -1;
        int index = 0;
        if (ss.ShapeType() == TopAbs_FACE) {
            index = faces.FindIndex(ss);
            target = kStyleTargetFace;
        } else if (ss.ShapeType() == TopAbs_SOLID) {
            index = solids.FindIndex(ss);
            target = kStyleTargetSolid;
        } else if (ss.ShapeType() == TopAbs_EDGE) {
            // ADR-0042: a ColorCurv on an edge is reported as an edge colour; an edge with anything else
            // (a surface colour, a layer) stays unattached, as before.
            const int edgeIdx = edges.FindIndex(ss);
            double r = 0, g = 0, b = 0;
            Handle(TColStd_HSequenceOfExtendedString) edgeLayers;
            const bool hasLayers = layerTool->GetLayers(sub, edgeLayers) && !edgeLayers.IsNull() && edgeLayers->Length() > 0;
            double sr, sg, sb, sa;
            bool sCurve;
            const bool hasSurface = labelColor(colorTool, sub, sCurve, sr, sg, sb, sa);
            if (edgeIdx > 0 && !hasSurface && !hasLayers && labelCurveColor(colorTool, sub, r, g, b)) {
                if (static_cast<int>(out.colors.size()) >= kMaxStyleRecords) {
                    out.styleTruncated++;
                } else {
                    out.colors.push_back(ImportColor{node, kStyleTargetEdge, edgeIdx - 1, r, g, b, 1.0});
                }
            } else if (hasSurface || hasLayers || labelCurveColor(colorTool, sub, r, g, b)) {
                out.styleUnattached++;
            }
            continue;
        } else if (ss.ShapeType() == TopAbs_SHELL) {
            const int shellIdx = shellToSolids.FindIndex(ss);
            if (shellIdx > 0 && shellToSolids.FindFromIndex(shellIdx).Extent() == 1) {
                index = solids.FindIndex(shellToSolids.FindFromIndex(shellIdx).First());
                target = kStyleTargetSolid;
            }
        }
        if (target < 0 || index <= 0) {
            // edge / vertex style, or a sub-shape that is not in this part's maps (e.g. other Location): never guess
            double r, g, b, a;
            bool curveOnly;
            Handle(TColStd_HSequenceOfExtendedString) layers;
            if (labelColor(colorTool, sub, curveOnly, r, g, b, a) || curveOnly ||
                (layerTool->GetLayers(sub, layers) && !layers.IsNull() && layers->Length() > 0)) {
                out.styleUnattached++;
            }
            continue;
        }
        recordStyle(out, colorTool, layerTool, sub, node, target, index - 1, maxName);
    }
}

/**
 * Instance style of one assembly COMPONENT (ADR-0044): its surface colour is recorded with target kStyleTargetInstance
 * (node = the component node, sub = 0). What is still not read is counted in styleInstanceIgnored, once per component: a
 * layer on the component, or a colour that exists only as a curve colour.
 */
void collectInstanceStyle(
    ImportSession& out, const Handle(XCAFDoc_ColorTool)& colorTool, const Handle(XCAFDoc_LayerTool)& layerTool,
    const TDF_Label& label, int node) {
    double r = 0, g = 0, b = 0, a = 1;
    bool curveOnly = false;
    if (labelColor(colorTool, label, curveOnly, r, g, b, a)) {
        if (static_cast<int>(out.colors.size()) >= kMaxStyleRecords) {
            out.styleTruncated++;
        } else {
            out.colors.push_back(ImportColor{node, kStyleTargetInstance, 0, r, g, b, a});
        }
    }
    Handle(TColStd_HSequenceOfExtendedString) layers;
    const bool hasLayer = layerTool->GetLayers(label, layers) && !layers.IsNull() && layers->Length() > 0;
    if (curveOnly || hasLayer) out.styleInstanceIgnored++;
}

/**
 * Reads `bytes` through STEPCAFControl_Reader into `out`. MUST be called with g_mutex held
 * (Interface_Static and XCAFApp_Application are process-global). On failure returns false and sets
 * errClass/errMsg; the caller throws AFTER releasing g_mutex. Never throws a C++ exception except
 * what the caller's catch cascade handles.
 */
bool readXcafLocked(
    const std::string& bytes, const int limits[kImportLimitCount], ImportSession& out, std::string& errClass,
    std::string& errMsg) {
    const int maxEntities = limits[0];
    const int maxNodes = limits[1];
    const int maxComponents = limits[2];
    const int maxParts = limits[3];
    const int maxFaces = limits[4];
    const int maxName = limits[5];

    PrinterSilencer silencer;
    std::istringstream stream(bytes);
    STEPCAFControl_Reader reader;
    reader.SetNameMode(true);
    reader.SetColorMode(true);
    reader.SetLayerMode(true);
    reader.SetPropsMode(false);
    reader.SetGDTMode(false);
    reader.SetMatMode(false);
    reader.SetViewMode(false);
    reader.SetSHUOMode(false);
    reader.SetMetaMode(false);
    reader.SetProductMetaMode(false);

    IFSelect_ReturnStatus status = reader.ReadStream("kstep-import.stp", stream);
    if (status != IFSelect_RetDone) {
        errClass = "java/lang/IllegalArgumentException";
        errMsg = "not a readable STEP file: status " + std::to_string(static_cast<int>(status));
        return false;
    }

    Handle(Interface_InterfaceModel) model = reader.ChangeReader().Model();
    if (model.IsNull()) {
        errClass = "java/lang/IllegalArgumentException";
        errMsg = "not a readable STEP file: no model";
        return false;
    }
    const int entityCount = model->NbEntities();
    out.entityCount = entityCount;
    if (entityCount > maxEntities) {
        errClass = "java/lang/IllegalArgumentException";
        errMsg = "limit: entity count " + std::to_string(entityCount) + " exceeds " + std::to_string(maxEntities);
        return false;
    }
    for (int i = 1; i <= entityCount; ++i) {
        // An entity type OCCT has no class for is stored as a StepData_UndefinedEntity (measured:
        // Interface_InterfaceModel::IsUnknownEntity does NOT flag it, so the type is tested directly).
        Handle(StepData_UndefinedEntity) undef = Handle(StepData_UndefinedEntity)::DownCast(model->Value(i));
        if (undef.IsNull() && !model->IsUnknownEntity(i)) continue;
        out.unknownEntityCount++;
        if (static_cast<int>(out.unknownTypes.size()) >= kMaxReportedUnknownTypes) continue;
        if (undef.IsNull()) continue;
        std::string type = sanitizeTypeName(undef->StepType());
        if (type.empty()) continue;
        bool known = false;
        for (const auto& t : out.unknownTypes) {
            if (t == type) {
                known = true;
                break;
            }
        }
        if (!known) out.unknownTypes.push_back(type);
    }

    // Extern-file references (ADR-0030): STEPConstruct_ExternRefs opens files named by document
    // entities during Transfer(), bypassing every limit here. The check is typed, not textual, so it
    // is independent of the AP203/AP214 long/short entity names. StepBasic_DocumentFile is a subtype
    // of StepBasic_Document. It MUST run before Transfer().
    for (int i = 1; i <= entityCount; ++i) {
        Handle(Standard_Transient) ent = model->Value(i);
        if (ent.IsNull()) continue;
        if (ent->IsKind(STANDARD_TYPE(StepBasic_Document)) ||
            ent->IsKind(STANDARD_TYPE(StepAP214_AppliedDocumentReference)) ||
            ent->IsKind(STANDARD_TYPE(StepBasic_ProductDefinitionWithAssociatedDocuments))) {
            errClass = "java/lang/IllegalArgumentException";
            errMsg = "external-reference: the file references external documents; external references are not followed";
            return false;
        }
    }

    // Welle R (ADR-0038): typed checks BEFORE Transfer(), after the external-reference check.
    if (!checkStructureDepth(model, kMaxAssemblyDepth, kMaxExpandedOccurrences, errClass, errMsg)) return false;
    if (!checkStyleRecordCounts(model, errClass, errMsg)) return false;
    if (!checkOverrideChains(model, errClass, errMsg)) return false;
    if (!checkMappedItems(model, kMaxAssemblyDepth, kMaxMappedItemExpansions, errClass, errMsg)) return false;
    if (!checkShellFaceReferences(model, errClass, errMsg)) return false;
    if (!inspectLengthUnits(reader, model, out, errClass, errMsg)) return false;

    XcafDocumentGuard guard;
    guard.app = XCAFApp_Application::GetApplication();
    guard.app->NewDocument("MDTV-XCAF", guard.doc);
    XCAFDoc_DocumentTool::SetLengthUnit(guard.doc, 1.0, UnitsMethods_LengthUnit_Millimeter);
    if (!reader.Transfer(guard.doc)) {
        errClass = "java/lang/IllegalStateException";
        errMsg = "STEP transfer into the XCAF document failed";
        return false;
    }

    Handle(XCAFDoc_ShapeTool) shapeTool = XCAFDoc_DocumentTool::ShapeTool(guard.doc->Main());
    TDF_LabelSequence frees;
    shapeTool->GetFreeShapes(frees);
    out.freeRootCount = frees.Length();
    Handle(XCAFDoc_ColorTool) colorTool = XCAFDoc_DocumentTool::ColorTool(guard.doc->Main());
    Handle(XCAFDoc_LayerTool) layerTool = XCAFDoc_DocumentTool::LayerTool(guard.doc->Main());

    // Iterative BFS; each label is visited exactly once (keyed by its entry string), so cycles in
    // the traversal are impossible. `queue` holds node indices of ASSEMBLY/PART nodes still to expand.
    std::unordered_map<std::string, int> indexByEntry;
    std::vector<TDF_Label> nodeLabels;
    long long totalFaces = 0;
    int componentCount = 0;
    int partCount = 0;

    auto fail = [&](const std::string& what, int value, int limit) {
        errClass = "java/lang/IllegalArgumentException";
        errMsg = "limit: " + what + " " + std::to_string(value) + " exceeds " + std::to_string(limit);
        return false;
    };

    // Returns node index for an item label (assembly or part), creating it if new; -1 on limit
    // violation (errMsg set via fail by caller through `limitHit`).
    bool limitHit = false;
    auto internItem = [&](const TDF_Label& label, int freeRoot) -> int {
        std::string key = labelEntry(label);
        auto it = indexByEntry.find(key);
        if (it != indexByEntry.end()) {
            if (freeRoot) out.nodes[static_cast<size_t>(it->second)].freeRoot = 1;
            return it->second;
        }
        if (static_cast<int>(out.nodes.size()) >= maxNodes) {
            limitHit = true;
            fail("node count", static_cast<int>(out.nodes.size()) + 1, maxNodes);
            return -1;
        }
        ImportNode node;
        node.freeRoot = freeRoot;
        node.name = labelName(label, maxName);
        if (XCAFDoc_ShapeTool::IsAssembly(label)) {
            node.kind = kImportKindAssembly;
        } else {
            node.kind = kImportKindPart;
            if (partCount >= maxParts) {
                limitHit = true;
                fail("part count", partCount + 1, maxParts);
                return -1;
            }
            ++partCount;
            TopoDS_Shape shape = XCAFDoc_ShapeTool::GetShape(label);
            // A representation without any B-Rep transfers as an EMPTY compound; that is "no geometry"
            // (structure-only, KSTEP-I-011), not a part with zero volume (ADR-0038).
            if (!shape.IsNull() && shape.ShapeType() == TopAbs_COMPOUND && !TopoDS_Iterator(shape).More()) {
                shape = TopoDS_Shape();
            }
            if (!shape.IsNull()) {
                totalFaces += countFaces(shape);
                if (totalFaces > maxFaces) {
                    limitHit = true;
                    fail("face count", static_cast<int>(totalFaces), maxFaces);
                    return -1;
                }
                node.shapeSlot = static_cast<int>(out.partShapes.size());
                out.partShapes.push_back(shape);
            }
        }
        int index = static_cast<int>(out.nodes.size());
        out.nodes.push_back(node);
        nodeLabels.push_back(label);
        indexByEntry[key] = index;
        return index;
    };

    std::vector<int> queue;
    size_t head = 0;
    for (int i = 1; i <= frees.Length(); ++i) {
        int idx = internItem(frees.Value(i), 1);
        if (limitHit) return false;
        if (idx >= 0) queue.push_back(idx);
    }
    // A free label is never revisited through the queue twice: guard with `expanded`.
    std::vector<char> expanded;
    while (head < queue.size()) {
        int current = queue[head++];
        if (static_cast<size_t>(current) >= expanded.size()) expanded.resize(static_cast<size_t>(current) + 1, 0);
        if (expanded[static_cast<size_t>(current)]) continue;
        expanded[static_cast<size_t>(current)] = 1;
        if (out.nodes[static_cast<size_t>(current)].kind != kImportKindAssembly) continue;
        TDF_Label asmLabel = nodeLabels[static_cast<size_t>(current)];
        TDF_LabelSequence comps;
        XCAFDoc_ShapeTool::GetComponents(asmLabel, comps, Standard_False);
        for (int c = 1; c <= comps.Length(); ++c) {
            TDF_Label compLabel = comps.Value(c);
            if (componentCount >= maxComponents) return fail("component count", componentCount + 1, maxComponents);
            ++componentCount;
            if (static_cast<int>(out.nodes.size()) >= maxNodes) {
                return fail("node count", static_cast<int>(out.nodes.size()) + 1, maxNodes);
            }
            TDF_Label referred = compLabel;
            if (XCAFDoc_ShapeTool::IsReference(compLabel)) {
                XCAFDoc_ShapeTool::GetReferredShape(compLabel, referred);
            }
            int refIndex = internItem(referred, 0);
            if (limitHit) return false;
            ImportNode comp;
            comp.kind = kImportKindComponent;
            comp.parent = current;
            comp.referred = refIndex;
            comp.name = labelName(compLabel, maxName);
            TopLoc_Location loc = XCAFDoc_ShapeTool::GetLocation(compLabel);
            gp_Trsf t = loc.Transformation();
            for (int r = 1; r <= 3; ++r) {
                for (int col = 1; col <= 4; ++col) comp.m[(r - 1) * 4 + (col - 1)] = t.Value(r, col);
            }
            comp.rigid = (std::abs(t.ScaleFactor() - 1.0) <= 1e-9 && !t.IsNegative()) ? 1 : 0;
            int compIndex = static_cast<int>(out.nodes.size());
            out.nodes.push_back(comp);
            nodeLabels.push_back(compLabel);
            collectInstanceStyle(out, colorTool, layerTool, compLabel, compIndex);
            if (refIndex >= 0) queue.push_back(refIndex);
        }
    }
    // Colours and layers must be copied out NOW: the XCAF document is closed when this function returns.
    for (size_t i = 0; i < out.nodes.size(); ++i) {
        const ImportNode& node = out.nodes[i];
        if (node.kind != kImportKindPart || node.shapeSlot < 0) continue;
        collectPartStyles(
            out, colorTool, layerTool, nodeLabels[i], static_cast<int>(i),
            out.partShapes[static_cast<size_t>(node.shapeSlot)], maxName);
    }
    return true;
}


}  // extern "C++"
}  // namespace

JNIEXPORT jstring JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeOcctVersion(JNIEnv* env, jobject /*self*/) {
    try {
        return env->NewStringUTF(OCC_VERSION_COMPLETE);
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/RuntimeException", std::string("OCCT error: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/RuntimeException", std::string("Native error: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/RuntimeException", "Unknown native error in nativeOcctVersion");
    }
    return nullptr;
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeMakeBox(
    JNIEnv* env, jobject /*self*/, jdouble dx, jdouble dy, jdouble dz) {
    try {
        BRepPrimAPI_MakeBox maker(dx, dy, dz);
        maker.Build();
        if (!maker.IsDone()) {
            throwJava(env, "java/lang/IllegalStateException", "BRepPrimAPI_MakeBox did not complete");
            return 0;
        }
        // BRepBuilderAPI_MakeShape::Shape() (which BRepPrimAPI_MakeBox::Shape() overrides) returns
        // `const TopoDS_Shape&`, an lvalue reference -- it does NOT bind to registerShape's
        // `TopoDS_Shape&&` parameter directly (standard C++ overload-resolution rules say this
        // would fail to compile with "cannot bind rvalue reference ... to lvalue of type 'const
        // TopoDS_Shape'" against Ubuntu's OCCT 7.9.2 headers). NOTE: this file has now been
        // compiled against those headers (see the 2026-09-02 update in
        // docs/adr/ADR-0005-occt-jni-bridge.adoc's "Environment note"), but only with the
        // explicit copy below present -- the claim above about what happens *without* it has
        // still never actually been tried, and remains an assumption. The explicit
        // `TopoDS_Shape(...)` below makes one cheap
        // copy (a TopoDS_Shape is a small handle+location wrapper, not the underlying geometry)
        // to produce the rvalue registerShape expects to move from.
        return registerShape(TopoDS_Shape(maker.Shape()));
    } catch (const Standard_Failure& e) {
        throwJava(
            env, "java/lang/IllegalStateException", std::string("OCCT error building box: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error building box: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error building box");
    }
    return 0;
}

JNIEXPORT jintArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeShapeCounts(JNIEnv* env, jobject /*self*/, jlong handle) {
    try {
        bool found = false;
        jint counts[5] = {0, 0, 0, 0, 0};
        {
            // Lookup AND every OCCT call that dereferences `shape` happen inside this one
            // critical section -- see the use-after-free note on g_mutex's declaration above.
            std::lock_guard<std::mutex> lock(g_mutex);
            TopoDS_Shape* shape = findShapeLocked(handle);
            if (shape != nullptr) {
                found = true;
                TopTools_IndexedMapOfShape solids;
                TopTools_IndexedMapOfShape shells;
                TopTools_IndexedMapOfShape faces;
                TopTools_IndexedMapOfShape edges;
                TopTools_IndexedMapOfShape vertices;
                // TopExp::MapShapes (an *indexed map*), never TopExp_Explorer: a naive explorer
                // walk visits each shared sub-shape once per parent that references it (e.g. a
                // box edge is shared by two adjacent faces, so an explorer walk over
                // faces-then-edges would count it twice -- 24 edges instead of 12, 24 vertices
                // instead of 8). MapShapes de-duplicates by shape identity first, so Extent()
                // below is a genuinely unique count. See docs/adr/ADR-0005-occt-jni-bridge.adoc,
                // "Stolperfallen".
                TopExp::MapShapes(*shape, TopAbs_SOLID, solids);
                TopExp::MapShapes(*shape, TopAbs_SHELL, shells);
                TopExp::MapShapes(*shape, TopAbs_FACE, faces);
                TopExp::MapShapes(*shape, TopAbs_EDGE, edges);
                TopExp::MapShapes(*shape, TopAbs_VERTEX, vertices);

                counts[0] = static_cast<jint>(solids.Extent());
                counts[1] = static_cast<jint>(shells.Extent());
                counts[2] = static_cast<jint>(faces.Extent());
                counts[3] = static_cast<jint>(edges.Extent());
                counts[4] = static_cast<jint>(vertices.Extent());
            }
        }
        if (!found) {
            throwUnknownHandle(env, handle);
            return nullptr;
        }
        jintArray result = env->NewIntArray(5);
        if (result == nullptr) {
            return nullptr;  // OutOfMemoryError already pending, thrown by the JVM itself
        }
        env->SetIntArrayRegion(result, 0, 5, counts);
        return result;
    } catch (const Standard_Failure& e) {
        throwJava(
            env,
            "java/lang/IllegalStateException",
            std::string("OCCT error counting topology: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(
            env, "java/lang/IllegalStateException", std::string("Native error counting topology: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error counting topology");
    }
    return nullptr;
}

JNIEXPORT jdouble JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeShapeVolume(JNIEnv* env, jobject /*self*/, jlong handle) {
    try {
        bool found = false;
        double volume = 0.0;
        {
            // Lookup AND the VolumeProperties() call that dereferences `shape` happen inside this
            // one critical section -- see the use-after-free note on g_mutex's declaration above.
            std::lock_guard<std::mutex> lock(g_mutex);
            TopoDS_Shape* shape = findShapeLocked(handle);
            if (shape != nullptr) {
                found = true;
                GProp_GProps props;
                BRepGProp::VolumeProperties(*shape, props);
                volume = props.Mass();
            }
        }
        if (!found) {
            throwUnknownHandle(env, handle);
            return 0.0;
        }
        return volume;
    } catch (const Standard_Failure& e) {
        throwJava(
            env,
            "java/lang/IllegalStateException",
            std::string("OCCT error computing volume: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error computing volume: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error computing volume");
    }
    return 0.0;
}

/**
 * Mass properties for the agent self-check (ADR-0188). Returns exactly 9 doubles:
 * [0] volume, [1] surface area, [2..4] centroid x/y/z, [3 NaN when none], [5] centroid kind
 * (0 none, 1 volume, 2 surface), [6] valid (BRepCheck_Analyzer) 1/0, [7] solid count, [8] reserved.
 * Lookup and every dereference of the shape happen inside one g_mutex critical section.
 */
JNIEXPORT jdoubleArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeShapeMeasure(JNIEnv* env, jobject /*self*/, jlong handle) {
    try {
        bool found = false;
        double out[9] = {0.0, 0.0, std::numeric_limits<double>::quiet_NaN(),
                         std::numeric_limits<double>::quiet_NaN(),
                         std::numeric_limits<double>::quiet_NaN(), 0.0, 0.0, 0.0, 0.0};
        {
            std::lock_guard<std::mutex> lock(g_mutex);
            TopoDS_Shape* shape = findShapeLocked(handle);
            if (shape != nullptr) {
                found = true;
                GProp_GProps vprops;
                BRepGProp::VolumeProperties(*shape, vprops);
                GProp_GProps sprops;
                BRepGProp::SurfaceProperties(*shape, sprops);
                const double volume = vprops.Mass();
                const double area = sprops.Mass();
                out[0] = volume;
                out[1] = area;
                if (std::fabs(volume) > 1e-12) {
                    const gp_Pnt c = vprops.CentreOfMass();
                    out[2] = c.X();
                    out[3] = c.Y();
                    out[4] = c.Z();
                    out[5] = 1.0;
                } else if (area > 1e-12) {
                    const gp_Pnt c = sprops.CentreOfMass();
                    out[2] = c.X();
                    out[3] = c.Y();
                    out[4] = c.Z();
                    out[5] = 2.0;
                }
                BRepCheck_Analyzer analyzer(*shape);
                out[6] = analyzer.IsValid() ? 1.0 : 0.0;
                out[7] = static_cast<double>(countSolids(*shape));
            }
        }
        if (!found) {
            throwUnknownHandle(env, handle);
            return nullptr;
        }
        jdoubleArray result = env->NewDoubleArray(9);
        if (result == nullptr) {
            return nullptr;
        }
        env->SetDoubleArrayRegion(result, 0, 9, out);
        return result;
    } catch (const Standard_Failure& e) {
        throwJava(
            env,
            "java/lang/IllegalStateException",
            std::string("OCCT error measuring shape: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error measuring shape: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error measuring shape");
    }
    return nullptr;
}

namespace {
// C++ types in the signatures, so no C linkage.
extern "C++" {
/** Throws OutOfMemoryError without allocating anything on the C++ side. */
void throwJavaOutOfMemory(JNIEnv* env) {
    jclass cls = env->FindClass("java/lang/OutOfMemoryError");
    if (cls != nullptr) {
        env->ThrowNew(cls, "out of native memory");
        env->DeleteLocalRef(cls);
    }
}

/** Copies a Java string into UTF-16; false with a pending Java exception (OutOfMemoryError). */
bool copyJavaString(JNIEnv* env, jstring s, std::u16string& out) {
    const jsize len = env->GetStringLength(s);
    try {
        out.assign(static_cast<size_t>(len), u'\0');
    } catch (const std::bad_alloc&) {
        throwJavaOutOfMemory(env);
        return false;
    }
    if (len > 0) env->GetStringRegion(s, 0, len, reinterpret_cast<jchar*>(&out[0]));
    return !env->ExceptionCheck();
}

/**
 * Java string as real UTF-8 (ADR-0244). JNI's own UTF accessor is not used: it gives "modified UTF-8", which writes a
 * character outside the BMP as two separately encoded surrogate halves. false = a Java exception is pending
 * (IllegalArgumentException for NUL or an unpaired surrogate, OutOfMemoryError). The message never contains the
 * string. Must not be called while holding g_mutex.
 */
bool javaStringToUtf8(JNIEnv* env, jstring s, const char* what, std::string& out) {
    try {
        std::u16string units;
        if (!copyJavaString(env, s, units)) return false;
        out.clear();
        out.reserve(units.size() * 3);
        for (size_t i = 0; i < units.size(); ++i) {
            std::uint32_t c = units[i];
            if (c == 0) {
                throwJava(env, "java/lang/IllegalArgumentException", std::string(what) + " contains a NUL character");
                return false;
            }
            if (c >= 0xD800 && c <= 0xDFFF) {
                const bool paired = c <= 0xDBFF && i + 1 < units.size() && units[i + 1] >= 0xDC00 &&
                                    units[i + 1] <= 0xDFFF;
                if (!paired) {
                    throwJava(
                        env, "java/lang/IllegalArgumentException",
                        std::string(what) + " contains an unpaired surrogate");
                    return false;
                }
                c = 0x10000 + ((c - 0xD800) << 10) + (static_cast<std::uint32_t>(units[++i]) - 0xDC00);
            }
            if (c < 0x80) {
                out.push_back(static_cast<char>(c));
            } else if (c < 0x800) {
                out.push_back(static_cast<char>(0xC0 | (c >> 6)));
                out.push_back(static_cast<char>(0x80 | (c & 0x3F)));
            } else if (c < 0x10000) {
                out.push_back(static_cast<char>(0xE0 | (c >> 12)));
                out.push_back(static_cast<char>(0x80 | ((c >> 6) & 0x3F)));
                out.push_back(static_cast<char>(0x80 | (c & 0x3F)));
            } else {
                out.push_back(static_cast<char>(0xF0 | (c >> 18)));
                out.push_back(static_cast<char>(0x80 | ((c >> 12) & 0x3F)));
                out.push_back(static_cast<char>(0x80 | ((c >> 6) & 0x3F)));
                out.push_back(static_cast<char>(0x80 | (c & 0x3F)));
            }
        }
        return true;
    } catch (const std::bad_alloc&) {
        throwJavaOutOfMemory(env);
        return false;
    }
}
}  // extern "C++"
}  // namespace

JNIEXPORT jint JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeWriteStep(
    JNIEnv* env, jobject /*self*/, jlong handle, jstring absolutePath, jstring schema) {
    // Reading a null jstring through JNI is undefined behavior (SIGSEGV, or a hard abort under
    // -Xcheck:jni) -- Kotlin's compile-time non-null checks on OcctBridge's declared parameter
    // types do NOT run here: `OcctBridge` is a public object precisely so out-of-module callers
    // (including test code) can reach these native methods directly, and a native method has no
    // Kotlin-generated bytecode body to carry an Intrinsics.checkNotNullParameter guard -- see
    // OcctBridge.kt's KDoc and this file's invariant #2 above ("a caller passing bad input cannot
    // crash the JVM"), which handle validation alone does not satisfy for these two parameters.
    if (absolutePath == nullptr || schema == nullptr) {
        throwJava(
            env,
            "java/lang/NullPointerException",
            "nativeWriteStep: absolutePath and schema must not be null");
        return 0;
    }

    std::string path;
    std::string schemaValue;
    if (!javaStringToUtf8(env, absolutePath, "nativeWriteStep: absolutePath", path) ||
        !javaStringToUtf8(env, schema, "nativeWriteStep: schema", schemaValue)) {
        return 0;
    }

    try {
        // write.step.schema is process-global OCCT state (Interface_Static.hxx) -- serialize the
        // whole construct-writer-set-schema-then-write critical section under g_mutex so a
        // concurrent call from another thread can never observe (or silently overwrite) a
        // different schema mid-write.
        //
        // The STEPControl_Writer below is deliberately constructed BEFORE the SetCVal() call, not
        // after: "write.step.schema" is not yet a registered Interface_Static parameter until
        // some STEPControl_Writer has been constructed at least once in this process (its
        // constructor is what pulls in the STEP schema modules that register it) -- based on
        // OCCT 7.9.2's documented Interface_Static registration model: SetCVal
        // ("write.step.schema", ...) returning false, a no-op, when called first, and true once
        // a STEPControl_Writer already exists. Confirmed against a real OCCT 7.9.2 install on
        // 2026-09-02 (see docs/adr/ADR-0005-occt-jni-bridge.adoc's "Environment note"): the
        // AP203 export written by OcctBridgeSmokeTest carries
        // FILE_SCHEMA(('CONFIG_CONTROL_DESIGN')), which is only reachable if SetCVal returned
        // true here (a false return throws IllegalStateException below, before Write() runs).
        // If this ordering were wrong, calling SetCVal before constructing any writer would make
        // every STEP export in this codebase silently keep OCCT's own built-in default schema
        // instead of the caller-requested one. See docs/adr/ADR-0005-occt-jni-bridge.adoc.
        //
        // SetCVal()'s own success/failure, and the handle lookup itself, are captured here and
        // only acted on (via throwJava()/throwUnknownHandle()) AFTER the lock below is released --
        // see throwUnknownHandle()'s comment above on why throwJava() must never run while g_mutex
        // is held.
        //
        // The handle lookup happens INSIDE this same lock_guard scope, and `shape` is dereferenced
        // (Transfer()) only while still holding it -- see the use-after-free note on g_mutex's
        // declaration above. Folding the lookup in here (rather than looking it up once beforehand
        // and reusing the pointer) is what closes the race: a concurrent nativeReleaseShape() for
        // this handle cannot run until this whole critical section -- lookup through Write() --
        // has completed.
        bool found = false;
        bool schemaAccepted = false;
        IFSelect_ReturnStatus transferStatus = IFSelect_RetVoid;
        jint result = 0;
        {
            std::lock_guard<std::mutex> lock(g_mutex);
            TopoDS_Shape* shape = findShapeLocked(handle);
            if (shape != nullptr) {
                found = true;
                STEPControl_Writer writer;
                // OCCT's STEP writer prints "Statistics on Transfer" banners to the process's
                // stdout through the default messenger. For a CLI whose stdout is a machine-read
                // JSON document (or an MCP stdio stream) that is corruption, so the default
                // printers are detached for the duration of the write and restored afterwards
                // (RAII, also on exceptions). Still under g_mutex, so no concurrent bridge call
                // can observe the detached state.
                PrinterSilencer silencer;
                schemaAccepted = Interface_Static::SetCVal("write.step.schema", schemaValue.c_str());
                // A multi-body result (a compound of several solids, ADR-0032) is written as ONE shape
                // representation with one MANIFOLD_SOLID_BREP per body (assembly mode off) -- OCCT's default
                // (mode 2 = auto) would otherwise turn the compound into an assembly with one product per body.
                // The static parameter is process-global, so it is always set explicitly (never left sticky).
                Interface_Static::SetIVal("write.step.assembly", countSolids(*shape) > 1 ? 0 : 2);
                if (schemaAccepted) {
                    transferStatus = writer.Transfer(*shape, STEPControl_AsIs);
                    if (transferStatus != IFSelect_RetDone) {
                        result = static_cast<jint>(transferStatus);
                    } else {
                        IFSelect_ReturnStatus writeStatus = writer.Write(path.c_str());
                        result = static_cast<jint>(writeStatus);
                    }
                }
            }
        }
        if (!found) {
            throwUnknownHandle(env, handle);
            return 0;
        }
        if (!schemaAccepted) {
            // Reachable today (unlike a closed, exhaustively-tested enum's usual "impossible
            // default" branch): see the ordering note above -- this is not merely a guard against
            // a hypothetical future-wave schema addition.
            throwJava(
                env, "java/lang/IllegalStateException", "OCCT rejected STEP schema: " + schemaValue);
            return 0;
        }
        return result;
    } catch (const Standard_Failure& e) {
        throwJava(
            env,
            "java/lang/IllegalStateException",
            std::string("OCCT error writing STEP file: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(
            env, "java/lang/IllegalStateException", std::string("Native error writing STEP file: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error writing STEP file");
    }
    return 0;
}

// ------------------------------------------------------------------------------------------
// Welle S (colours and layers in the STEP export). See docs/adr/ADR-0039-export-colours-and-layers.adoc.
// ------------------------------------------------------------------------------------------
namespace {
constexpr jsize kMaxStyledFaces = 10000;
constexpr jsize kMaxStyledEdges = 10000;
constexpr size_t kMaxStyleLayerNames = 256;
constexpr jsize kMaxLayerNameUnits = 128;

extern "C++" {
/** True if the layer name is acceptable: 1..128 printable ASCII characters without a backslash, not blank. */
bool layerNameValid(const std::u16string& name) {
    if (name.empty() || name.size() > static_cast<size_t>(kMaxLayerNameUnits)) return false;
    bool nonBlank = false;
    for (char16_t c : name) {
        if (c < 0x20 || c > 0x7E || c == u'\\') return false;
        if (c != u' ') nonBlank = true;
    }
    return nonBlank;
}

TCollection_ExtendedString toExtendedString(const std::u16string& s) {
    return TCollection_ExtendedString(reinterpret_cast<const Standard_ExtString>(s.c_str()));
}

bool colourValid(double r, double g, double b) {
    return std::isfinite(r) && std::isfinite(g) && std::isfinite(b) && r >= 0.0 && r <= 1.0 && g >= 0.0 &&
           g <= 1.0 && b >= 0.0 && b <= 1.0;
}

/** colourValid plus a finite opacity in 0..1 (ADR-0042). */
bool colourValid(double r, double g, double b, double a) {
    return colourValid(r, g, b) && std::isfinite(a) && a >= 0.0 && a <= 1.0;
}

/**
 * Sets a surface colour on a label. An opaque colour (a == 1.0) goes through the unchanged Quantity_Color overload, so
 * files without transparency stay byte-identical to the pre-ADR-0042 output (structurally, not by luck); only a < 1
 * uses the RGBA overload, which makes OCCT write SURFACE_STYLE_TRANSPARENT(1 - a).
 */
void setSurfaceColour(
    const Handle(XCAFDoc_ColorTool)& colorTool, const TDF_Label& label, double r, double g, double b, double a) {
    const Quantity_Color colour(r, g, b, Quantity_TOC_sRGB);
    if (a == 1.0) {
        colorTool->SetColor(label, colour, XCAFDoc_ColorSurf);
    } else {
        colorTool->SetColor(label, Quantity_ColorRGBA(colour, static_cast<float>(a)), XCAFDoc_ColorSurf);
    }
}

/**
 * ADR-0164: for each requested face index, the STEP entity number OCCT's writer gave the ADVANCED_FACE of that face
 * (0 = no entity recorded). Must run after Transfer on the same writer, under g_mutex. The caller never trusts
 * a number blindly: Kotlin cross-checks every one geometrically before it writes any PMI.
 */
void collectFaceNumbers(
    const Handle(XSControl_WorkSession)& ws, const Handle(StepData_StepModel)& model,
    const TopTools_IndexedMapOfShape& faceMap, const std::vector<jint>& indices, std::vector<jint>& out) {
    out.clear();
    Handle(Transfer_FinderProcess) fp = ws->TransferWriter()->FinderProcess();
    for (jint idx : indices) {
        TopLoc_Location loc;
        Handle(StepRepr_RepresentationItem) item = STEPConstruct::FindEntity(fp, faceMap.FindKey(static_cast<int>(idx + 1)), loc);
        out.push_back(item.IsNull() || model.IsNull() ? 0 : static_cast<jint>(model->Number(item)));
    }
}

constexpr jsize kMaxPmiFaces = 1024;
}  // extern "C++"
}  // namespace

/**
 * Writes the shape as STEP through STEPCAFControl_Writer with colours and layers attached to the part and to
 * individual faces and edges (ADR-0039, ADR-0042). partColour: null or [r,g,b,a] (sRGB, 0..1, a = opacity);
 * faceColours: 4 doubles per face, NaN in the first component = no colour for that face; faceLayers: one entry per
 * face, null = no layer; edgeColours: 3 doubles per edge (opaque only). Returns the
 * IFSelect_ReturnStatus as nativeWriteStep does. Invalid arguments throw IllegalArgumentException.
 */
static jint writeStyledImpl(
    JNIEnv* env, jlong handle, jstring absolutePath, jstring schema, jdoubleArray partColour,
    jstring partLayer, jintArray faceIndices, jdoubleArray faceColours, jobjectArray faceLayers,
    jintArray edgeIndices, jdoubleArray edgeColours, const std::vector<jint>* pmiFaces,
    std::vector<jint>* pmiOut) {
    if (absolutePath == nullptr || schema == nullptr || faceIndices == nullptr || faceColours == nullptr ||
        faceLayers == nullptr || edgeIndices == nullptr || edgeColours == nullptr) {
        throwJava(env, "java/lang/NullPointerException", "nativeWriteStepStyled: null argument");
        return 0;
    }
    std::string path;
    std::string schemaValue;
    if (!javaStringToUtf8(env, absolutePath, "nativeWriteStepStyled: absolutePath", path) ||
        !javaStringToUtf8(env, schema, "nativeWriteStepStyled: schema", schemaValue)) {
        return 0;
    }

    // Copy and validate every argument BEFORE taking the lock.
    const jsize nFaces = env->GetArrayLength(faceIndices);
    if (nFaces > kMaxStyledFaces || env->GetArrayLength(faceColours) != nFaces * 4 ||
        env->GetArrayLength(faceLayers) != nFaces) {
        throwJava(env, "java/lang/IllegalArgumentException", "nativeWriteStepStyled: inconsistent face style arrays");
        return 0;
    }
    const jsize nEdges = env->GetArrayLength(edgeIndices);
    if (nEdges > kMaxStyledEdges || env->GetArrayLength(edgeColours) != nEdges * 3) {
        throwJava(env, "java/lang/IllegalArgumentException", "nativeWriteStepStyled: inconsistent edge style arrays");
        return 0;
    }
    bool hasPartColour = false;
    double pc[4] = {0, 0, 0, 1};
    if (partColour != nullptr) {
        if (env->GetArrayLength(partColour) != 4) {
            throwJava(env, "java/lang/IllegalArgumentException", "nativeWriteStepStyled: partColour needs 4 values");
            return 0;
        }
        env->GetDoubleArrayRegion(partColour, 0, 4, pc);
        if (!colourValid(pc[0], pc[1], pc[2], pc[3])) {
            throwJava(env, "java/lang/IllegalArgumentException", "nativeWriteStepStyled: invalid part colour");
            return 0;
        }
        hasPartColour = true;
    }
    std::u16string partLayerName;
    bool hasPartLayer = false;
    if (partLayer != nullptr) {
        if (!copyJavaString(env, partLayer, partLayerName)) return 0;
        if (!layerNameValid(partLayerName)) {
            throwJava(env, "java/lang/IllegalArgumentException", "nativeWriteStepStyled: invalid part layer name");
            return 0;
        }
        hasPartLayer = true;
    }
    std::vector<jint> indices(static_cast<size_t>(nFaces));
    std::vector<double> colours(static_cast<size_t>(nFaces) * 4);
    if (nFaces > 0) {
        env->GetIntArrayRegion(faceIndices, 0, nFaces, indices.data());
        env->GetDoubleArrayRegion(faceColours, 0, nFaces * 4, colours.data());
    }
    std::vector<jint> edgeIdx(static_cast<size_t>(nEdges));
    std::vector<double> edgeCol(static_cast<size_t>(nEdges) * 3);
    if (nEdges > 0) {
        env->GetIntArrayRegion(edgeIndices, 0, nEdges, edgeIdx.data());
        env->GetDoubleArrayRegion(edgeColours, 0, nEdges * 3, edgeCol.data());
    }
    {
        std::set<jint> seenEdges;
        for (jsize i = 0; i < nEdges; ++i) {
            const size_t k = static_cast<size_t>(i);
            if (edgeIdx[k] < 0 || !seenEdges.insert(edgeIdx[k]).second) {
                throwJava(
                    env, "java/lang/IllegalArgumentException", "nativeWriteStepStyled: duplicate or negative edge index");
                return 0;
            }
            if (!colourValid(edgeCol[k * 3], edgeCol[k * 3 + 1], edgeCol[k * 3 + 2])) {
                throwJava(env, "java/lang/IllegalArgumentException", "nativeWriteStepStyled: invalid edge colour");
                return 0;
            }
        }
    }
    std::vector<std::u16string> layers(static_cast<size_t>(nFaces));
    std::vector<char> hasLayer(static_cast<size_t>(nFaces), 0);
    std::set<std::u16string> distinct;
    if (hasPartLayer) distinct.insert(partLayerName);
    std::set<jint> seen;
    for (jsize i = 0; i < nFaces; ++i) {
        const size_t k = static_cast<size_t>(i);
        if (!seen.insert(indices[k]).second || indices[k] < 0) {
            throwJava(env, "java/lang/IllegalArgumentException", "nativeWriteStepStyled: duplicate or negative face index");
            return 0;
        }
        const bool hasColour = !std::isnan(colours[k * 4]);
        if (hasColour && !colourValid(colours[k * 4], colours[k * 4 + 1], colours[k * 4 + 2], colours[k * 4 + 3])) {
            throwJava(env, "java/lang/IllegalArgumentException", "nativeWriteStepStyled: invalid face colour");
            return 0;
        }
        if (!hasColour) colours[k * 4] = std::nan("");
        jstring ls = static_cast<jstring>(env->GetObjectArrayElement(faceLayers, i));
        if (env->ExceptionCheck()) return 0;
        if (ls != nullptr) {
            const bool ok = copyJavaString(env, ls, layers[k]);
            env->DeleteLocalRef(ls);
            if (!ok) return 0;
            if (!layerNameValid(layers[k])) {
                throwJava(env, "java/lang/IllegalArgumentException", "nativeWriteStepStyled: invalid face layer name");
                return 0;
            }
            hasLayer[k] = 1;
            distinct.insert(layers[k]);
        }
    }
    if (distinct.size() > kMaxStyleLayerNames) {
        throwJava(env, "java/lang/IllegalArgumentException", "nativeWriteStepStyled: too many distinct layer names");
        return 0;
    }

    try {
        bool found = false;
        bool schemaAccepted = false;
        bool faceOutOfRange = false;
        bool edgeOutOfRange = false;
        jint result = 0;
        {
            std::lock_guard<std::mutex> lock(g_mutex);
            TopoDS_Shape* shape = findShapeLocked(handle);
            if (shape != nullptr) {
                found = true;
                TopTools_IndexedMapOfShape faceMap;
                TopExp::MapShapes(*shape, TopAbs_FACE, faceMap);
                for (jsize i = 0; i < nFaces; ++i) {
                    if (indices[static_cast<size_t>(i)] >= faceMap.Extent()) faceOutOfRange = true;
                }
                if (pmiFaces != nullptr) {
                    for (jint pf : *pmiFaces) {
                        if (pf >= faceMap.Extent()) faceOutOfRange = true;
                    }
                }
                TopTools_IndexedMapOfShape edgeMap;
                TopExp::MapShapes(*shape, TopAbs_EDGE, edgeMap);
                for (jsize i = 0; i < nEdges; ++i) {
                    if (edgeIdx[static_cast<size_t>(i)] >= edgeMap.Extent()) edgeOutOfRange = true;
                }
                if (!faceOutOfRange && !edgeOutOfRange) {
                    // The writer is constructed before SetCVal (see nativeWriteStep for why) and the printers are
                    // detached for the whole call: stdout is a JSON or MCP stream.
                    STEPCAFControl_Writer writer;
                    PrinterSilencer silencer;
                    schemaAccepted = Interface_Static::SetCVal("write.step.schema", schemaValue.c_str());
                    Interface_Static::SetIVal("write.step.assembly", countSolids(*shape) > 1 ? 0 : 2);
                    if (schemaAccepted) {
                        XcafDocumentGuard guard;
                        guard.app = XCAFApp_Application::GetApplication();
                        guard.app->NewDocument("MDTV-XCAF", guard.doc);
                        XCAFDoc_DocumentTool::SetLengthUnit(guard.doc, 1.0, UnitsMethods_LengthUnit_Millimeter);
                        Handle(XCAFDoc_ShapeTool) shapeTool = XCAFDoc_DocumentTool::ShapeTool(guard.doc->Main());
                        Handle(XCAFDoc_ColorTool) colorTool = XCAFDoc_DocumentTool::ColorTool(guard.doc->Main());
                        Handle(XCAFDoc_LayerTool) layerTool = XCAFDoc_DocumentTool::LayerTool(guard.doc->Main());
                        TDF_Label part = shapeTool->AddShape(*shape, Standard_False);
                        if (hasPartColour) {
                            setSurfaceColour(colorTool, part, pc[0], pc[1], pc[2], pc[3]);
                        }
                        if (hasPartLayer) {
                            layerTool->SetLayer(part, toExtendedString(partLayerName), Standard_False);
                        }
                        for (jsize i = 0; i < nFaces; ++i) {
                            const size_t k = static_cast<size_t>(i);
                            const bool hasColour = !std::isnan(colours[k * 4]);
                            if (!hasColour && !hasLayer[k]) continue;
                            TDF_Label sub = shapeTool->AddSubShape(part, faceMap.FindKey(static_cast<int>(indices[k] + 1)));
                            if (sub.IsNull()) {
                                result = static_cast<jint>(IFSelect_RetFail);
                                break;
                            }
                            if (hasColour) {
                                setSurfaceColour(
                                    colorTool, sub, colours[k * 4], colours[k * 4 + 1], colours[k * 4 + 2],
                                    colours[k * 4 + 3]);
                            }
                            if (hasLayer[k]) {
                                layerTool->SetLayer(sub, toExtendedString(layers[k]), Standard_False);
                            }
                        }
                        for (jsize i = 0; i < nEdges && result == 0; ++i) {
                            const size_t k = static_cast<size_t>(i);
                            TDF_Label sub = shapeTool->AddSubShape(part, edgeMap.FindKey(static_cast<int>(edgeIdx[k] + 1)));
                            if (sub.IsNull()) {
                                result = static_cast<jint>(IFSelect_RetFail);
                                break;
                            }
                            colorTool->SetColor(
                                sub, Quantity_Color(edgeCol[k * 3], edgeCol[k * 3 + 1], edgeCol[k * 3 + 2], Quantity_TOC_sRGB),
                                XCAFDoc_ColorCurv);
                        }
                        if (result == 0) {
                            writer.SetColorMode(Standard_True);
                            writer.SetLayerMode(Standard_True);
                            if (!writer.Transfer(guard.doc, STEPControl_AsIs)) {
                                result = static_cast<jint>(IFSelect_RetFail);
                            } else {
                                result = static_cast<jint>(writer.Write(path.c_str()));
                                if (result == static_cast<jint>(IFSelect_RetDone) && pmiFaces != nullptr &&
                                    pmiOut != nullptr && !pmiFaces->empty()) {
                                    collectFaceNumbers(
                                        writer.ChangeWriter().WS(), writer.ChangeWriter().Model(Standard_False),
                                        faceMap, *pmiFaces, *pmiOut);
                                }
                            }
                        }
                    }
                }
            }
        }
        if (!found) {
            throwUnknownHandle(env, handle);
            return 0;
        }
        if (faceOutOfRange) {
            throwJava(env, "java/lang/IllegalArgumentException", "nativeWriteStepStyled: face index out of range");
            return 0;
        }
        if (edgeOutOfRange) {
            throwJava(env, "java/lang/IllegalArgumentException", "nativeWriteStepStyled: edge index out of range");
            return 0;
        }
        if (!schemaAccepted) {
            throwJava(env, "java/lang/IllegalStateException", "OCCT rejected STEP schema: " + schemaValue);
            return 0;
        }
        return result;
    } catch (const Standard_Failure& e) {
        throwJava(
            env,
            "java/lang/IllegalStateException",
            std::string("OCCT error writing styled STEP file: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(
            env, "java/lang/IllegalStateException", std::string("Native error writing styled STEP file: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error writing styled STEP file");
    }
    return 0;
}

JNIEXPORT jint JNICALL Java_dev_kstep_geometry_occt_OcctBridge_nativeWriteStepStyled(
    JNIEnv* env, jobject /*self*/, jlong handle, jstring absolutePath, jstring schema, jdoubleArray partColour,
    jstring partLayer, jintArray faceIndices, jdoubleArray faceColours, jobjectArray faceLayers,
    jintArray edgeIndices, jdoubleArray edgeColours) {
    return writeStyledImpl(
        env, handle, absolutePath, schema, partColour, partLayer, faceIndices, faceColours, faceLayers, edgeIndices,
        edgeColours, nullptr, nullptr);
}

/** Reads and validates a jintArray of face indices (non-negative, distinct, at most kMaxPmiFaces); false = exception thrown. */
static bool readPmiFaceIndices(JNIEnv* env, jintArray arr, const char* who, std::vector<jint>& out) {
    if (arr == nullptr) {
        throwJava(env, "java/lang/NullPointerException", std::string(who) + ": null pmi face array");
        return false;
    }
    const jsize n = env->GetArrayLength(arr);
    if (n > kMaxPmiFaces) {
        throwJava(env, "java/lang/IllegalArgumentException", std::string(who) + ": too many pmi faces");
        return false;
    }
    out.assign(static_cast<size_t>(n), 0);
    if (n > 0) env->GetIntArrayRegion(arr, 0, n, out.data());
    std::set<jint> seen;
    for (jint v : out) {
        if (v < 0 || !seen.insert(v).second) {
            throwJava(env, "java/lang/IllegalArgumentException", std::string(who) + ": duplicate or negative pmi face index");
            return false;
        }
    }
    return true;
}

static jintArray toJavaIntArray(JNIEnv* env, const std::vector<jint>& values) {
    jintArray result = env->NewIntArray(static_cast<jsize>(values.size()));
    if (result == nullptr) return nullptr;
    if (!values.empty()) env->SetIntArrayRegion(result, 0, static_cast<jsize>(values.size()), values.data());
    return result;
}

/**
 * ADR-0164: like nativeWriteStepStyled, plus the STEP entity number of the ADVANCED_FACE of each pmiFaceIndices face.
 * Returns [status, n_0 .. n_k-1] (n = 0 when OCCT recorded no entity for that face).
 */
JNIEXPORT jintArray JNICALL Java_dev_kstep_geometry_occt_OcctBridge_nativeWriteStepStyledFaceNumbers(
    JNIEnv* env, jobject /*self*/, jlong handle, jstring absolutePath, jstring schema, jdoubleArray partColour,
    jstring partLayer, jintArray faceIndices, jdoubleArray faceColours, jobjectArray faceLayers,
    jintArray edgeIndices, jdoubleArray edgeColours, jintArray pmiFaceIndices) {
    std::vector<jint> pmi;
    if (!readPmiFaceIndices(env, pmiFaceIndices, "nativeWriteStepStyledFaceNumbers", pmi)) return nullptr;
    std::vector<jint> numbers;
    const jint status = writeStyledImpl(
        env, handle, absolutePath, schema, partColour, partLayer, faceIndices, faceColours, faceLayers, edgeIndices,
        edgeColours, &pmi, &numbers);
    if (env->ExceptionCheck()) return nullptr;
    numbers.resize(pmi.size(), 0);
    numbers.insert(numbers.begin(), status);
    return toJavaIntArray(env, numbers);
}

/**
 * ADR-0164: like nativeWriteStep (STEPControl_Writer), plus the STEP entity number of the ADVANCED_FACE of each
 * faceIndices face (TopExp::MapShapes(FACE) order). Returns [status, n_0 .. n_k-1]; n = 0 when no entity was recorded.
 */
JNIEXPORT jintArray JNICALL Java_dev_kstep_geometry_occt_OcctBridge_nativeWriteStepFaceNumbers(
    JNIEnv* env, jobject /*self*/, jlong handle, jstring absolutePath, jstring schema, jintArray faceIndices) {
    if (absolutePath == nullptr || schema == nullptr) {
        throwJava(env, "java/lang/NullPointerException", "nativeWriteStepFaceNumbers: absolutePath and schema must not be null");
        return nullptr;
    }
    std::vector<jint> pmi;
    if (!readPmiFaceIndices(env, faceIndices, "nativeWriteStepFaceNumbers", pmi)) return nullptr;
    std::string path;
    std::string schemaValue;
    if (!javaStringToUtf8(env, absolutePath, "nativeWriteStepFaceNumbers: absolutePath", path) ||
        !javaStringToUtf8(env, schema, "nativeWriteStepFaceNumbers: schema", schemaValue)) {
        return nullptr;
    }
    try {
        bool found = false;
        bool schemaAccepted = false;
        bool faceOutOfRange = false;
        jint result = 0;
        std::vector<jint> numbers;
        {
            std::lock_guard<std::mutex> lock(g_mutex);
            TopoDS_Shape* shape = findShapeLocked(handle);
            if (shape != nullptr) {
                found = true;
                TopTools_IndexedMapOfShape faceMap;
                TopExp::MapShapes(*shape, TopAbs_FACE, faceMap);
                for (jint pf : pmi) {
                    if (pf >= faceMap.Extent()) faceOutOfRange = true;
                }
                if (!faceOutOfRange) {
                    STEPControl_Writer writer;
                    PrinterSilencer silencer;
                    schemaAccepted = Interface_Static::SetCVal("write.step.schema", schemaValue.c_str());
                    Interface_Static::SetIVal("write.step.assembly", countSolids(*shape) > 1 ? 0 : 2);
                    if (schemaAccepted) {
                        const IFSelect_ReturnStatus transferStatus = writer.Transfer(*shape, STEPControl_AsIs);
                        if (transferStatus != IFSelect_RetDone) {
                            result = static_cast<jint>(transferStatus);
                        } else {
                            result = static_cast<jint>(writer.Write(path.c_str()));
                            if (result == static_cast<jint>(IFSelect_RetDone)) {
                                collectFaceNumbers(writer.WS(), writer.Model(Standard_False), faceMap, pmi, numbers);
                            }
                        }
                    }
                }
            }
        }
        if (!found) {
            throwUnknownHandle(env, handle);
            return nullptr;
        }
        if (faceOutOfRange) {
            throwJava(env, "java/lang/IllegalArgumentException", "nativeWriteStepFaceNumbers: face index out of range");
            return nullptr;
        }
        if (!schemaAccepted) {
            throwJava(env, "java/lang/IllegalStateException", "OCCT rejected STEP schema: " + schemaValue);
            return nullptr;
        }
        numbers.resize(pmi.size(), 0);
        numbers.insert(numbers.begin(), result);
        return toJavaIntArray(env, numbers);
    } catch (const Standard_Failure& e) {
        throwJava(
            env, "java/lang/IllegalStateException",
            std::string("OCCT error writing STEP file: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error writing STEP file: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error writing STEP file");
    }
    return nullptr;
}

/** Number of XCAF documents currently open in the process (test-only: leak detection). */
JNIEXPORT jint JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeXcafDocumentCount(JNIEnv* env, jobject /*self*/) {
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        return static_cast<jint>(XCAFApp_Application::GetApplication()->NbDocuments());
    } catch (const Standard_Failure& e) {
        throwJava(
            env, "java/lang/IllegalStateException", std::string("OCCT error counting documents: ") + e.GetMessageString());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error counting documents");
    }
    return 0;
}

JNIEXPORT void JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeReleaseShape(JNIEnv* env, jobject /*self*/, jlong handle) {
    // Idempotent by design: releasing an already-released (or never-registered) handle is a
    // silent no-op, not an error -- OcctShape.close() must be safely callable more than once
    // (AutoCloseable's contract) without the native side needing its own separate "already
    // closed" bookkeeping on top of the JVM-side `closed` flag.
    //
    // Erasing from g_shapes happens under g_mutex; the actual `delete` runs after the lock is
    // released, and that is safe -- not a use-after-free -- BECAUSE every reader
    // (nativeShapeCounts/nativeShapeVolume/nativeWriteStep) now finds its pointer AND finishes
    // every OCCT call that dereferences it inside its OWN g_mutex-held critical section (see the
    // note on g_mutex's declaration above). That makes erase-from-registry and
    // any-reader's-full-use of the same handle mutually exclusive: a reader can only ever obtain a
    // pointer that is still registered, and once erase runs here, no reader still holds one it
    // hasn't already finished with. So by the time `delete toDelete` executes, no other thread can
    // be dereferencing it.
    TopoDS_Shape* toDelete = nullptr;
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        auto it = g_shapes.find(handle);
        if (it != g_shapes.end()) {
            toDelete = it->second;
            g_shapes.erase(it);
        }
    }
    delete toDelete;
    // No JNI exception path in this function (TopoDS_Shape's destructor cannot throw), but `env`
    // is still part of the required JNI signature.
    (void)env;
}

// ------------------------------------------------------------------------------------------
// Geometrie Welle 5a: extrude + fillet. See docs/adr/ADR-0008-occt-feature-operations.adoc for
// the full design rationale, the DoS measurements behind every constant above, and the
// deadlock/exception-safety pitfalls the two functions below exist to avoid.
// ------------------------------------------------------------------------------------------

static jlong extrudeProfileImpl(
    JNIEnv* env, jdoubleArray profileXy, jdouble height, const NamingQuery* query, jobjectArray outMap) {
    // Null/length/range/coincidence validation lives in readProfileXy (shared with
    // nativeRevolveProfile); its messages are word-for-word the ones this function always had.
    std::vector<double> xy;
    if (!readProfileXy(env, profileXy, kMaxProfilePoints, "nativeExtrudeProfile", xy)) {
        return 0;
    }
    if (!std::isfinite(height) || std::abs(height) <= kMinDimension || std::abs(height) > kMaxDimension) {
        throwJava(
            env,
            "java/lang/IllegalArgumentException",
            "nativeExtrudeProfile: height magnitude must be finite and within (" + std::to_string(kMinDimension) +
                ", " + std::to_string(kMaxDimension) + "], got " + std::to_string(height));
        return 0;
    }

    try {
        TopoDS_Face face;
        if (!buildProfileFace(env, xy, "nativeExtrudeProfile", face)) {
            return 0;
        }

        // The shared construction path (plain and named); buildSweep copies Shape() into `result` for the
        // same reason as nativeMakeBox above (registerShape takes a `TopoDS_Shape&&`).
        TopoDS_Shape result;
        std::vector<jint> map;
        if (!buildSweep(env, face, false, height, 0.0, gp::OX(), query, result, map)) {
            return 0;
        }

        // Mandatory post-check, the actual security value of this function: a degenerate profile
        // (collinear points, or a self-crossing "bowtie" polygon) reaches OCCT successfully and
        // produces a shape with IsDone()==true, but BRepCheck_Analyzer reports it invalid and/or
        // its volume is zero -- measured against OCCT 7.9.2. Neither check alone catches every
        // case (a 2-point-equivalent degenerate profile can be BRepCheck-valid with zero volume),
        // so both run.
        BRepCheck_Analyzer analyzer(result);
        if (!analyzer.IsValid()) {
            throwJava(
                env,
                "java/lang/IllegalArgumentException",
                "nativeExtrudeProfile: resulting solid failed OCCT's own validity check "
                "(collinear or self-intersecting profile?)");
            return 0;
        }
        GProp_GProps props;
        BRepGProp::VolumeProperties(result, props);
        if (!(props.Mass() > 0.0)) {
            throwJava(
                env,
                "java/lang/IllegalArgumentException",
                "nativeExtrudeProfile: resulting solid has zero volume (degenerate profile?)");
            return 0;
        }
        if (outMap != nullptr && !publishHistory(env, outMap, map)) {
            return 0;
        }
        return registerShape(std::move(result));
    } catch (const Standard_Failure& e) {
        throwJava(
            env,
            "java/lang/IllegalStateException",
            std::string("OCCT error extruding profile: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error extruding profile: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error extruding profile");
    }
    return 0;
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeExtrudeProfile(
    JNIEnv* env, jobject /*self*/, jdoubleArray profileXy, jdouble height) {
    return extrudeProfileImpl(env, profileXy, height, nullptr, nullptr);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeExtrudeProfileNamed(
    JNIEnv* env, jobject /*self*/, jdoubleArray profileXy, jdouble height, jdoubleArray vertexXy,
    jdoubleArray segQuery, jobjectArray outMap) {
    if (!checkHistoryHolder(env, outMap, "nativeExtrudeProfileNamed")) {
        return 0;
    }
    NamingQuery query;
    if (!readNamingQuery(env, vertexXy, segQuery, "nativeExtrudeProfileNamed", query)) {
        return 0;
    }
    return extrudeProfileImpl(env, profileXy, height, &query, outMap);
}

static jlong filletEdgesImpl(
    JNIEnv* env, jlong handle, jintArray edgeIndices, jdouble radius, jobjectArray outHistory,
    const std::vector<DerivedQuery>* queries = nullptr, jobjectArray outMap = nullptr) {
    if (edgeIndices == nullptr) {
        throwJava(env, "java/lang/NullPointerException", "nativeFilletEdges: edgeIndices must not be null");
        return 0;
    }
    jsize indexCount = env->GetArrayLength(edgeIndices);
    if (indexCount < 1 || indexCount > kMaxFilletEdges) {
        throwJava(
            env,
            "java/lang/IllegalArgumentException",
            "nativeFilletEdges: edgeIndices must have between 1 and " + std::to_string(kMaxFilletEdges) +
                " entries, got " + std::to_string(indexCount));
        return 0;
    }
    if (!std::isfinite(radius) || radius < kMinFilletRadius || radius > kMaxFilletRadius) {
        throwJava(
            env,
            "java/lang/IllegalArgumentException",
            "nativeFilletEdges: radius must be finite and within [" + std::to_string(kMinFilletRadius) + ", " +
                std::to_string(kMaxFilletRadius) + "], got " + std::to_string(radius));
        return 0;
    }

    IntArrayGuard guard(env, edgeIndices);
    const jint* indices = guard.elements();
    if (indices == nullptr) {
        return 0;  // OutOfMemoryError already pending
    }

    try {
        bool found = false;
        bool tooManyFaces = false;
        int faceCount = 0;
        bool badIndex = false;
        jint offendingIndex = 0;
        int edgeCount = 0;
        bool built = false;
        SolidCheckResult check;
        std::vector<jint> history;
        std::vector<jint> map;
        bool historyTooLarge = false;
        bool badQuery = false;
        // Result lives here, on the stack, as a plain local -- deliberately NOT registered while
        // g_mutex is held. registerShape() itself takes g_mutex (see its definition above), and
        // g_mutex is a plain, non-recursive std::mutex: calling registerShape() from inside the
        // critical section below would be a guaranteed self-deadlock. See
        // docs/adr/ADR-0008-occt-feature-operations.adoc's "Stolperfallen" for this exact trap.
        TopoDS_Shape result;
        {
            // Lookup AND every OCCT call that dereferences `shape` happen inside this one critical
            // section, exactly like every other reader in this file -- see the use-after-free note
            // on g_mutex's declaration above. A Standard_Failure thrown by Build() unwinds through
            // this block's closing brace, correctly releasing the lock via lock_guard's destructor
            // (RAII), before reaching the catch cascade below.
            std::lock_guard<std::mutex> lock(g_mutex);
            TopoDS_Shape* shape = findShapeLocked(handle);
            if (shape != nullptr) {
                found = true;
                TopTools_IndexedMapOfShape faces;
                TopExp::MapShapes(*shape, TopAbs_FACE, faces);
                faceCount = faces.Extent();
                if (faceCount > kMaxFilletInputFaces) {
                    tooManyFaces = true;
                } else {
                    TopTools_IndexedMapOfShape edges;
                    TopExp::MapShapes(*shape, TopAbs_EDGE, edges);
                    edgeCount = edges.Extent();
                    // Every index validated BEFORE the first Add() -- never partially build a
                    // fillet operation against a shape whose edge indices we have not fully
                    // checked yet.
                    for (jsize i = 0; i < indexCount && !badIndex; ++i) {
                        jint idx = indices[i];
                        if (idx < 0 || idx >= edgeCount) {
                            badIndex = true;
                            offendingIndex = idx;
                        }
                    }
                    if (!badIndex && queries != nullptr) {
                        badQuery = firstBadDerivedQuery(*queries, {shape}) >= 0;
                    }
                    if (!badIndex && !badQuery) {
                        const TopoDS_Shape operand = blendOperand(*shape);
                        BRepFilletAPI_MakeFillet filletMaker(operand);
                        for (jsize i = 0; i < indexCount; ++i) {
                            // 0-based (Kotlin/caller-facing) -> OCCT's 1-based
                            // TopTools_IndexedMapOfShape indexing.
                            filletMaker.Add(radius, TopoDS::Edge(edges(static_cast<int>(indices[i] + 1))));
                        }
                        filletMaker.Build();  // can throw Standard_Failure -- see the try below
                        if (filletMaker.IsDone()) {
                            result = TopoDS_Shape(filletMaker.Shape());
                            built = true;
                            // Shares TShapes with the registered operand: check under g_mutex.
                            check = runSolidChecks(result);
                            if (outHistory != nullptr) {
                                historyTooLarge = !encodeEdgeHistory(filletMaker, {&operand}, result, history);
                            }
                            // Named: the generation map comes from the SAME maker as the history, under the lock.
                            if (queries != nullptr && !historyTooLarge) {
                                historyTooLarge = !encodeDerivedGeneration(filletMaker, {&operand}, result, *queries, map);
                            }
                        }
                    }
                }
            }
        }  // g_mutex released here

        // Every throwJava() call below runs OUTSIDE the lock -- FindClass() can trigger arbitrary
        // Java class-loading code, which must never run while this thread still holds a plain,
        // non-recursive std::mutex it might then need to re-acquire (e.g. a Cleaner action
        // concurrently running nativeReleaseShape()) -- see throwUnknownHandle()'s own comment
        // above for the identical rationale.
        if (!found) {
            throwUnknownHandle(env, handle);
            return 0;
        }
        if (tooManyFaces) {
            throwJava(
                env,
                "java/lang/IllegalArgumentException",
                "nativeFilletEdges: input shape has " + std::to_string(faceCount) + " faces, exceeding the limit of " +
                    std::to_string(kMaxFilletInputFaces));
            return 0;
        }
        if (badIndex) {
            throwJava(
                env,
                "java/lang/IllegalArgumentException",
                "nativeFilletEdges: edge index " + std::to_string(offendingIndex) + " is out of range for a shape with " +
                    std::to_string(edgeCount) + " edges");
            return 0;
        }
        if (badQuery) {
            throwJava(
                env, "java/lang/IllegalArgumentException",
                "nativeFilletEdges: a derived query refers to a sub-shape that does not exist in the operand");
            return 0;
        }
        if (!built) {
            throwJava(
                env,
                "java/lang/IllegalStateException",
                "BRepFilletAPI_MakeFillet did not complete (radius too large for the local geometry?)");
            return 0;
        }

        // Same mandatory post-check as nativeExtrudeProfile, run on the local (not-yet-registered)
        // result -- cost measured well within the DoS budget at kMaxFilletInputFaces (see
        // docs/adr/ADR-0008-occt-feature-operations.adoc).
        if (!check.valid) {
            throwJava(
                env, "java/lang/IllegalStateException", "nativeFilletEdges: resulting solid failed OCCT's own validity check");
            return 0;
        }
        if (!check.positiveVolume) {
            throwJava(env, "java/lang/IllegalStateException", "nativeFilletEdges: resulting solid has zero volume");
            return 0;
        }
        if (historyTooLarge) {
            throwJava(env, "java/lang/IllegalArgumentException", "nativeFilletEdges: edge history exceeds the size limit");
            return 0;
        }
        if (outHistory != nullptr && !publishHistory(env, outHistory, history)) {
            return 0;
        }
        if (outMap != nullptr && !publishHistory(env, outMap, map)) {
            return 0;
        }

        return registerShape(std::move(result));
    } catch (const Standard_Failure& e) {
        throwJava(
            env, "java/lang/IllegalStateException", std::string("OCCT error building fillet: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error building fillet: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error building fillet");
    }
    return 0;
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeFilletEdges(
    JNIEnv* env, jobject /*self*/, jlong handle, jintArray edgeIndices, jdouble radius) {
    return filletEdgesImpl(env, handle, edgeIndices, radius, nullptr);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeFilletEdgesTracked(
    JNIEnv* env, jobject /*self*/, jlong handle, jintArray edgeIndices, jdouble radius, jobjectArray outHistory) {
    if (!checkHistoryHolder(env, outHistory, "nativeFilletEdgesTracked")) {
        return 0;
    }
    return filletEdgesImpl(env, handle, edgeIndices, radius, outHistory);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeFilletEdgesNamed(
    JNIEnv* env, jobject /*self*/, jlong handle, jintArray edgeIndices, jdouble radius, jintArray queries,
    jobjectArray outHistory, jobjectArray outMap) {
    if (!checkHistoryHolder(env, outHistory, "nativeFilletEdgesNamed") ||
        !checkHistoryHolder(env, outMap, "nativeFilletEdgesNamed")) {
        return 0;
    }
    std::vector<DerivedQuery> parsed;
    if (!readDerivedQueries(env, queries, 1, "nativeFilletEdgesNamed", parsed)) {
        return 0;
    }
    return filletEdgesImpl(env, handle, edgeIndices, radius, outHistory, &parsed, outMap);
}

// ------------------------------------------------------------------------------------------
// Welle J: transform, cylinder, booleans, revolve, chamfer. See
// docs/adr/ADR-0029-geometry-operations.adoc. Every function follows the invariants documented
// at the top of this file: lookup + every OCCT call on a registry shape inside ONE g_mutex
// critical section; throwJava()/registerShape() only OUTSIDE it; full catch cascade; nothing is
// registered on any failure path.
// ------------------------------------------------------------------------------------------

static jlong transformShapeImpl(JNIEnv* env, jlong handle, jdoubleArray matrix12, jobjectArray outHistory) {
    if (matrix12 == nullptr) {
        throwJava(env, "java/lang/NullPointerException", "nativeTransformShape: matrix must not be null");
        return 0;
    }
    if (env->GetArrayLength(matrix12) != 12) {
        throwJava(
            env,
            "java/lang/IllegalArgumentException",
            "nativeTransformShape: matrix must have exactly 12 entries (row-major 3x4), got " +
                std::to_string(env->GetArrayLength(matrix12)));
        return 0;
    }
    double m[12];
    {
        DoubleArrayGuard guard(env, matrix12);
        const jdouble* src = guard.elements();
        if (src == nullptr) {
            return 0;  // OutOfMemoryError already pending
        }
        for (int i = 0; i < 12; ++i) {
            m[i] = src[i];
        }
    }
    for (int i = 0; i < 12; ++i) {
        if (!std::isfinite(m[i])) {
            throwJava(
                env, "java/lang/IllegalArgumentException",
                "nativeTransformShape: matrix[" + std::to_string(i) + "] must be finite");
            return 0;
        }
    }
    for (int row = 0; row < 3; ++row) {
        if (std::abs(m[row * 4 + 3]) > kMaxAbsCoordinate) {
            throwJava(
                env, "java/lang/IllegalArgumentException",
                "nativeTransformShape: translation must be within +/-" + std::to_string(kMaxAbsCoordinate));
            return 0;
        }
    }
    // Rotation block R(i,j) = m[4*i + j]. Must be orthonormal (R^T R = I) with det > 0: a scaling
    // or reflection would silently corrupt the solid (and a reflection flips its orientation).
    for (int i = 0; i < 3; ++i) {
        for (int j = 0; j < 3; ++j) {
            double dot = 0.0;
            for (int k = 0; k < 3; ++k) {
                dot += m[4 * k + i] * m[4 * k + j];
            }
            double expected = (i == j) ? 1.0 : 0.0;
            if (std::abs(dot - expected) > kOrthonormalTolerance) {
                throwJava(
                    env, "java/lang/IllegalArgumentException",
                    "nativeTransformShape: rotation block must be orthonormal (no scaling or shear); place()/transformed() carry "
                    "rigid placements only -- use mirror(...)/scale(...) as a shape operation");
                return 0;
            }
        }
    }
    double det = m[0] * (m[5] * m[10] - m[6] * m[9]) - m[1] * (m[4] * m[10] - m[6] * m[8]) +
                 m[2] * (m[4] * m[9] - m[5] * m[8]);
    if (!(det > 0.0)) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeTransformShape: rotation block must have a positive determinant (no reflection) -- use mirror(...) as a "
            "shape operation");
        return 0;
    }

    try {
        bool found = false;
        bool historyTooLarge = false;
        std::vector<jint> history;
        TopoDS_Shape result;
        {
            std::lock_guard<std::mutex> lock(g_mutex);
            TopoDS_Shape* shape = findShapeLocked(handle);
            if (shape != nullptr) {
                found = true;
                gp_Trsf trsf;
                trsf.SetValues(m[0], m[1], m[2], m[3], m[4], m[5], m[6], m[7], m[8], m[9], m[10], m[11]);
                BRepBuilderAPI_Transform transformer(*shape, trsf, Standard_True);
                result = TopoDS_Shape(transformer.Shape());
                if (outHistory != nullptr) {
                    historyTooLarge = !encodeEdgeHistory(transformer, {shape}, result, history);
                }
            }
        }  // g_mutex released here
        if (!found) {
            throwUnknownHandle(env, handle);
            return 0;
        }
        if (historyTooLarge) {
            throwJava(env, "java/lang/IllegalArgumentException", "nativeTransformShape: edge history exceeds the size limit");
            return 0;
        }
        if (outHistory != nullptr && !publishHistory(env, outHistory, history)) {
            return 0;
        }
        return registerShape(std::move(result));
    } catch (const Standard_Failure& e) {
        throwJava(
            env, "java/lang/IllegalStateException", std::string("OCCT error transforming shape: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error transforming shape: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error transforming shape");
    }
    return 0;
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeTransformShape(
    JNIEnv* env, jobject /*self*/, jlong handle, jdoubleArray matrix12) {
    return transformShapeImpl(env, handle, matrix12, nullptr);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeTransformShapeTracked(
    JNIEnv* env, jobject /*self*/, jlong handle, jdoubleArray matrix12, jobjectArray outHistory) {
    if (!checkHistoryHolder(env, outHistory, "nativeTransformShapeTracked")) {
        return 0;
    }
    return transformShapeImpl(env, handle, matrix12, outHistory);
}

// ------------------------------------------------------------------------------------------
// Welle P: mirror() and scale() as SHAPE operations (ADR-0036). They deliberately do NOT go through
// transformShapeImpl above, which stays strict (rigid placements only): a reflection or a scaling can
// therefore never leak into place()/transformed(). Hand-synchronized with dev.kstep.geometry.OcctKernel's
// MIN_SCALE_FACTOR / MAX_SCALE_FACTOR / MAX_SHAPE_OPERATION_INPUT_FACES.
// ------------------------------------------------------------------------------------------
constexpr double kMinScaleFactor = 1e-6;
constexpr double kMaxScaleFactor = 1e6;
constexpr int kMaxShapeOperationInputFaces = 10000;

/**
 * Shared body of mirror and scale: copies `shape` through `trsf` (Copy=true, so the result shares nothing with the
 * registered operand) and validates the result. Lookup, every OCCT call and every check run inside ONE g_mutex
 * critical section; throwJava()/registerShape() only after it; nothing is registered on any failure path.
 */
static jlong shapeOperationImpl(
    JNIEnv* env, jlong handle, const gp_Trsf& trsf, const char* fn, jobjectArray outHistory) {
    const std::string name(fn);
    enum Failure { kOk, kUnknownHandle, kTooManyFaces, kNoSolid, kInvalid, kNonPositive, kSolidCount, kBounds, kHistory };
    try {
        Failure failure = kOk;
        std::vector<jint> history;
        TopoDS_Shape result;
        {
            std::lock_guard<std::mutex> lock(g_mutex);
            TopoDS_Shape* shape = findShapeLocked(handle);
            if (shape == nullptr) {
                failure = kUnknownHandle;
            } else {
                TopTools_IndexedMapOfShape faces;
                TopExp::MapShapes(*shape, TopAbs_FACE, faces);
                const int solidsBefore = countSolids(*shape);
                if (faces.Extent() > kMaxShapeOperationInputFaces) {
                    failure = kTooManyFaces;
                } else if (solidsBefore < 1) {
                    failure = kNoSolid;
                } else {
                    BRepBuilderAPI_Transform transformer(*shape, trsf, Standard_True, Standard_False);
                    result = TopoDS_Shape(transformer.Shape());
                    if (outHistory != nullptr && !encodeEdgeHistory(transformer, {shape}, result, history)) {
                        failure = kHistory;
                    }
                    if (failure == kOk) {
                        BRepCheck_Analyzer analyzer(result);
                        if (!analyzer.IsValid()) {
                            failure = kInvalid;
                        } else if (countSolids(result) != solidsBefore) {
                            failure = kSolidCount;
                        } else {
                            for (TopExp_Explorer ex(result, TopAbs_SOLID); ex.More(); ex.Next()) {
                                GProp_GProps props;
                                BRepGProp::VolumeProperties(ex.Current(), props);
                                if (!(props.Mass() > 0.0)) {
                                    failure = kNonPositive;
                                    break;
                                }
                            }
                        }
                    }
                    if (failure == kOk) {
                        Bnd_Box box;
                        BRepBndLib::AddOptimal(result, box, Standard_False, Standard_False);
                        if (box.IsVoid()) {
                            failure = kBounds;
                        } else {
                            double x0, y0, z0, x1, y1, z1;
                            box.Get(x0, y0, z0, x1, y1, z1);
                            for (double c : {x0, y0, z0, x1, y1, z1}) {
                                if (!std::isfinite(c) || std::abs(c) > kMaxAbsCoordinate) failure = kBounds;
                            }
                        }
                    }
                }
            }
        }  // g_mutex released here
        switch (failure) {
            case kOk:
                break;
            case kUnknownHandle:
                throwUnknownHandle(env, handle);
                return 0;
            case kTooManyFaces:
                throwJava(
                    env, "java/lang/IllegalArgumentException",
                    name + ": shape has more than " + std::to_string(kMaxShapeOperationInputFaces) + " faces");
                return 0;
            case kNoSolid:
                throwJava(
                    env, "java/lang/IllegalStateException",
                    name + ": mirror/scale need a solid or a compound of solids");
                return 0;
            case kHistory:
                throwJava(env, "java/lang/IllegalArgumentException", name + ": edge history exceeds the size limit");
                return 0;
            case kInvalid:
                throwJava(env, "java/lang/IllegalStateException", name + ": result failed OCCT's own validity check");
                return 0;
            case kNonPositive:
                throwJava(
                    env, "java/lang/IllegalStateException", name + ": result has a solid with non-positive volume");
                return 0;
            case kSolidCount:
                throwJava(env, "java/lang/IllegalStateException", name + ": unexpected solid count in the result");
                return 0;
            case kBounds:
                throwJava(
                    env, "java/lang/IllegalArgumentException",
                    name + ": result must stay within +/-" + std::to_string(kMaxAbsCoordinate));
                return 0;
        }
        if (outHistory != nullptr && !publishHistory(env, outHistory, history)) {
            return 0;
        }
        return registerShape(std::move(result));
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", name + ": OCCT error: " + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", name + ": native error: " + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", name + ": unknown native error");
    }
    return 0;
}

static jlong mirrorShapeImpl(
    JNIEnv* env, jlong handle, double px, double py, double pz, double nx, double ny, double nz, const char* fn,
    jobjectArray outHistory) {
    const std::string name(fn);
    for (double v : {px, py, pz, nx, ny, nz}) {
        if (!std::isfinite(v)) {
            throwJava(env, "java/lang/IllegalArgumentException", name + ": plane origin and normal must be finite");
            return 0;
        }
    }
    if (std::abs(px) > kMaxAbsCoordinate || std::abs(py) > kMaxAbsCoordinate || std::abs(pz) > kMaxAbsCoordinate) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            name + ": plane origin must be within +/-" + std::to_string(kMaxAbsCoordinate));
        return 0;
    }
    if (std::sqrt(nx * nx + ny * ny + nz * nz) < 1e-9) {
        throwJava(env, "java/lang/IllegalArgumentException", name + ": plane normal must not be (near) zero");
        return 0;
    }
    try {
        gp_Trsf trsf;
        // Reflection in the plane through p with normal n (gp_Ax2 main direction = the plane normal).
        trsf.SetMirror(gp_Ax2(gp_Pnt(px, py, pz), gp_Dir(nx, ny, nz)));
        return shapeOperationImpl(env, handle, trsf, fn, outHistory);
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", name + ": OCCT error: " + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", name + ": native error: " + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", name + ": unknown native error");
    }
    return 0;
}

static jlong scaleShapeImpl(
    JNIEnv* env, jlong handle, double ax, double ay, double az, double factor, const char* fn,
    jobjectArray outHistory) {
    const std::string name(fn);
    if (!std::isfinite(factor) || factor < kMinScaleFactor || factor > kMaxScaleFactor) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            name + ": scale factor must be finite and within [" + std::to_string(kMinScaleFactor) + ", " +
                std::to_string(kMaxScaleFactor) + "]");
        return 0;
    }
    for (double v : {ax, ay, az}) {
        if (!std::isfinite(v) || std::abs(v) > kMaxAbsCoordinate) {
            throwJava(
                env, "java/lang/IllegalArgumentException",
                name + ": scale centre must be finite and within +/-" + std::to_string(kMaxAbsCoordinate));
            return 0;
        }
    }
    try {
        gp_Trsf trsf;
        trsf.SetScale(gp_Pnt(ax, ay, az), factor);
        return shapeOperationImpl(env, handle, trsf, fn, outHistory);
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", name + ": OCCT error: " + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", name + ": native error: " + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", name + ": unknown native error");
    }
    return 0;
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeMirrorShape(
    JNIEnv* env, jobject /*self*/, jlong handle, jdouble px, jdouble py, jdouble pz, jdouble nx, jdouble ny,
    jdouble nz) {
    return mirrorShapeImpl(env, handle, px, py, pz, nx, ny, nz, "nativeMirrorShape", nullptr);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeMirrorShapeTracked(
    JNIEnv* env, jobject /*self*/, jlong handle, jdouble px, jdouble py, jdouble pz, jdouble nx, jdouble ny,
    jdouble nz, jobjectArray outHistory) {
    if (!checkHistoryHolder(env, outHistory, "nativeMirrorShapeTracked")) {
        return 0;
    }
    return mirrorShapeImpl(env, handle, px, py, pz, nx, ny, nz, "nativeMirrorShapeTracked", outHistory);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeScaleShape(
    JNIEnv* env, jobject /*self*/, jlong handle, jdouble ax, jdouble ay, jdouble az, jdouble factor) {
    return scaleShapeImpl(env, handle, ax, ay, az, factor, "nativeScaleShape", nullptr);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeScaleShapeTracked(
    JNIEnv* env, jobject /*self*/, jlong handle, jdouble ax, jdouble ay, jdouble az, jdouble factor,
    jobjectArray outHistory) {
    if (!checkHistoryHolder(env, outHistory, "nativeScaleShapeTracked")) {
        return 0;
    }
    return scaleShapeImpl(env, handle, ax, ay, az, factor, "nativeScaleShapeTracked", outHistory);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeMakeCylinder(
    JNIEnv* env, jobject /*self*/, jdouble radius, jdouble height, jdouble ox, jdouble oy, jdouble oz, jdouble dx,
    jdouble dy, jdouble dz) {
    auto badDimension = [](double v) { return !std::isfinite(v) || v < kMinDimension || v > kMaxDimension; };
    if (badDimension(radius) || badDimension(height)) {
        throwJava(
            env,
            "java/lang/IllegalArgumentException",
            "nativeMakeCylinder: radius and height must be finite and within [" + std::to_string(kMinDimension) + ", " +
                std::to_string(kMaxDimension) + "], got radius=" + std::to_string(radius) +
                ", height=" + std::to_string(height));
        return 0;
    }
    for (double c : {ox, oy, oz}) {
        if (!std::isfinite(c) || std::abs(c) > kMaxAbsCoordinate) {
            throwJava(
                env, "java/lang/IllegalArgumentException",
                "nativeMakeCylinder: origin must be finite and within +/-" + std::to_string(kMaxAbsCoordinate));
            return 0;
        }
    }
    // Must be checked BEFORE gp_Dir, which throws Standard_ConstructionError on a null vector.
    if (!std::isfinite(dx) || !std::isfinite(dy) || !std::isfinite(dz) ||
        std::sqrt(dx * dx + dy * dy + dz * dz) < kMinDirectionLength) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeMakeCylinder: direction must be finite with length >= " + std::to_string(kMinDirectionLength));
        return 0;
    }
    try {
        gp_Ax2 axis(gp_Pnt(ox, oy, oz), gp_Dir(dx, dy, dz));
        BRepPrimAPI_MakeCylinder maker(axis, radius, height);
        maker.Build();
        if (!maker.IsDone()) {
            throwJava(env, "java/lang/IllegalStateException", "BRepPrimAPI_MakeCylinder did not complete");
            return 0;
        }
        TopoDS_Shape result(maker.Shape());
        return registerShape(std::move(result));
    } catch (const Standard_Failure& e) {
        throwJava(
            env, "java/lang/IllegalStateException", std::string("OCCT error building cylinder: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error building cylinder: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error building cylinder");
    }
    return 0;
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeMakeCone(
    JNIEnv* env, jobject /*self*/, jdouble radius1, jdouble radius2, jdouble height, jdouble ox, jdouble oy,
    jdouble oz, jdouble dx, jdouble dy, jdouble dz) {
    auto badDimension = [](double v) { return !std::isfinite(v) || v <= kMinDimension || v > kMaxDimension; };
    auto badRadius = [&](double v) { return v != 0.0 && badDimension(v); };
    if (badRadius(radius1) || badRadius(radius2) || badDimension(height) ||
        !(std::abs(radius1 - radius2) >= kMinDimension)) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeMakeCone: each radius must be 0 or within (" + std::to_string(kMinDimension) + ", " +
                std::to_string(kMaxDimension) + "], the radii must differ and the height must be in range, got r1=" +
                std::to_string(radius1) + ", r2=" + std::to_string(radius2) + ", height=" + std::to_string(height));
        return 0;
    }
    if (!(height <= kMaxConeSlenderness * std::max(radius1, radius2))) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeMakeCone: height must be at most " + std::to_string(kMaxConeSlenderness) + " times the larger radius");
        return 0;
    }
    for (double c : {ox, oy, oz}) {
        if (!std::isfinite(c) || std::abs(c) > kMaxAbsCoordinate) {
            throwJava(
                env, "java/lang/IllegalArgumentException",
                "nativeMakeCone: origin must be finite and within +/-" + std::to_string(kMaxAbsCoordinate));
            return 0;
        }
    }
    // Must be checked BEFORE gp_Dir, which throws Standard_ConstructionError on a null vector.
    if (!std::isfinite(dx) || !std::isfinite(dy) || !std::isfinite(dz) ||
        std::sqrt(dx * dx + dy * dy + dz * dz) < kMinDirectionLength) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeMakeCone: direction must be finite with length >= " + std::to_string(kMinDirectionLength));
        return 0;
    }
    try {
        gp_Ax2 axis(gp_Pnt(ox, oy, oz), gp_Dir(dx, dy, dz));
        // "+ 0.0" turns -0.0 into 0.0.
        BRepPrimAPI_MakeCone maker(axis, radius1 + 0.0, radius2 + 0.0, height);
        maker.Build();
        if (!maker.IsDone()) {
            throwJava(env, "java/lang/IllegalStateException", "BRepPrimAPI_MakeCone did not complete");
            return 0;
        }
        TopoDS_Shape result(maker.Shape());
        if (!postCheckSolid(env, result, "nativeMakeCone", "java/lang/IllegalStateException")) {
            return 0;
        }
        return registerShape(std::move(result));
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("OCCT error building cone: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error building cone: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error building cone");
    }
    return 0;
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeMakeSphere(
    JNIEnv* env, jobject /*self*/, jdouble radius, jdouble ox, jdouble oy, jdouble oz) {
    if (!std::isfinite(radius) || radius <= kMinDimension || radius > kMaxSphereRadius) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeMakeSphere: radius must be finite and within (" + std::to_string(kMinDimension) + ", " +
                std::to_string(kMaxSphereRadius) + "], got " + std::to_string(radius));
        return 0;
    }
    for (double c : {ox, oy, oz}) {
        if (!std::isfinite(c) || std::abs(c) > kMaxAbsCoordinate) {
            throwJava(
                env, "java/lang/IllegalArgumentException",
                "nativeMakeSphere: centre must be finite and within +/-" + std::to_string(kMaxAbsCoordinate));
            return 0;
        }
    }
    try {
        BRepPrimAPI_MakeSphere maker(gp_Pnt(ox, oy, oz), radius);
        maker.Build();
        if (!maker.IsDone()) {
            throwJava(env, "java/lang/IllegalStateException", "BRepPrimAPI_MakeSphere did not complete");
            return 0;
        }
        TopoDS_Shape result(maker.Shape());
        if (!postCheckSolid(env, result, "nativeMakeSphere", "java/lang/IllegalStateException")) {
            return 0;
        }
        return registerShape(std::move(result));
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("OCCT error building sphere: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error building sphere: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error building sphere");
    }
    return 0;
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeMakeTorus(
    JNIEnv* env, jobject /*self*/, jdouble majorRadius, jdouble minorRadius, jdouble ox, jdouble oy, jdouble oz,
    jdouble dx, jdouble dy, jdouble dz) {
    auto badRadius = [](double v) { return !std::isfinite(v) || v <= kMinDimension || v > kMaxDimension; };
    if (badRadius(majorRadius) || badRadius(minorRadius) || !(majorRadius <= kMaxTorusMajorRadius) ||
        !(majorRadius - minorRadius >= kMinDimension)) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeMakeTorus: radii must be finite and within (" + std::to_string(kMinDimension) + ", " +
                std::to_string(kMaxDimension) + "], majorRadius at most " + std::to_string(kMaxTorusMajorRadius) +
                " and larger than minorRadius (ring torus), got R=" + std::to_string(majorRadius) +
                ", r=" + std::to_string(minorRadius));
        return 0;
    }
    if (!(majorRadius <= kMaxTorusSlenderness * minorRadius)) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeMakeTorus: majorRadius must be at most " + std::to_string(kMaxTorusSlenderness) + " times minorRadius");
        return 0;
    }
    for (double c : {ox, oy, oz}) {
        if (!std::isfinite(c) || std::abs(c) > kMaxAbsCoordinate) {
            throwJava(
                env, "java/lang/IllegalArgumentException",
                "nativeMakeTorus: origin must be finite and within +/-" + std::to_string(kMaxAbsCoordinate));
            return 0;
        }
    }
    // Must be checked BEFORE gp_Dir, which throws Standard_ConstructionError on a null vector.
    if (!std::isfinite(dx) || !std::isfinite(dy) || !std::isfinite(dz) ||
        std::sqrt(dx * dx + dy * dy + dz * dz) < kMinDirectionLength) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeMakeTorus: direction must be finite with length >= " + std::to_string(kMinDirectionLength));
        return 0;
    }
    try {
        gp_Ax2 axis(gp_Pnt(ox, oy, oz), gp_Dir(dx, dy, dz));
        BRepPrimAPI_MakeTorus maker(axis, majorRadius, minorRadius);
        maker.Build();
        if (!maker.IsDone()) {
            throwJava(env, "java/lang/IllegalStateException", "BRepPrimAPI_MakeTorus did not complete");
            return 0;
        }
        TopoDS_Shape result(maker.Shape());
        if (!postCheckSolid(env, result, "nativeMakeTorus", "java/lang/IllegalStateException")) {
            return 0;
        }
        return registerShape(std::move(result));
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("OCCT error building torus: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error building torus: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error building torus");
    }
    return 0;
}

// ---- ADR-0183: cylindrical helix as one edge (wrapped in a wire) ----
JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeMakeHelix(
    JNIEnv* env, jobject /*self*/, jdouble radius, jdouble pitch, jdouble height, jdouble ox, jdouble oy, jdouble oz,
    jdouble dx, jdouble dy, jdouble dz, jboolean leftHanded) {
    auto badDim = [](double v) { return !std::isfinite(v) || v <= kMinDimension || v > kMaxDimension; };
    if (badDim(radius) || badDim(pitch) || badDim(height)) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeMakeHelix: radius, pitch and height must be finite and within (" + std::to_string(kMinDimension) +
                ", " + std::to_string(kMaxDimension) + "], got r=" + std::to_string(radius) +
                ", pitch=" + std::to_string(pitch) + ", height=" + std::to_string(height));
        return 0;
    }
    if (!(height / pitch <= kMaxHelixTurns)) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeMakeHelix: turns (height / pitch) must be at most " + std::to_string(kMaxHelixTurns));
        return 0;
    }
    for (double c : {ox, oy, oz}) {
        if (!std::isfinite(c) || std::abs(c) > kMaxAbsCoordinate) {
            throwJava(
                env, "java/lang/IllegalArgumentException",
                "nativeMakeHelix: origin must be finite and within +/-" + std::to_string(kMaxAbsCoordinate));
            return 0;
        }
    }
    // Must be checked BEFORE gp_Dir, which throws Standard_ConstructionError on a null vector.
    if (!std::isfinite(dx) || !std::isfinite(dy) || !std::isfinite(dz) ||
        std::sqrt(dx * dx + dy * dy + dz * dz) < kMinDirectionLength) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeMakeHelix: direction must be finite with length >= " + std::to_string(kMinDirectionLength));
        return 0;
    }
    try {
        gp_Ax3 ax3(gp_Pnt(ox, oy, oz), gp_Dir(dx, dy, dz));
        Handle(Geom_CylindricalSurface) surface = new Geom_CylindricalSurface(ax3, radius);
        // The 2D line lives in (u, v) = (angle, height) space: one turn is 2*pi in u and `pitch` in v.
        const double angular = leftHanded ? -2.0 * M_PI : 2.0 * M_PI;
        Handle(Geom2d_Line) line = new Geom2d_Line(gp_Pnt2d(0.0, 0.0), gp_Dir2d(angular, pitch));
        const double last = (height / pitch) * std::sqrt(4.0 * M_PI * M_PI + pitch * pitch);
        BRepBuilderAPI_MakeEdge edgeMaker(line, surface, 0.0, last);
        if (!edgeMaker.IsDone()) {
            throwJava(env, "java/lang/IllegalStateException", "BRepBuilderAPI_MakeEdge did not complete for helix");
            return 0;
        }
        TopoDS_Edge edge = edgeMaker.Edge();
        // The 3D curve is a B-spline approximation of the pcurve. A fixed segment budget is far too small for many
        // turns (measured: 1000 turns came out 1.8 % short with 1000 segments), so the budget grows with the turns.
        const int maxSegments = 60 + static_cast<int>(std::ceil(height / pitch)) * 24;
        if (!BRepLib::BuildCurves3d(edge, 1e-6, GeomAbs_C1, 14, maxSegments)) {
            throwJava(env, "java/lang/IllegalStateException", "BRepLib::BuildCurves3d failed for helix");
            return 0;
        }
        BRepBuilderAPI_MakeWire wireMaker(edge);
        if (!wireMaker.IsDone()) {
            throwJava(env, "java/lang/IllegalStateException", "BRepBuilderAPI_MakeWire did not complete for helix");
            return 0;
        }
        TopoDS_Shape result(wireMaker.Wire());
        if (!postCheckEdge(env, result, "nativeMakeHelix", "java/lang/IllegalStateException")) {
            return 0;
        }
        // Guard against a silently inaccurate approximation: the length must match the analytic helix length.
        {
            GProp_GProps props;
            BRepGProp::LinearProperties(result, props);
            const double expected = (height / pitch) * std::sqrt(4.0 * M_PI * M_PI * radius * radius + pitch * pitch);
            if (!(std::abs(props.Mass() - expected) <= 1e-4 * expected)) {
                throwJava(
                    env, "java/lang/IllegalStateException",
                    "nativeMakeHelix: approximated curve length " + std::to_string(props.Mass()) +
                        " deviates from the analytic length " + std::to_string(expected));
                return 0;
            }
        }
        return registerShape(std::move(result));
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("OCCT error building helix: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error building helix: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error building helix");
    }
    return 0;
}

// ---- ADR-0182: single clamped B-spline / NURBS patch as one face ----
JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeMakeBsplineSurface(
    JNIEnv* env, jobject /*self*/, jint rows, jint cols, jdoubleArray polesArr, jdoubleArray weightsArr, jint degreeU,
    jint degreeV, jdoubleArray uKnotsArr, jintArray uMultsArr, jdoubleArray vKnotsArr, jintArray vMultsArr) {
    auto reject = [&](const std::string& what) {
        throwJava(env, "java/lang/IllegalArgumentException", "nativeMakeBsplineSurface: " + what);
        return static_cast<jlong>(0);
    };
    if (polesArr == nullptr || uKnotsArr == nullptr || uMultsArr == nullptr || vKnotsArr == nullptr ||
        vMultsArr == nullptr) {
        return reject("poles and knot arrays must not be null");
    }
    if (rows < kMinBsplinePointsPerDirection || rows > kMaxBsplinePointsPerDirection ||
        cols < kMinBsplinePointsPerDirection || cols > kMaxBsplinePointsPerDirection) {
        return reject("rows and cols must be within " + std::to_string(kMinBsplinePointsPerDirection) + ".." +
                      std::to_string(kMaxBsplinePointsPerDirection));
    }
    const long long count = static_cast<long long>(rows) * static_cast<long long>(cols);
    if (count > kMaxBsplinePoints) {
        return reject("at most " + std::to_string(kMaxBsplinePoints) + " control points");
    }
    if (static_cast<long long>(env->GetArrayLength(polesArr)) != count * 3) {
        return reject("poles must have rows*cols*3 entries");
    }
    if (weightsArr != nullptr && static_cast<long long>(env->GetArrayLength(weightsArr)) != count) {
        return reject("weights must have rows*cols entries");
    }
    if (degreeU < 1 || degreeU > kMaxBsplineDegree || degreeU >= rows || degreeV < 1 || degreeV > kMaxBsplineDegree ||
        degreeV >= cols) {
        return reject("degrees must be within 1.." + std::to_string(kMaxBsplineDegree) + " and below the point counts");
    }
    const jsize nu = env->GetArrayLength(uKnotsArr);
    const jsize nv = env->GetArrayLength(vKnotsArr);
    if (nu < 2 || nv < 2 || nu > rows + degreeU + 1 || nv > cols + degreeV + 1 ||
        env->GetArrayLength(uMultsArr) != nu || env->GetArrayLength(vMultsArr) != nv) {
        return reject("knot and multiplicity arrays must have equal lengths of at least 2 and at most points+degree+1");
    }
    std::vector<double> poles(static_cast<size_t>(count) * 3);
    env->GetDoubleArrayRegion(polesArr, 0, static_cast<jsize>(count * 3), poles.data());
    std::vector<double> weights;
    if (weightsArr != nullptr) {
        weights.resize(static_cast<size_t>(count));
        env->GetDoubleArrayRegion(weightsArr, 0, static_cast<jsize>(count), weights.data());
    }
    std::vector<double> uk(static_cast<size_t>(nu)), vk(static_cast<size_t>(nv));
    std::vector<jint> um(static_cast<size_t>(nu)), vm(static_cast<size_t>(nv));
    env->GetDoubleArrayRegion(uKnotsArr, 0, nu, uk.data());
    env->GetDoubleArrayRegion(vKnotsArr, 0, nv, vk.data());
    env->GetIntArrayRegion(uMultsArr, 0, nu, um.data());
    env->GetIntArrayRegion(vMultsArr, 0, nv, vm.data());
    if (env->ExceptionCheck()) {
        return 0;
    }
    for (size_t i = 0; i < poles.size(); ++i) {
        if (!std::isfinite(poles[i]) || std::abs(poles[i]) > kMaxAbsCoordinate) {
            return reject("pole " + std::to_string(i / 3) + " must be finite and within +/-" +
                          std::to_string(kMaxAbsCoordinate));
        }
    }
    for (size_t i = 0; i < weights.size(); ++i) {
        if (!std::isfinite(weights[i]) || weights[i] < kMinBsplineWeight || weights[i] > kMaxBsplineWeight) {
            return reject("weight " + std::to_string(i) + " must be finite and within [" +
                          std::to_string(kMinBsplineWeight) + ", " + std::to_string(kMaxBsplineWeight) + "]");
        }
    }
    auto checkKnots = [&](const std::vector<double>& k, const std::vector<jint>& m, int points, int degree,
                          const char* name) -> bool {
        long long sum = 0;
        for (size_t i = 0; i < k.size(); ++i) {
            if (!std::isfinite(k[i]) || std::abs(k[i]) > kMaxAbsCoordinate ||
                (i > 0 && !(k[i] - k[i - 1] >= kMinBsplineKnotGap))) {
                reject(std::string(name) + " must be finite, within +/-" + std::to_string(kMaxAbsCoordinate) +
                       " and strictly increasing (index " + std::to_string(i) + ")");
                return false;
            }
            const bool end = (i == 0 || i + 1 == k.size());
            if (end ? (m[i] != degree + 1) : (m[i] < 1 || m[i] > degree)) {
                reject(std::string(name) + " multiplicity at index " + std::to_string(i) + " is invalid");
                return false;
            }
            sum += m[i];
        }
        if (sum != static_cast<long long>(points) + degree + 1) {
            reject(std::string(name) + " multiplicities must sum to points + degree + 1");
            return false;
        }
        return true;
    };
    if (!checkKnots(uk, um, rows, degreeU, "uKnots") || !checkKnots(vk, vm, cols, degreeV, "vKnots")) {
        return 0;
    }
    try {
        TColgp_Array2OfPnt polesArray(1, rows, 1, cols);
        TColStd_Array2OfReal weightsArray(1, rows, 1, cols);
        for (int i = 0; i < rows; ++i) {
            for (int j = 0; j < cols; ++j) {
                const size_t idx = static_cast<size_t>(i) * static_cast<size_t>(cols) + static_cast<size_t>(j);
                polesArray.SetValue(i + 1, j + 1, gp_Pnt(poles[idx * 3], poles[idx * 3 + 1], poles[idx * 3 + 2]));
                weightsArray.SetValue(i + 1, j + 1, weights.empty() ? 1.0 : weights[idx]);
            }
        }
        TColStd_Array1OfReal uKnotArray(1, nu), vKnotArray(1, nv);
        TColStd_Array1OfInteger uMultArray(1, nu), vMultArray(1, nv);
        for (jsize i = 0; i < nu; ++i) {
            uKnotArray.SetValue(i + 1, uk[static_cast<size_t>(i)]);
            uMultArray.SetValue(i + 1, um[static_cast<size_t>(i)]);
        }
        for (jsize i = 0; i < nv; ++i) {
            vKnotArray.SetValue(i + 1, vk[static_cast<size_t>(i)]);
            vMultArray.SetValue(i + 1, vm[static_cast<size_t>(i)]);
        }
        Handle(Geom_BSplineSurface) surface =
            weights.empty()
                ? new Geom_BSplineSurface(polesArray, uKnotArray, vKnotArray, uMultArray, vMultArray, degreeU, degreeV,
                                          Standard_False, Standard_False)
                : new Geom_BSplineSurface(polesArray, weightsArray, uKnotArray, vKnotArray, uMultArray, vMultArray,
                                          degreeU, degreeV, Standard_False, Standard_False);
        BRepBuilderAPI_MakeFace maker(surface, kBsplineFaceTolerance);
        if (!maker.IsDone()) {
            throwJava(env, "java/lang/IllegalStateException", "BRepBuilderAPI_MakeFace did not complete");
            return 0;
        }
        TopoDS_Shape result(maker.Shape());
        if (!postCheckFace(env, result, "nativeMakeBsplineSurface", "java/lang/IllegalStateException")) {
            return 0;
        }
        return registerShape(std::move(result));
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException",
                  std::string("OCCT error building B-spline surface: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException",
                  std::string("Native error building B-spline surface: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error building B-spline surface");
    }
    return 0;
}

// ---- Welle H1b (ADR-0125): consistency check of a boolean with a tiny operand ----
// BRepAlgoAPI_Fuse/Cut/Common silently drop a tool (or a notch) of about 1e-5 and smaller: they report success and
// return the unchanged body. The result is therefore compared with the operands at sample points inside the tiny
// operand (CSG semantics: fuse = A or B, cut = A and not B, common = A and B). Points that are ON a boundary of
// an operand decide nothing and are skipped.
constexpr double kBooleanClassifyTolerance = 1e-9;
constexpr int kBooleanVerifyGrid = 3;        // 3 x 3 x 3 sample points in the box of the smaller operand
constexpr int kBooleanVerifyCommonGrid = 5;  // 5 x 5 x 5 sample points in the common part of both boxes

static TopAbs_State classifyPointInShape(const TopoDS_Shape& shape, const gp_Pnt& p) {
    bool on = false;
    for (TopExp_Explorer ex(shape, TopAbs_SOLID); ex.More(); ex.Next()) {
        BRepClass3d_SolidClassifier classifier(ex.Current(), p, kBooleanClassifyTolerance);
        const TopAbs_State state = classifier.State();
        if (state == TopAbs_IN) {
            return TopAbs_IN;
        }
        if (state == TopAbs_ON) {
            on = true;
        }
    }
    return on ? TopAbs_ON : TopAbs_OUT;
}

// Smallest bounding-box edge; a void or infinite box counts as "not tiny" (returns a huge value).
static double smallestBoxEdge(const TopoDS_Shape& shape, Bnd_Box& box) {
    BRepBndLib::Add(shape, box);
    if (box.IsVoid() || box.IsOpen()) {
        return 1e300;
    }
    double x0, y0, z0, x1, y1, z1;
    box.Get(x0, y0, z0, x1, y1, z1);
    return std::min({x1 - x0, y1 - y0, z1 - z0});
}

// true when the CSG semantics of `op` and the result disagree at `p` (points ON an operand boundary decide nothing).
static bool booleanDisagreesAt(
    int op, const TopoDS_Shape& a, const TopoDS_Shape& b, const TopoDS_Shape& result, const gp_Pnt& p) {
    const TopAbs_State inA = classifyPointInShape(a, p);
    const TopAbs_State inB = classifyPointInShape(b, p);
    TopAbs_State expected = TopAbs_ON;  // ON = undecided
    if (op == 0) {
        expected = (inA == TopAbs_IN || inB == TopAbs_IN) ? TopAbs_IN
                   : (inA == TopAbs_OUT && inB == TopAbs_OUT) ? TopAbs_OUT : TopAbs_ON;
    } else if (op == 1) {
        expected = inA == TopAbs_OUT ? TopAbs_OUT
                   : (inA == TopAbs_IN && inB == TopAbs_IN) ? TopAbs_OUT
                   : (inA == TopAbs_IN && inB == TopAbs_OUT) ? TopAbs_IN : TopAbs_ON;
    } else {
        expected = (inA == TopAbs_OUT || inB == TopAbs_OUT) ? TopAbs_OUT
                   : (inA == TopAbs_IN && inB == TopAbs_IN) ? TopAbs_IN : TopAbs_ON;
    }
    if (expected == TopAbs_ON) {
        return false;
    }
    const TopAbs_State actual = classifyPointInShape(result, p);
    return (expected == TopAbs_IN && actual == TopAbs_OUT) || (expected == TopAbs_OUT && actual == TopAbs_IN);
}

static bool booleanDisagreesInBox(
    int op, const TopoDS_Shape& a, const TopoDS_Shape& b, const TopoDS_Shape& result, const double lo[3],
    const double hi[3], int grid) {
    for (int i = 0; i < grid; ++i) {
        for (int j = 0; j < grid; ++j) {
            for (int k = 0; k < grid; ++k) {
                const double fx = (i + 1.0) / (grid + 1.0);
                const double fy = (j + 1.0) / (grid + 1.0);
                const double fz = (k + 1.0) / (grid + 1.0);
                const gp_Pnt p(lo[0] + fx * (hi[0] - lo[0]), lo[1] + fy * (hi[1] - lo[1]), lo[2] + fz * (hi[2] - lo[2]));
                if (booleanDisagreesAt(op, a, b, result, p)) {
                    return true;
                }
            }
        }
    }
    return false;
}

static double shapeVolume(const TopoDS_Shape& shape) {
    GProp_GProps props;
    BRepGProp::VolumeProperties(shape, props);
    return props.Mass();
}

// Volume bounds every correct boolean satisfies: cut V(A)-V(B) <= V(R) <= V(A); fuse max(V(A),V(B)) <= V(R) <=
// V(A)+V(B); common 0 <= V(R) <= min(V(A),V(B)). Catches a result whose volume changed although the tool is tiny.
static bool booleanViolatesVolumeBounds(
    int op, const TopoDS_Shape& a, const TopoDS_Shape& b, const TopoDS_Shape& result) {
    const double va = shapeVolume(a);
    const double vb = shapeVolume(b);
    const double vr = shapeVolume(result);
    const double tol = kBooleanVolumeTolerance * std::max(va, vb);
    if (op == 0) {
        return vr < std::max(va, vb) - tol || vr > va + vb + tol;
    }
    if (op == 1) {
        return vr < va - vb - tol || vr > va + tol;
    }
    return vr < -tol || vr > std::min(va, vb) + tol;
}

// true when the result contradicts the operands at a sample point. Runs inside g_mutex (shared TShapes).
// Samples the box of the smaller operand and the common part of both boxes (the region where a cut or common
// differs from the body; for a tool centred on a body corner that is only an eighth of the tool box).
// A sample disagreement only counts when the tiny operand left no face in the result at all (a correct cut or fuse
// shows the tool's faces as walls of the notch or hole): the point classifier alone is not reliable on very thin,
// long features (a 1e-4 hole through a 1000 body is correct but classified wrongly at some points).
static bool anyFaceSurvives(BRepAlgoAPI_BooleanOperation& algo, const TopoDS_Shape& source, const TopoDS_Shape& result) {
    TopTools_IndexedMapOfShape resultFaces;
    TopExp::MapShapes(result, TopAbs_FACE, resultFaces);
    TopTools_IndexedMapOfShape sourceFaces;
    TopExp::MapShapes(source, TopAbs_FACE, sourceFaces);
    for (int i = 1; i <= sourceFaces.Extent(); ++i) {
        const TopoDS_Shape& face = sourceFaces(i);
        if (resultFaces.Contains(face)) {
            return true;
        }
        for (TopTools_ListOfShape::Iterator it(algo.Modified(face)); it.More(); it.Next()) {
            if (resultFaces.Contains(it.Value())) {
                return true;
            }
        }
    }
    return false;
}

static bool booleanResultContradictsOperands(
    BRepAlgoAPI_BooleanOperation& algo, int op, const TopoDS_Shape& a, const TopoDS_Shape& b,
    const TopoDS_Shape& result) {
    Bnd_Box boxA;
    Bnd_Box boxB;
    const double edgeA = smallestBoxEdge(a, boxA);
    const double edgeB = smallestBoxEdge(b, boxB);
    if (std::min(edgeA, edgeB) >= kBooleanVerifyExtent) {
        return false;  // nothing tiny: not verified (no extra cost, no false alarms on ordinary parts)
    }
    double loA[3], hiA[3], loB[3], hiB[3];
    boxA.Get(loA[0], loA[1], loA[2], hiA[0], hiA[1], hiA[2]);
    boxB.Get(loB[0], loB[1], loB[2], hiB[0], hiB[1], hiB[2]);
    if (booleanViolatesVolumeBounds(op, a, b, result)) {
        return true;
    }
    const bool aSmaller = edgeA <= edgeB;
    if (anyFaceSurvives(algo, aSmaller ? a : b, result)) {
        return false;
    }
    if (booleanDisagreesInBox(op, a, b, result, aSmaller ? loA : loB, aSmaller ? hiA : hiB, kBooleanVerifyGrid)) {
        return true;
    }
    double lo[3], hi[3];
    for (int i = 0; i < 3; ++i) {
        lo[i] = std::max(loA[i], loB[i]);
        hi[i] = std::min(hiA[i], hiB[i]);
        if (!(hi[i] > lo[i])) {
            return false;  // the boxes do not overlap: the operands share no volume
        }
    }
    return booleanDisagreesInBox(op, a, b, result, lo, hi, kBooleanVerifyCommonGrid);
}

static jlong booleanOpImpl(
    JNIEnv* env, jint op, jlong left, jlong right, jobjectArray outHistory,
    const std::vector<DerivedQuery>* queries = nullptr, jobjectArray outMap = nullptr) {
    if (op < 0 || op > 2) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeBooleanOp: op must be 0 (fuse), 1 (cut) or 2 (common), got " + std::to_string(op));
        return 0;
    }
    const char* opName = op == 0 ? "BRepAlgoAPI_Fuse" : (op == 1 ? "BRepAlgoAPI_Cut" : "BRepAlgoAPI_Common");
    try {
        bool foundLeft = false;
        bool foundRight = false;
        bool tooManyFaces = false;
        int offendingFaces = 0;
        bool noSolid = false;
        bool opFailed = false;
        int solids = 0;
        int shells = 0;
        double volume = 0.0;
        SolidCheckResult check;
        std::vector<jint> history;
        std::vector<jint> map;
        bool historyTooLarge = false;
        bool badQuery = false;
        bool inconsistent = false;
        TopoDS_Shape result;
        {
            // BOTH lookups and the whole boolean run in ONE critical section (left == right is
            // therefore harmless: there is exactly one lock acquisition). The work is deliberately
            // NOT moved out of the lock onto copied TopoDS_Shape handles: TShapes are shared and
            // nativeShapeTriangles mutates them (triangulate, then Clean) -- a data race.
            std::lock_guard<std::mutex> lock(g_mutex);
            TopoDS_Shape* a = findShapeLocked(left);
            TopoDS_Shape* b = findShapeLocked(right);
            foundLeft = a != nullptr;
            foundRight = b != nullptr;
            if (foundLeft && foundRight) {
                for (const TopoDS_Shape* operand : {a, b}) {
                    TopTools_IndexedMapOfShape faces;
                    TopExp::MapShapes(*operand, TopAbs_FACE, faces);
                    if (faces.Extent() > kMaxBooleanInputFaces) {
                        tooManyFaces = true;
                        offendingFaces = faces.Extent();
                    }
                    if (countSolids(*operand) < 1) {
                        noSolid = true;
                    }
                }
                if (!tooManyFaces && !noSolid && queries != nullptr) {
                    badQuery = firstBadDerivedQuery(*queries, {a, b}) >= 0;
                }
                if (!tooManyFaces && !noSolid && !badQuery) {
                    std::unique_ptr<BRepAlgoAPI_BooleanOperation> algo;
                    if (op == 0) {
                        algo.reset(new BRepAlgoAPI_Fuse());
                    } else if (op == 1) {
                        algo.reset(new BRepAlgoAPI_Cut());
                    } else {
                        algo.reset(new BRepAlgoAPI_Common());
                    }
                    TopTools_ListOfShape args;
                    TopTools_ListOfShape tools;
                    args.Append(*a);
                    tools.Append(*b);
                    algo->SetArguments(args);
                    algo->SetTools(tools);
                    algo->SetRunParallel(Standard_False);  // deterministic, no OCCT thread pool inside the JVM
                    algo->Build();
                    if (algo->HasErrors() || !algo->IsDone()) {
                        opFailed = true;
                    } else {
                        // Merge coplanar/co-cylindrical split faces (otherwise a union of two
                        // overlapping boxes keeps split cap faces and wrong face counts).
                        algo->SimplifyResult();
                        result = TopoDS_Shape(algo->Shape());
                        // The result shares untouched TShapes with the registered operands, so
                        // every read of it (counting, volume, BRepCheck) stays inside g_mutex;
                        // only plain values leave the critical section.
                        solids = countSolids(result);
                        if (solids > 0) {
                            GProp_GProps props;
                            BRepGProp::VolumeProperties(result, props);
                            volume = props.Mass();
                        }
                        if (solids == 1) {
                            result = unwrapSingleSolid(result);
                            shells = countShells(result);
                            if (shells == 1 && volume > Precision::Confusion()) {
                                check = runSolidChecks(result);
                                if (check.valid && check.positiveVolume) {
                                    inconsistent = booleanResultContradictsOperands(*algo, op, *a, *b, result);
                                }
                                if (outHistory != nullptr) {
                                    historyTooLarge = !encodeEdgeHistory(*algo, {a, b}, result, history);
                                }
                                // After SimplifyResult() and unwrapping: Generated() reflects the merged history (ADR-0034).
                                if (queries != nullptr && !historyTooLarge) {
                                    historyTooLarge = !encodeDerivedGeneration(*algo, {a, b}, result, *queries, map);
                                }
                            }
                        }
                    }
                }
            }
        }  // g_mutex released here

        if (!foundLeft || !foundRight) {
            throwUnknownHandle(env, foundLeft ? right : left);
            return 0;
        }
        if (tooManyFaces) {
            throwJava(
                env, "java/lang/IllegalArgumentException",
                "nativeBooleanOp: operand has " + std::to_string(offendingFaces) + " faces, exceeding the limit of " +
                    std::to_string(kMaxBooleanInputFaces));
            return 0;
        }
        if (noSolid) {
            throwJava(env, "java/lang/IllegalArgumentException", "nativeBooleanOp: every operand must contain a solid");
            return 0;
        }
        if (badQuery) {
            throwJava(
                env, "java/lang/IllegalArgumentException",
                "nativeBooleanOp: a derived query refers to a sub-shape that does not exist in its operand");
            return 0;
        }
        if (opFailed) {
            throwJava(env, "java/lang/IllegalStateException", std::string(opName) + " failed");
            return 0;
        }
        if (solids == 0 || !(volume > Precision::Confusion())) {
            throwJava(
                env, "dev/kstep/geometry/OcctEmptyResultException",
                std::string(opName) + " produced an empty result (no solid volume remains)");
            return 0;
        }
        if (solids > 1) {
            throwJava(
                env, "java/lang/IllegalStateException",
                std::string(opName) + ": result has " + std::to_string(solids) +
                    " disjoint solids; multi-body results are not supported yet");
            return 0;
        }
        if (shells > 1) {
            throwJava(
                env, "java/lang/IllegalStateException",
                std::string(opName) + ": result has an internal void (" + std::to_string(shells) +
                    " shells in one solid); internal voids are not supported yet");
            return 0;
        }
        if (!check.valid) {
            throwJava(
                env, "java/lang/IllegalStateException",
                "nativeBooleanOp: resulting solid failed OCCT's own validity check");
            return 0;
        }
        if (!check.positiveVolume) {
            throwJava(env, "java/lang/IllegalStateException", "nativeBooleanOp: resulting solid has zero volume");
            return 0;
        }
        if (inconsistent) {
            throwJava(
                env, "java/lang/IllegalStateException",
                std::string(opName) +
                    ": the result contradicts the operands (volume bounds or a sample point) with an operand smaller than " +
                    std::to_string(kBooleanVerifyExtent) +
                    "; the tiny feature was lost below the modelling tolerance, so the result would be silently wrong");
            return 0;
        }
        if (historyTooLarge) {
            throwJava(env, "java/lang/IllegalArgumentException", "nativeBooleanOp: edge history exceeds the size limit");
            return 0;
        }
        if (outHistory != nullptr && !publishHistory(env, outHistory, history)) {
            return 0;
        }
        if (outMap != nullptr && !publishHistory(env, outMap, map)) {
            return 0;
        }
        return registerShape(std::move(result));
    } catch (const Standard_Failure& e) {
        throwJava(
            env, "java/lang/IllegalStateException", std::string("OCCT error in boolean operation: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error in boolean operation: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error in boolean operation");
    }
    return 0;
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeBooleanOp(JNIEnv* env, jobject /*self*/, jint op, jlong left, jlong right) {
    return booleanOpImpl(env, op, left, right, nullptr);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeBooleanOpTracked(
    JNIEnv* env, jobject /*self*/, jint op, jlong left, jlong right, jobjectArray outHistory) {
    if (!checkHistoryHolder(env, outHistory, "nativeBooleanOpTracked")) {
        return 0;
    }
    return booleanOpImpl(env, op, left, right, outHistory);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeBooleanOpNamed(
    JNIEnv* env, jobject /*self*/, jint op, jlong left, jlong right, jintArray queries, jobjectArray outHistory,
    jobjectArray outMap) {
    if (!checkHistoryHolder(env, outHistory, "nativeBooleanOpNamed") ||
        !checkHistoryHolder(env, outMap, "nativeBooleanOpNamed")) {
        return 0;
    }
    std::vector<DerivedQuery> parsed;
    if (!readDerivedQueries(env, queries, 2, "nativeBooleanOpNamed", parsed)) {
        return 0;
    }
    return booleanOpImpl(env, op, left, right, outHistory, &parsed, outMap);
}

// `line` == nullptr: the coordinate axis `axis` (0 = X, 1 = Y); otherwise the arbitrary line (ADR-0107), `axis` ignored.
static jlong revolveProfileImpl(
    JNIEnv* env, jdoubleArray profileXy, jdouble angleDeg, jint axis, const RevolveLine2d* line,
    const NamingQuery* query, jobjectArray outMap) {
    const std::string fn = line != nullptr ? "nativeRevolveProfileLine" : "nativeRevolveProfile";
    std::vector<double> xy;
    if (!readProfileXy(env, profileXy, kMaxRevolveProfilePoints, fn.c_str(), xy)) {
        return 0;
    }
    if (!std::isfinite(angleDeg) || angleDeg < kMinRevolveAngleDeg || angleDeg > kMaxRevolveAngleDeg) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            fn + ": angle must be finite and within [" + std::to_string(kMinRevolveAngleDeg) + ", " +
                std::to_string(kMaxRevolveAngleDeg) + "] degrees, got " + std::to_string(angleDeg));
        return 0;
    }
    if (line == nullptr && axis != 0 && axis != 1) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeRevolveProfile: axis must be 0 (X) or 1 (Y), got " + std::to_string(axis));
        return 0;
    }
    // The whole profile must lie on ONE side of the rotation axis (points on the axis are fine):
    // crossing it would sweep the profile through itself and produce a self-penetrating solid.
    // Y axis -> the discriminating coordinate is x; X axis -> y.
    const size_t offset = axis == 1 ? 0 : 1;
    bool anyPositive = false;
    bool anyNegative = false;
    for (size_t i = 0; line == nullptr && i + 1 < xy.size(); i += 2) {
        double c = xy[i + offset];
        if (c > 0.0) anyPositive = true;
        if (c < 0.0) anyNegative = true;
    }
    if (anyPositive && anyNegative) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            std::string("nativeRevolveProfile: profile crosses the rotation axis (all ") + (axis == 1 ? "x" : "y") +
                " coordinates must have the same sign)");
        return 0;
    }
    if (line != nullptr) {
        std::vector<std::pair<double, double>> points;
        for (size_t i = 0; i + 1 < xy.size(); i += 2) points.emplace_back(xy[i], xy[i + 1]);
        if (!checkLineSides(env, *line, points, fn, "profile")) {
            return 0;
        }
    }

    try {
        TopoDS_Face face;
        if (!buildProfileFace(env, xy, fn.c_str(), face)) {
            return 0;
        }
        TopoDS_Shape result;
        std::vector<jint> map;
        const gp_Ax1 rotationAxis =
            line != nullptr ? toAx1(*line) : gp_Ax1(gp::Origin(), axis == 1 ? gp::DY() : gp::DX());
        if (!buildSweep(env, face, true, 0.0, angleDeg, rotationAxis, query, result, map)) {
            return 0;
        }
        // A degenerate profile is an input error (like extrude), hence IllegalArgumentException.
        if (!postCheckSolid(env, result, fn.c_str(), "java/lang/IllegalArgumentException")) {
            return 0;
        }
        if (outMap != nullptr && !publishHistory(env, outMap, map)) {
            return 0;
        }
        return registerShape(std::move(result));
    } catch (const Standard_Failure& e) {
        throwJava(
            env, "java/lang/IllegalStateException", std::string("OCCT error revolving profile: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error revolving profile: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error revolving profile");
    }
    return 0;
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeRevolveProfile(
    JNIEnv* env, jobject /*self*/, jdoubleArray profileXy, jdouble angleDeg, jint axis) {
    return revolveProfileImpl(env, profileXy, angleDeg, axis, nullptr, nullptr, nullptr);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeRevolveProfileNamed(
    JNIEnv* env, jobject /*self*/, jdoubleArray profileXy, jdouble angleDeg, jint axis, jdoubleArray vertexXy,
    jdoubleArray segQuery, jobjectArray outMap) {
    if (!checkHistoryHolder(env, outMap, "nativeRevolveProfileNamed")) {
        return 0;
    }
    NamingQuery query;
    if (!readNamingQuery(env, vertexXy, segQuery, "nativeRevolveProfileNamed", query)) {
        return 0;
    }
    return revolveProfileImpl(env, profileXy, angleDeg, axis, nullptr, &query, outMap);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeRevolveProfileLine(
    JNIEnv* env, jobject /*self*/, jdoubleArray profileXy, jdouble angleDeg, jdouble ox, jdouble oy, jdouble dx,
    jdouble dy) {
    RevolveLine2d line;
    if (!readRevolveLine(env, ox, oy, dx, dy, "nativeRevolveProfileLine", line)) {
        return 0;
    }
    return revolveProfileImpl(env, profileXy, angleDeg, 0, &line, nullptr, nullptr);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeRevolveProfileLineNamed(
    JNIEnv* env, jobject /*self*/, jdoubleArray profileXy, jdouble angleDeg, jdouble ox, jdouble oy, jdouble dx,
    jdouble dy, jdoubleArray vertexXy, jdoubleArray segQuery, jobjectArray outMap) {
    if (!checkHistoryHolder(env, outMap, "nativeRevolveProfileLineNamed")) {
        return 0;
    }
    NamingQuery query;
    if (!readNamingQuery(env, vertexXy, segQuery, "nativeRevolveProfileLineNamed", query)) {
        return 0;
    }
    RevolveLine2d line;
    if (!readRevolveLine(env, ox, oy, dx, dy, "nativeRevolveProfileLineNamed", line)) {
        return 0;
    }
    return revolveProfileImpl(env, profileXy, angleDeg, 0, &line, &query, outMap);
}

static jlong chamferEdgesImpl(
    JNIEnv* env, jlong handle, jintArray edgeIndices, jdouble distance, jobjectArray outHistory,
    const std::vector<DerivedQuery>* queries = nullptr, jobjectArray outMap = nullptr) {
    if (edgeIndices == nullptr) {
        throwJava(env, "java/lang/NullPointerException", "nativeChamferEdges: edgeIndices must not be null");
        return 0;
    }
    jsize indexCount = env->GetArrayLength(edgeIndices);
    if (indexCount < 1 || indexCount > kMaxChamferEdges) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeChamferEdges: edgeIndices must have between 1 and " + std::to_string(kMaxChamferEdges) +
                " entries, got " + std::to_string(indexCount));
        return 0;
    }
    if (!std::isfinite(distance) || distance < kMinChamferDistance || distance > kMaxChamferDistance) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeChamferEdges: distance must be finite and within [" + std::to_string(kMinChamferDistance) + ", " +
                std::to_string(kMaxChamferDistance) + "], got " + std::to_string(distance));
        return 0;
    }
    IntArrayGuard guard(env, edgeIndices);
    const jint* indices = guard.elements();
    if (indices == nullptr) {
        return 0;  // OutOfMemoryError already pending
    }

    try {
        bool found = false;
        bool tooManyFaces = false;
        int faceCount = 0;
        bool badIndex = false;
        jint offendingIndex = 0;
        int edgeCount = 0;
        bool built = false;
        SolidCheckResult check;
        std::vector<jint> history;
        std::vector<jint> map;
        bool historyTooLarge = false;
        bool badQuery = false;
        TopoDS_Shape result;
        {
            std::lock_guard<std::mutex> lock(g_mutex);
            TopoDS_Shape* shape = findShapeLocked(handle);
            if (shape != nullptr) {
                found = true;
                TopTools_IndexedMapOfShape faces;
                TopExp::MapShapes(*shape, TopAbs_FACE, faces);
                faceCount = faces.Extent();
                if (faceCount > kMaxChamferInputFaces) {
                    tooManyFaces = true;
                } else {
                    TopTools_IndexedMapOfShape edges;
                    TopExp::MapShapes(*shape, TopAbs_EDGE, edges);
                    edgeCount = edges.Extent();
                    for (jsize i = 0; i < indexCount && !badIndex; ++i) {
                        if (indices[i] < 0 || indices[i] >= edgeCount) {
                            badIndex = true;
                            offendingIndex = indices[i];
                        }
                    }
                    if (!badIndex && queries != nullptr) {
                        badQuery = firstBadDerivedQuery(*queries, {shape}) >= 0;
                    }
                    if (!badIndex && !badQuery) {
                        const TopoDS_Shape operand = blendOperand(*shape);
                        BRepFilletAPI_MakeChamfer chamferMaker(operand);
                        for (jsize i = 0; i < indexCount; ++i) {
                            chamferMaker.Add(distance, TopoDS::Edge(edges(static_cast<int>(indices[i] + 1))));
                        }
                        chamferMaker.Build();
                        if (chamferMaker.IsDone()) {
                            result = TopoDS_Shape(chamferMaker.Shape());
                            built = true;
                            // Shares TShapes with the registered operand: check under g_mutex.
                            check = runSolidChecks(result);
                            if (outHistory != nullptr) {
                                historyTooLarge = !encodeEdgeHistory(chamferMaker, {&operand}, result, history);
                            }
                            if (queries != nullptr && !historyTooLarge) {
                                historyTooLarge = !encodeDerivedGeneration(chamferMaker, {&operand}, result, *queries, map);
                            }
                        }
                    }
                }
            }
        }  // g_mutex released here

        if (!found) {
            throwUnknownHandle(env, handle);
            return 0;
        }
        if (tooManyFaces) {
            throwJava(
                env, "java/lang/IllegalArgumentException",
                "nativeChamferEdges: input shape has " + std::to_string(faceCount) + " faces, exceeding the limit of " +
                    std::to_string(kMaxChamferInputFaces));
            return 0;
        }
        if (badIndex) {
            throwJava(
                env, "java/lang/IllegalArgumentException",
                "nativeChamferEdges: edge index " + std::to_string(offendingIndex) + " is out of range for a shape with " +
                    std::to_string(edgeCount) + " edges");
            return 0;
        }
        if (badQuery) {
            throwJava(
                env, "java/lang/IllegalArgumentException",
                "nativeChamferEdges: a derived query refers to a sub-shape that does not exist in the operand");
            return 0;
        }
        if (!built) {
            throwJava(
                env, "java/lang/IllegalStateException",
                "BRepFilletAPI_MakeChamfer did not complete (distance too large for the local geometry?)");
            return 0;
        }
        if (!check.valid) {
            throwJava(
                env, "java/lang/IllegalStateException",
                "nativeChamferEdges: resulting solid failed OCCT's own validity check");
            return 0;
        }
        if (!check.positiveVolume) {
            throwJava(env, "java/lang/IllegalStateException", "nativeChamferEdges: resulting solid has zero volume");
            return 0;
        }
        if (historyTooLarge) {
            throwJava(env, "java/lang/IllegalArgumentException", "nativeChamferEdges: edge history exceeds the size limit");
            return 0;
        }
        if (outHistory != nullptr && !publishHistory(env, outHistory, history)) {
            return 0;
        }
        if (outMap != nullptr && !publishHistory(env, outMap, map)) {
            return 0;
        }
        return registerShape(std::move(result));
    } catch (const Standard_Failure& e) {
        throwJava(
            env, "java/lang/IllegalStateException", std::string("OCCT error building chamfer: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error building chamfer: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error building chamfer");
    }
    return 0;
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeChamferEdges(
    JNIEnv* env, jobject /*self*/, jlong handle, jintArray edgeIndices, jdouble distance) {
    return chamferEdgesImpl(env, handle, edgeIndices, distance, nullptr);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeChamferEdgesTracked(
    JNIEnv* env, jobject /*self*/, jlong handle, jintArray edgeIndices, jdouble distance, jobjectArray outHistory) {
    if (!checkHistoryHolder(env, outHistory, "nativeChamferEdgesTracked")) {
        return 0;
    }
    return chamferEdgesImpl(env, handle, edgeIndices, distance, outHistory);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeChamferEdgesNamed(
    JNIEnv* env, jobject /*self*/, jlong handle, jintArray edgeIndices, jdouble distance, jintArray queries,
    jobjectArray outHistory, jobjectArray outMap) {
    if (!checkHistoryHolder(env, outHistory, "nativeChamferEdgesNamed") ||
        !checkHistoryHolder(env, outMap, "nativeChamferEdgesNamed")) {
        return 0;
    }
    std::vector<DerivedQuery> parsed;
    if (!readDerivedQueries(env, queries, 1, "nativeChamferEdgesNamed", parsed)) {
        return 0;
    }
    return chamferEdgesImpl(env, handle, edgeIndices, distance, outHistory, &parsed, outMap);
}

// ------------------------------------------------------------------------------------------
// Viewer-Welle 1: OCCT triangulation. See docs/adr/ADR-0010-occt-triangulation-and-viewer.adoc
// for the design rationale, the DoS measurements behind kMaxTriangles, and the two classic OCCT
// pitfalls (REVERSED-face winding, TopLoc_Location transforms) this function's regression tests
// specifically prove it avoids. Extended with smooth per-vertex normals in a later wave -- see
// docs/adr/ADR-0018-smooth-vertex-normals.adoc for the header-prefixed return layout, the
// BRepLib_ToolTriangulatedShape::ComputeNormals pass, and why REVERSED faces need their computed
// normal negated (empirically verified: ComputeNormals ignores TopAbs_REVERSED entirely).
// ------------------------------------------------------------------------------------------

// `faceCountsOut` (Welle G11, ADR-0119): when non-null, the per-face triangle counts of THIS meshing run are
// recorded (index i = TopExp::MapShapes(FACE) position i+1, i.e. OcctShape.faces[i].index) and the result uses the
// header layout [N, F, 9N positions, (9N normals), F counts]. nullptr keeps the historic layout byte-identical.
static jdoubleArray
shapeTrianglesImpl(
    JNIEnv* env,
    jlong handle,
    double requestedTolerance,
    std::vector<double>* faceCountsOut = nullptr,
    double angularDeflection = kMeshAngularDeflection) {
    try {
        // Welle AB (ADR-0049): a requested chordal tolerance is validated BEFORE any OCCT object is
        // created (hostile values abort the process on some OCCT builds). 0.0 = automatic.
        if (requestedTolerance != 0.0 && !(requestedTolerance > 0.0 && std::isfinite(requestedTolerance))) {
            throwJava(
                env,
                "java/lang/IllegalArgumentException",
                "nativeShapeTrianglesWithTolerance: tolerance must be finite and > 0");
            return nullptr;
        }
        bool found = false;
        bool tooManyTriangles = false;
        bool meshingIncomplete = false;
        int totalFaces = 0;
        int unmeshedFaces = 0;
        long long triangleCount = 0;
        std::vector<double> coords;
        // Non-empty only when EVERY non-null triangulation in this shape carries per-vertex
        // normals after the ComputeNormals pass below -- all-or-nothing, never partially filled.
        // See docs/adr/ADR-0018-smooth-vertex-normals.adoc's Decision.
        std::vector<double> normals;
        {
            // Lookup AND every OCCT call that dereferences `shape` happen inside this one
            // critical section, exactly like every other reader in this file -- see the
            // use-after-free note on g_mutex's declaration above.
            std::lock_guard<std::mutex> lock(g_mutex);
            TopoDS_Shape* shape = findShapeLocked(handle);
            if (shape != nullptr) {
                found = true;

                // Registers BRepTools::Clean(*shape) to run when this scope exits (success,
                // early "no faces" return, or a Standard_Failure unwind alike) -- see the class
                // KDoc above. Constructed BEFORE meshing, still under g_mutex, so the cleanup
                // itself runs against the same shape under the same lock that protects every
                // other reader/writer of it. No registerShape() call anywhere in this function
                // -- nativeShapeTriangles produces no new shape, so the self-deadlock trap
                // ADR-0008 documents for registerShape-inside-the-critical-section simply does
                // not apply here; noted so a future edit does not add one inside this block.
                TriangulationCleanupGuard cleanup(shape);

                Bnd_Box box;
                BRepBndLib::Add(*shape, box, Standard_True);
                if (!box.IsVoid()) {
                    double xMin = 0.0, yMin = 0.0, zMin = 0.0, xMax = 0.0, yMax = 0.0, zMax = 0.0;
                    box.Get(xMin, yMin, zMin, xMax, yMax, zMax);
                    double dx = xMax - xMin;
                    double dy = yMax - yMin;
                    double dz = zMax - zMin;
                    double diagonal = std::sqrt(dx * dx + dy * dy + dz * dz);
                    double deflection = diagonal * kMeshDeflectionFactor;
                    if (deflection < kMinMeshDeflection) {
                        deflection = kMinMeshDeflection;
                    } else if (deflection > kMaxMeshDeflection) {
                        deflection = kMaxMeshDeflection;
                    }
                    if (requestedTolerance > 0.0) {
                        // Bounded: never finer than diagonal * kMinRelativeDeflection, never coarser
                        // than kMaxMeshDeflection (memory/time DoS bound relative to the part).
                        double lower = diagonal * kMinRelativeDeflection;
                        if (lower < kMinMeshDeflection) {
                            lower = kMinMeshDeflection;
                        }
                        deflection = requestedTolerance;
                        if (deflection < lower) {
                            deflection = lower;
                        } else if (deflection > kMaxMeshDeflection) {
                            deflection = kMaxMeshDeflection;
                        }
                    }

                    // isRelative=false, isInParallel=false -- deterministic, reproducible
                    // triangle counts (see nativeShapeTriangles's Kotlin-side KDoc and T-8's
                    // "two consecutive calls produce identical output" regression test).
                    BRepMesh_IncrementalMesh mesher(*shape, deflection, Standard_False, angularDeflection, Standard_False);
                    // IsDone()==false means the algorithm did not complete for (at least) one
                    // face -- surfaced below as meshingIncomplete, same "check status, don't just
                    // trust Shape()/the output" rule this file already applies to every other OCCT
                    // *Maker (BRepBuilderAPI_MakePolygon/MakeFace, BRepPrimAPI_MakePrism,
                    // BRepFilletAPI_MakeFillet, all above). Left unchecked, a face that fails to
                    // mesh has BRep_Tool::Triangulation(...) return IsNull() below and is silently
                    // `continue`d past -- a "holey" triangle soup returned as if it were a complete,
                    // valid result, with no exception anywhere.
                    bool meshDone = mesher.IsDone();

                    TopTools_IndexedMapOfShape faces;
                    // TopExp::MapShapes, never TopExp_Explorer -- see nativeShapeCounts's
                    // identical rationale above (a shared face visited twice would double-count
                    // its triangles and corrupt the signed-volume regression tests).
                    TopExp::MapShapes(*shape, TopAbs_FACE, faces);
                    totalFaces = faces.Extent();
                    if (faceCountsOut != nullptr) {
                        faceCountsOut->assign(static_cast<size_t>(totalFaces), 0.0);
                    }

                    // Pass 1: count only, so kMaxTriangles is enforced BEFORE any coordinate is
                    // extracted and BEFORE `coords` is sized. Also tallies unmeshedFaces (a face
                    // whose triangulation is null despite the shape having faces at all) --
                    // together with `meshDone`, this is what meshingIncomplete below is built
                    // from, so a partially-failed mesh fails loudly instead of returning silently
                    // corrupt data.
                    for (int i = 1; i <= faces.Extent() && !tooManyTriangles; ++i) {
                        const TopoDS_Face& face = TopoDS::Face(faces(i));
                        TopLoc_Location loc;
                        const auto& tri = BRep_Tool::Triangulation(face, loc);
                        if (tri.IsNull()) {
                            ++unmeshedFaces;
                            continue;
                        }
                        triangleCount += tri->NbTriangles();
                        if (triangleCount > kMaxTriangles) {
                            tooManyTriangles = true;
                        }
                    }
                    // Gated on totalFaces > 0: a shape with zero faces at all (a wire/edge/vertex
                    // compound) is the pre-existing "empty result is valid, non-exceptional" case
                    // documented below -- meshDone can reasonably be false for a face-less shape
                    // with nothing to mesh, and that must NOT be reinterpreted as a failure.
                    meshingIncomplete = totalFaces > 0 && (!meshDone || unmeshedFaces > 0);

                    // Normal-computation pass: runs BEFORE extraction, over the same faces map,
                    // so allFacesHaveNormals is fully decided before a single coordinate or
                    // normal is written -- same "decide first, extract second" shape as the
                    // counting pass above. Skipped entirely when the shape is already going to be
                    // rejected (tooManyTriangles) or has no triangles at all -- no point paying
                    // for ComputeNormals in either case. One Poly_Connect instance reused across
                    // every face via the 3-argument ComputeNormals overload -- the 2-argument
                    // convenience overload would construct a fresh Poly_Connect per face, avoidable
                    // allocation overhead at up to kMaxTriangles triangles. See
                    // docs/adr/ADR-0018-smooth-vertex-normals.adoc.
                    bool allFacesHaveNormals = false;
                    if (!tooManyTriangles && triangleCount > 0) {
                        allFacesHaveNormals = true;
                        Poly_Connect polyConnect;
                        for (int i = 1; i <= faces.Extent(); ++i) {
                            const TopoDS_Face& face = TopoDS::Face(faces(i));
                            TopLoc_Location loc;
                            const auto& tri = BRep_Tool::Triangulation(face, loc);
                            if (tri.IsNull()) {
                                continue;
                            }
                            if (!tri->HasNormals()) {
                                // ComputeNormals derives normals from UV coordinates + the
                                // face's underlying surface -- undocumented without UV nodes, so
                                // this guard makes the (empirically always-true, see the ADR's
                                // Measurements table) precondition explicit rather than implicit.
                                if (tri->HasUVNodes()) {
                                    BRepLib_ToolTriangulatedShape::ComputeNormals(face, tri, polyConnect);
                                }
                            }
                            if (!tri->HasNormals()) {
                                allFacesHaveNormals = false;
                            }
                        }
                    }

                    if (!tooManyTriangles && triangleCount > 0) {
                        coords.reserve(static_cast<size_t>(triangleCount) * 9);
                        if (allFacesHaveNormals) {
                            normals.reserve(static_cast<size_t>(triangleCount) * 9);
                        }
                        for (int i = 1; i <= faces.Extent(); ++i) {
                            const TopoDS_Face& face = TopoDS::Face(faces(i));
                            TopLoc_Location loc;
                            const auto& tri = BRep_Tool::Triangulation(face, loc);
                            if (tri.IsNull()) {
                                continue;
                            }
                            const gp_Trsf& trsf = loc.Transformation();
                            bool identity = loc.IsIdentity();
                            const size_t coordsBeforeFace = coords.size();
                            // REVERSED faces must have their winding flipped, or the resulting
                            // normal points inward -- see this function's KDoc and ADR-0010's
                            // measured -8000-vs-24000 regression case.
                            bool reversed = (face.Orientation() == TopAbs_REVERSED);
                            for (int t = 1; t <= tri->NbTriangles(); ++t) {
                                int n1 = 0, n2 = 0, n3 = 0;
                                tri->Triangle(t).Get(n1, n2, n3);
                                if (reversed) {
                                    std::swap(n2, n3);
                                }
                                gp_Pnt p1 = tri->Node(n1);
                                gp_Pnt p2 = tri->Node(n2);
                                gp_Pnt p3 = tri->Node(n3);
                                if (!identity) {
                                    p1.Transform(trsf);
                                    p2.Transform(trsf);
                                    p3.Transform(trsf);
                                }
                                if (allFacesHaveNormals) {
                                    // Fallback face normal, computed lazily (only if a degenerate
                                    // per-vertex normal is actually encountered below) from the
                                    // ALREADY-TRANSFORMED positions, so it is consistent with what
                                    // this same function already writes into `coords`.
                                    gp_Vec fallbackFaceNormal;
                                    bool fallbackComputed = false;
                                    int nodeIndices[3] = {n1, n2, n3};
                                    for (int corner = 0; corner < 3; ++corner) {
                                        gp_Vec3f raw;
                                        tri->Normal(nodeIndices[corner], raw);
                                        gp_Vec v(static_cast<double>(raw.x()), static_cast<double>(raw.y()),
                                                 static_cast<double>(raw.z()));
                                        // ComputeNormals derives the surface normal from the
                                        // face's underlying geometry and ignores TopAbs_REVERSED
                                        // entirely -- empirically verified (see the ADR's
                                        // Measurements table: a REVERSED and a FORWARD box face
                                        // produce IDENTICAL raw normals). Without this negation,
                                        // half of a closed solid's vertex normals point inward.
                                        if (reversed) {
                                            v.Reverse();
                                        }
                                        if (!identity) {
                                            v.Transform(trsf); // rotation/scale only -- gp_Vec::Transform
                                                                // never applies trsf's translation part.
                                        }
                                        double len = v.Magnitude();
                                        if (len > kMinNormalLength) {
                                            v.Divide(len);
                                        } else {
                                            if (!fallbackComputed) {
                                                gp_Vec u12(p1, p2);
                                                gp_Vec u13(p1, p3);
                                                fallbackFaceNormal = u12.Crossed(u13);
                                                double faceLen = fallbackFaceNormal.Magnitude();
                                                if (faceLen > kMinNormalLength) {
                                                    fallbackFaceNormal.Divide(faceLen);
                                                }
                                                fallbackComputed = true;
                                            }
                                            v = fallbackFaceNormal;
                                        }
                                        normals.push_back(v.X());
                                        normals.push_back(v.Y());
                                        normals.push_back(v.Z());
                                    }
                                }
                                coords.push_back(p1.X());
                                coords.push_back(p1.Y());
                                coords.push_back(p1.Z());
                                coords.push_back(p2.X());
                                coords.push_back(p2.Y());
                                coords.push_back(p2.Z());
                                coords.push_back(p3.X());
                                coords.push_back(p3.Y());
                                coords.push_back(p3.Z());
                            }
                            if (faceCountsOut != nullptr) {
                                (*faceCountsOut)[static_cast<size_t>(i - 1)] =
                                    static_cast<double>((coords.size() - coordsBeforeFace) / 9);
                            }
                        }
                    }
                }
                // TriangulationCleanupGuard::~TriangulationCleanupGuard runs here (end of scope,
                // still under g_mutex), discarding the triangulation this block just extracted
                // coordinates from.
            }
        }  // g_mutex released here

        // Every throwJava() call below runs OUTSIDE the lock -- see throwUnknownHandle()'s own
        // comment above for the identical FindClass-can-run-arbitrary-Java-code rationale.
        if (!found) {
            throwUnknownHandle(env, handle);
            return nullptr;
        }
        if (tooManyTriangles) {
            throwJava(
                env,
                "java/lang/IllegalArgumentException",
                "nativeShapeTriangles: shape triangulates to more than " + std::to_string(kMaxTriangles) +
                    " triangles (got at least " + std::to_string(triangleCount) + ")");
            return nullptr;
        }
        if (meshingIncomplete) {
            // IllegalStateException, not OcctGeometryException's usual RuntimeException wrapping
            // on the Kotlin side -- mirrors BRepPrimAPI_MakePrism's/BRepFilletAPI_MakeFillet's
            // identical "did not complete" IllegalStateException above, both of which are also
            // reached only via the general RuntimeException catch in OcctShape.triangulate() (this
            // is NOT the tooManyTriangles DoS guard, so it deliberately does not reuse
            // IllegalArgumentException -- see that function's ordering comment for why the
            // distinction matters).
            throwJava(
                env,
                "java/lang/IllegalStateException",
                "nativeShapeTriangles: BRepMesh_IncrementalMesh did not fully triangulate the shape (" +
                    std::to_string(unmeshedFaces) + " of " + std::to_string(totalFaces) +
                    " face(s) have no triangulation) -- refusing to return a partial triangle mesh");
            return nullptr;
        }

        // Header-prefixed layout: result[0] = triangleCount (exact as a double -- triangleCount
        // is bounded by kMaxTriangles, far below 2^53), followed by the 9*triangleCount position
        // doubles (unchanged order/content), followed by 9*triangleCount normal doubles IF
        // `normals` is non-empty. Without this header element, a caller cannot distinguish "no
        // normals, N triangles" from "normals present, N/2 triangles" for any even N -- both
        // encode to the same array length 9*N. See docs/adr/ADR-0018-smooth-vertex-normals.adoc's
        // Decision for the full rationale (this replaces the pre-Welle header-less
        // length-9*triangleCount layout). An empty array's worth of geometry (0 triangles, e.g. a
        // shape with no faces) is still a valid, non-exceptional result -- it now carries just the
        // one header element instead of zero elements total.
        const bool withFaceCounts = faceCountsOut != nullptr;
        // withFaceCounts layout (Welle G11): [N, F, 9N positions, (9N normals), F counts]; the second header element F
        // makes the length unambiguous (2 + 9N + F vs 2 + 18N + F). Without face counts: unchanged [N, positions, normals].
        const size_t headerLength = withFaceCounts ? 2 : 1;
        const size_t countsLength = withFaceCounts ? faceCountsOut->size() : 0;
        size_t totalLength = headerLength + coords.size() + normals.size() + countsLength;
        jdoubleArray result = env->NewDoubleArray(static_cast<jsize>(totalLength));
        if (result == nullptr) {
            return nullptr;  // OutOfMemoryError already pending, thrown by the JVM itself
        }
        jdouble header[2] = {static_cast<jdouble>(coords.size() / 9), static_cast<jdouble>(countsLength)};
        env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(headerLength), header);
        if (!coords.empty()) {
            env->SetDoubleArrayRegion(
                result, static_cast<jsize>(headerLength), static_cast<jsize>(coords.size()), coords.data());
        }
        if (!normals.empty()) {
            env->SetDoubleArrayRegion(
                result, static_cast<jsize>(headerLength + coords.size()), static_cast<jsize>(normals.size()),
                normals.data());
        }
        if (countsLength > 0) {
            env->SetDoubleArrayRegion(
                result, static_cast<jsize>(headerLength + coords.size() + normals.size()),
                static_cast<jsize>(countsLength), faceCountsOut->data());
        }
        return result;
    } catch (const Standard_Failure& e) {
        throwJava(
            env,
            "java/lang/IllegalStateException",
            std::string("OCCT error triangulating shape: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(
            env, "java/lang/IllegalStateException", std::string("Native error triangulating shape: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error triangulating shape");
    }
    return nullptr;
}

JNIEXPORT jdoubleArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeShapeTriangles(JNIEnv* env, jobject /*self*/, jlong handle) {
    return shapeTrianglesImpl(env, handle, 0.0);
}

JNIEXPORT jdoubleArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeShapeTrianglesWithTolerance(
    JNIEnv* env, jobject /*self*/, jlong handle, jdouble toleranceMm) {
    if (!(toleranceMm > 0.0 && std::isfinite(toleranceMm))) {
        throwJava(
            env, "java/lang/IllegalArgumentException", "nativeShapeTrianglesWithTolerance: tolerance must be finite and > 0");
        return nullptr;
    }
    return shapeTrianglesImpl(env, handle, toleranceMm);
}

// Welle G11 (ADR-0119): same meshing run as nativeShapeTrianglesWithTolerance, but additionally returns the number of
// triangles each face contributed (index = MapShapes(FACE) position, same as OcctShape.faces[i].index). Tolerance 0.0 =
// automatic; any other value must be finite and > 0.
JNIEXPORT jdoubleArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeShapeTrianglesWithFaceCounts(
    JNIEnv* env, jobject /*self*/, jlong handle, jdouble toleranceMm) {
    if (toleranceMm != 0.0 && !(toleranceMm > 0.0 && std::isfinite(toleranceMm))) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeShapeTrianglesWithFaceCounts: tolerance must be 0 (automatic) or finite and > 0");
        return nullptr;
    }
    std::vector<double> faceCounts;
    return shapeTrianglesImpl(env, handle, toleranceMm, &faceCounts);
}

// ADR-0165: preview variants of the two entry points above. Identical meshing run (same mutex region, same
// TriangulationCleanupGuard, same kMaxTriangles guard, same layouts) but with kPreviewMeshAngularDeflection. The shape
// never keeps the finer triangulation (the guard cleans it), so later export meshing is unaffected. Tolerance 0.0 =
// automatic; any other value must be finite and > 0.
JNIEXPORT jdoubleArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeShapeTrianglesPreview(
    JNIEnv* env, jobject /*self*/, jlong handle, jdouble toleranceMm) {
    if (toleranceMm != 0.0 && !(toleranceMm > 0.0 && std::isfinite(toleranceMm))) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeShapeTrianglesPreview: tolerance must be 0 (automatic) or finite and > 0");
        return nullptr;
    }
    return shapeTrianglesImpl(env, handle, toleranceMm, nullptr, kPreviewMeshAngularDeflection);
}

JNIEXPORT jdoubleArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeShapeTrianglesPreviewWithFaceCounts(
    JNIEnv* env, jobject /*self*/, jlong handle, jdouble toleranceMm) {
    if (toleranceMm != 0.0 && !(toleranceMm > 0.0 && std::isfinite(toleranceMm))) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeShapeTrianglesPreviewWithFaceCounts: tolerance must be 0 (automatic) or finite and > 0");
        return nullptr;
    }
    std::vector<double> faceCounts;
    return shapeTrianglesImpl(env, handle, toleranceMm, &faceCounts, kPreviewMeshAngularDeflection);
}

// ------------------------------------------------------------------------------------------
// ADR-0166 (wave 7a): 2D drawing views with hidden lines. Exact HLR (HLRBRep_Algo + HLRBRep_HLRToShape), one projection
// per requested view axis, sampled into polylines in projector coordinates (x/y of the view plane, z dropped).
//
// Return layout: [viewCount, per view: polylineCount, per polyline: kind (0 = visible, 1 = hidden), pointCount,
// x0, y0, x1, y1, ...]. Every count is exact as a double.
//
// DoS: HLRBRep_Algo::Hide() has no progress callback and no cancellation, so the cost is bounded BEFORE it runs by
// the total face count of all input shapes (min(caller, kMaxDrawingInputFaces)); the output is bounded by the point
// cap, enforced while sampling (early abort). The caller may only lower the native caps.
// ------------------------------------------------------------------------------------------
namespace {
constexpr int kMaxDrawingInputFaces = 2000;
constexpr int kMaxDrawingPoints = 400000;
constexpr int kMaxDrawingViews = 4;
constexpr double kDrawingAxisTolerance = 1e-9;

struct DrawingLimitError {
    std::string message;
};

// Appends all edges of `compound` to `out` as polylines of `kind`. Throws DrawingLimitError past `maxPoints`.
void sampleDrawingEdges(
    const TopoDS_Shape& compound, double kind, double chord, long long maxPoints, long long& pointCount,
    std::vector<double>& out, long long& polylineCount) {
    if (compound.IsNull()) {
        return;
    }
    BRepLib::BuildCurves3d(compound);
    for (TopExp_Explorer ex(compound, TopAbs_EDGE); ex.More(); ex.Next()) {
        const TopoDS_Edge& edge = TopoDS::Edge(ex.Current());
        if (BRep_Tool::Degenerated(edge)) {
            continue;
        }
        BRepAdaptor_Curve curve(edge);
        std::vector<double> pts;
        if (curve.GetType() == GeomAbs_Line) {
            gp_Pnt a = curve.Value(curve.FirstParameter());
            gp_Pnt b = curve.Value(curve.LastParameter());
            pts = {a.X(), a.Y(), b.X(), b.Y()};
        } else {
            GCPnts_TangentialDeflection td(curve, 0.1, chord);
            const int n = td.NbPoints();
            if (n < 2) {
                continue;
            }
            if (pointCount + n > maxPoints) {
                throw DrawingLimitError{"drawing exceeds " + std::to_string(maxPoints) + " projected points"};
            }
            pts.reserve(static_cast<size_t>(n) * 2);
            for (int i = 1; i <= n; ++i) {
                gp_Pnt p = td.Value(i);
                pts.push_back(p.X());
                pts.push_back(p.Y());
            }
        }
        const long long n = static_cast<long long>(pts.size() / 2);
        if (pointCount + n > maxPoints) {
            throw DrawingLimitError{"drawing exceeds " + std::to_string(maxPoints) + " projected points"};
        }
        for (double v : pts) {
            if (!std::isfinite(v)) {
                throw std::runtime_error("non-finite coordinate in projected edge");
            }
        }
        pointCount += n;
        ++polylineCount;
        out.push_back(kind);
        out.push_back(static_cast<double>(n));
        out.insert(out.end(), pts.begin(), pts.end());
    }
}
}  // namespace

JNIEXPORT jdoubleArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeHiddenLineViews(
    JNIEnv* env, jobject /*self*/, jlongArray handles, jdoubleArray viewAxes, jdouble chordToleranceMm,
    jint maxInputFaces, jint maxPoints) {
    if (handles == nullptr || viewAxes == nullptr) {
        throwJava(env, "java/lang/NullPointerException", "nativeHiddenLineViews: handles and viewAxes must not be null");
        return nullptr;
    }
    const jsize handleCount = env->GetArrayLength(handles);
    const jsize axisLen = env->GetArrayLength(viewAxes);
    if (handleCount < 1 || handleCount > 1024) {
        throwJava(env, "java/lang/IllegalArgumentException", "nativeHiddenLineViews: need 1..1024 shape handles");
        return nullptr;
    }
    if (axisLen < 6 || axisLen % 6 != 0 || axisLen / 6 > kMaxDrawingViews) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeHiddenLineViews: viewAxes must hold 6 doubles per view, 1.." + std::to_string(kMaxDrawingViews) +
                " views");
        return nullptr;
    }
    if (!std::isfinite(chordToleranceMm) || chordToleranceMm <= 0.0) {
        throwJava(env, "java/lang/IllegalArgumentException", "nativeHiddenLineViews: chord tolerance must be finite and > 0");
        return nullptr;
    }
    if (maxInputFaces < 1 || maxPoints < 1) {
        throwJava(env, "java/lang/IllegalArgumentException", "nativeHiddenLineViews: caps must be >= 1");
        return nullptr;
    }
    const double chord = std::min(1.0, std::max(1e-3, static_cast<double>(chordToleranceMm)));
    const int faceCap = std::min(static_cast<int>(maxInputFaces), kMaxDrawingInputFaces);
    const long long pointCap = std::min(static_cast<int>(maxPoints), kMaxDrawingPoints);
    const int viewCount = axisLen / 6;

    std::vector<jlong> handleValues(static_cast<size_t>(handleCount));
    env->GetLongArrayRegion(handles, 0, handleCount, handleValues.data());
    std::vector<double> axes(static_cast<size_t>(axisLen));
    env->GetDoubleArrayRegion(viewAxes, 0, axisLen, axes.data());
    if (env->ExceptionCheck()) {
        return nullptr;
    }
    for (int v = 0; v < viewCount; ++v) {
        const double* a = axes.data() + v * 6;
        for (int i = 0; i < 6; ++i) {
            if (!std::isfinite(a[i])) {
                throwJava(env, "java/lang/IllegalArgumentException", "nativeHiddenLineViews: view axes must be finite");
                return nullptr;
            }
        }
        const double nl = std::sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2]);
        const double xl = std::sqrt(a[3] * a[3] + a[4] * a[4] + a[5] * a[5]);
        const double dot = a[0] * a[3] + a[1] * a[4] + a[2] * a[5];
        if (std::abs(nl - 1.0) > 1e-6 || std::abs(xl - 1.0) > 1e-6 || std::abs(dot) > 1e-6) {
            throwJava(
                env, "java/lang/IllegalArgumentException",
                "nativeHiddenLineViews: view normal and x axis must be unit length and orthogonal");
            return nullptr;
        }
    }
    (void)kDrawingAxisTolerance;

    bool found = true;
    bool tooManyFaces = false;
    long long totalFaces = 0;
    std::string limitMessage;
    std::vector<double> result;
    try {
        {
            std::lock_guard<std::mutex> lock(g_mutex);
            std::vector<TopoDS_Shape*> shapes;
            for (jlong h : handleValues) {
                TopoDS_Shape* s = findShapeLocked(h);
                if (s == nullptr) {
                    found = false;
                    break;
                }
                shapes.push_back(s);
            }
            if (found) {
                for (TopoDS_Shape* s : shapes) {
                    for (TopExp_Explorer ex(*s, TopAbs_FACE); ex.More(); ex.Next()) {
                        ++totalFaces;
                    }
                }
                tooManyFaces = totalFaces > faceCap;
            }
            if (found && !tooManyFaces) {
                result.push_back(static_cast<double>(viewCount));
                long long pointCount = 0;
                for (int v = 0; v < viewCount; ++v) {
                    const double* a = axes.data() + v * 6;
                    Handle(HLRBRep_Algo) algo = new HLRBRep_Algo();
                    for (TopoDS_Shape* s : shapes) {
                        algo->Add(*s, 0);
                    }
                    gp_Ax2 cs(gp_Pnt(0, 0, 0), gp_Dir(a[0], a[1], a[2]), gp_Dir(a[3], a[4], a[5]));
                    algo->Projector(HLRAlgo_Projector(cs));
                    algo->Update();
                    algo->Hide();
                    HLRBRep_HLRToShape toShape(algo);
                    std::vector<double> polylines;
                    long long polylineCount = 0;
                    try {
                        sampleDrawingEdges(toShape.VCompound(), 0.0, chord, pointCap, pointCount, polylines, polylineCount);
                        sampleDrawingEdges(toShape.OutLineVCompound(), 0.0, chord, pointCap, pointCount, polylines, polylineCount);
                        sampleDrawingEdges(toShape.HCompound(), 1.0, chord, pointCap, pointCount, polylines, polylineCount);
                        sampleDrawingEdges(toShape.OutLineHCompound(), 1.0, chord, pointCap, pointCount, polylines, polylineCount);
                    } catch (const DrawingLimitError& e) {
                        limitMessage = e.message;
                        break;
                    }
                    result.push_back(static_cast<double>(polylineCount));
                    result.insert(result.end(), polylines.begin(), polylines.end());
                }
            }
        }  // g_mutex released
        if (!found) {
            throwJava(env, "java/lang/IllegalStateException", "nativeHiddenLineViews: unknown native shape handle");
            return nullptr;
        }
        if (tooManyFaces) {
            throwJava(
                env, "java/lang/IllegalArgumentException",
                "nativeHiddenLineViews: input has " + std::to_string(totalFaces) + " faces, limit is " +
                    std::to_string(faceCap));
            return nullptr;
        }
        if (!limitMessage.empty()) {
            throwJava(env, "java/lang/IllegalArgumentException", "nativeHiddenLineViews: " + limitMessage);
            return nullptr;
        }
        if (result.size() > static_cast<size_t>(std::numeric_limits<jint>::max() / 2)) {
            throwJava(env, "java/lang/IllegalArgumentException", "nativeHiddenLineViews: result too large");
            return nullptr;
        }
        jdoubleArray out = env->NewDoubleArray(static_cast<jsize>(result.size()));
        if (out == nullptr) {
            return nullptr;
        }
        env->SetDoubleArrayRegion(out, 0, static_cast<jsize>(result.size()), result.data());
        return out;
    } catch (const Standard_Failure& e) {
        throwJava(
            env, "java/lang/IllegalStateException",
            std::string("OCCT error computing hidden-line views: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(
            env, "java/lang/IllegalStateException", std::string("Native error computing hidden-line views: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error computing hidden-line views");
    }
    return nullptr;
}

// ------------------------------------------------------------------------------------------
// ADR-0176 (wave 7h): full section for 2D drawings. Cuts a shape with the half space on the removed side of a plane
// and returns (a) the kept shape (a compound is allowed: several solids or a void do not matter, it is only projected)
// and (b) the boundary loops of the cut faces projected into the section view's coordinates.
//
// Return value: handle of the kept shape, 0 if everything lies on the removed side. outLoops[0] receives
// [faceCount, per face: loopCount, per loop: pointCount, x0, y0, ...]; [0] if the plane does not touch the material.
// NOT built on nativeBooleanOp: that one insists on exactly one solid without a void and caps at 200 faces.
//
// DoS: the face cap is checked BEFORE the boolean; the point cap is enforced while sampling (early abort).
// ------------------------------------------------------------------------------------------
namespace {
constexpr int kMaxSectionFaces = 1000;
constexpr int kMaxSectionLoopPoints = 100000;

void sampleSectionFace(
    const TopoDS_Face& face, const gp_Dir& xDir, const gp_Dir& yDir, double chord, long long maxPoints,
    long long& pointCount, std::vector<double>& out) {
    std::vector<std::vector<double>> loops;
    for (TopExp_Explorer wx(face, TopAbs_WIRE); wx.More(); wx.Next()) {
        const TopoDS_Wire& wire = TopoDS::Wire(wx.Current());
        std::vector<gp_Pnt> pts;
        for (BRepTools_WireExplorer we(wire, face); we.More(); we.Next()) {
            const TopoDS_Edge& edge = we.Current();
            if (BRep_Tool::Degenerated(edge)) {
                continue;
            }
            BRepAdaptor_Curve curve(edge);
            std::vector<gp_Pnt> e;
            if (curve.GetType() == GeomAbs_Line) {
                e.push_back(curve.Value(curve.FirstParameter()));
                e.push_back(curve.Value(curve.LastParameter()));
            } else {
                GCPnts_TangentialDeflection td(curve, 0.1, chord);
                for (int i = 1; i <= td.NbPoints(); ++i) {
                    e.push_back(td.Value(i));
                }
            }
            if (edge.Orientation() == TopAbs_REVERSED) {
                std::reverse(e.begin(), e.end());
            }
            for (const gp_Pnt& p : e) {
                if (pts.empty() || pts.back().Distance(p) > 1e-9) {
                    pts.push_back(p);
                }
            }
        }
        while (pts.size() > 1 && pts.back().Distance(pts.front()) <= 1e-9) {
            pts.pop_back();
        }
        if (pts.size() < 3) {
            throw std::runtime_error("degenerate loop in a cut face");
        }
        pointCount += static_cast<long long>(pts.size());
        if (pointCount > maxPoints) {
            throw DrawingLimitError{"section exceeds " + std::to_string(maxPoints) + " loop points"};
        }
        std::vector<double> loop;
        loop.push_back(static_cast<double>(pts.size()));
        for (const gp_Pnt& p : pts) {
            const double x = p.X() * xDir.X() + p.Y() * xDir.Y() + p.Z() * xDir.Z();
            const double y = p.X() * yDir.X() + p.Y() * yDir.Y() + p.Z() * yDir.Z();
            if (!std::isfinite(x) || !std::isfinite(y)) {
                throw std::runtime_error("non-finite coordinate in a cut face loop");
            }
            loop.push_back(x);
            loop.push_back(y);
        }
        loops.push_back(std::move(loop));
    }
    if (loops.empty()) {
        throw std::runtime_error("cut face without a loop");
    }
    out.push_back(static_cast<double>(loops.size()));
    for (const auto& l : loops) {
        out.insert(out.end(), l.begin(), l.end());
    }
}
}  // namespace

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeSectionCut(
    JNIEnv* env, jobject /*self*/, jlong handle, jdoubleArray planeAxes, jdouble chordToleranceMm, jint maxInputFaces,
    jint maxLoopPoints, jobjectArray outLoops) {
    if (planeAxes == nullptr) {
        throwJava(env, "java/lang/NullPointerException", "nativeSectionCut: planeAxes must not be null");
        return 0;
    }
    if (!checkHistoryHolder(env, outLoops, "nativeSectionCut")) {
        return 0;
    }
    if (env->GetArrayLength(planeAxes) != 9) {
        throwJava(env, "java/lang/IllegalArgumentException", "nativeSectionCut: planeAxes must hold 9 doubles");
        return 0;
    }
    if (!std::isfinite(chordToleranceMm) || chordToleranceMm <= 0.0) {
        throwJava(env, "java/lang/IllegalArgumentException", "nativeSectionCut: chord tolerance must be finite and > 0");
        return 0;
    }
    if (maxInputFaces < 1 || maxLoopPoints < 1) {
        throwJava(env, "java/lang/IllegalArgumentException", "nativeSectionCut: caps must be >= 1");
        return 0;
    }
    double a[9];
    env->GetDoubleArrayRegion(planeAxes, 0, 9, a);
    if (env->ExceptionCheck()) {
        return 0;
    }
    for (int i = 0; i < 9; ++i) {
        if (!std::isfinite(a[i])) {
            throwJava(env, "java/lang/IllegalArgumentException", "nativeSectionCut: plane values must be finite");
            return 0;
        }
    }
    for (int i = 0; i < 3; ++i) {
        if (std::abs(a[i]) > 1e7) {
            throwJava(env, "java/lang/IllegalArgumentException", "nativeSectionCut: plane point is out of range");
            return 0;
        }
    }
    {
        const double nl = std::sqrt(a[3] * a[3] + a[4] * a[4] + a[5] * a[5]);
        const double xl = std::sqrt(a[6] * a[6] + a[7] * a[7] + a[8] * a[8]);
        const double dot = a[3] * a[6] + a[4] * a[7] + a[5] * a[8];
        if (std::abs(nl - 1.0) > 1e-6 || std::abs(xl - 1.0) > 1e-6 || std::abs(dot) > 1e-6) {
            throwJava(
                env, "java/lang/IllegalArgumentException",
                "nativeSectionCut: removed normal and x axis must be unit length and orthogonal");
            return 0;
        }
    }
    const double chord = std::min(1.0, std::max(1e-3, static_cast<double>(chordToleranceMm)));
    const int faceCap = std::min(static_cast<int>(maxInputFaces), kMaxDrawingInputFaces);
    const long long pointCap = std::min(static_cast<int>(maxLoopPoints), kMaxSectionLoopPoints);

    bool found = true;
    bool tooManyFaces = false;
    long long totalFaces = 0;
    std::string limitMessage;
    std::string failMessage;
    std::vector<double> payload;
    TopoDS_Shape kept;
    bool hasKept = false;
    try {
        {
            std::lock_guard<std::mutex> lock(g_mutex);
            TopoDS_Shape* s = findShapeLocked(handle);
            found = s != nullptr;
            if (found) {
                TopTools_IndexedMapOfShape inputFaces;
                TopExp::MapShapes(*s, TopAbs_FACE, inputFaces);
                totalFaces = inputFaces.Extent();
                tooManyFaces = totalFaces > faceCap;
            }
            if (found && !tooManyFaces) {
                payload.push_back(0.0);
                Bnd_Box box;
                BRepBndLib::Add(*s, box);
                if (box.IsVoid()) {
                    failMessage = "the shape has an empty bounding box";
                } else {
                    double x0, y0, z0, x1, y1, z1;
                    box.Get(x0, y0, z0, x1, y1, z1);
                    const gp_Pnt centre((x0 + x1) / 2, (y0 + y1) / 2, (z0 + z1) / 2);
                    const double diag = std::sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0) + (z1 - z0) * (z1 - z0));
                    const gp_Dir nDir(a[3], a[4], a[5]);
                    const gp_Dir xDir(a[6], a[7], a[8]);
                    const gp_Dir yDir = nDir.Crossed(xDir);
                    const gp_Pnt planePoint(a[0], a[1], a[2]);
                    // The plane point nearest the shape's centre keeps the tool box small and central.
                    const double d = (centre.X() - planePoint.X()) * nDir.X() + (centre.Y() - planePoint.Y()) * nDir.Y() +
                                     (centre.Z() - planePoint.Z()) * nDir.Z();
                    const gp_Pnt base(centre.X() - d * nDir.X(), centre.Y() - d * nDir.Y(), centre.Z() - d * nDir.Z());
                    const double L = diag + 1.0;
                    // Signed distance of the bounding box from the plane along the removed normal. A box entirely on
                    // one side needs no boolean (and a tool box reaching a far-away part would be huge).
                    double sMin = std::numeric_limits<double>::infinity();
                    double sMax = -std::numeric_limits<double>::infinity();
                    for (int cx = 0; cx < 2; ++cx) {
                        for (int cy = 0; cy < 2; ++cy) {
                            for (int cz = 0; cz < 2; ++cz) {
                                const double px = (cx ? x1 : x0) - planePoint.X();
                                const double py = (cy ? y1 : y0) - planePoint.Y();
                                const double pz = (cz ? z1 : z0) - planePoint.Z();
                                const double sd = px * nDir.X() + py * nDir.Y() + pz * nDir.Z();
                                sMin = std::min(sMin, sd);
                                sMax = std::max(sMax, sd);
                            }
                        }
                    }
                    if (sMin >= 0.0) {
                        // everything lies on the removed side: no kept shape, empty payload
                    } else if (sMax <= 0.0) {
                        kept = *s;
                        hasKept = true;
                    } else {
                    const gp_Pnt corner(
                        base.X() - L * xDir.X() - L * yDir.X(), base.Y() - L * xDir.Y() - L * yDir.Y(),
                        base.Z() - L * xDir.Z() - L * yDir.Z());
                    BRepPrimAPI_MakeBox maker(gp_Ax2(corner, nDir, xDir), 2 * L, 2 * L, L);
                    maker.Build();
                    if (!maker.IsDone()) {
                        failMessage = "the section tool box could not be built";
                    } else {
                        const TopoDS_Shape tool = maker.Shape();
                        TopoDS_Face toolFace;
                        for (TopExp_Explorer fx(tool, TopAbs_FACE); fx.More(); fx.Next()) {
                            BRepAdaptor_Surface surf(TopoDS::Face(fx.Current()));
                            if (surf.GetType() != GeomAbs_Plane) continue;
                            const gp_Pln pl = surf.Plane();
                            const gp_Dir pn = pl.Axis().Direction();
                            const gp_Pnt loc = pl.Location();
                            const double dist = (loc.X() - base.X()) * nDir.X() + (loc.Y() - base.Y()) * nDir.Y() +
                                                (loc.Z() - base.Z()) * nDir.Z();
                            if (std::abs(pn.Dot(nDir)) > 1.0 - 1e-9 && std::abs(dist) < 1e-7 * L) {
                                toolFace = TopoDS::Face(fx.Current());
                            }
                        }
                        BRepAlgoAPI_Cut cut;
                        TopTools_ListOfShape args;
                        TopTools_ListOfShape tools;
                        args.Append(*s);
                        tools.Append(tool);
                        cut.SetArguments(args);
                        cut.SetTools(tools);
                        cut.SetRunParallel(Standard_False);
                        cut.Build();
                        if (toolFace.IsNull()) {
                            failMessage = "the section tool box has no face on the cutting plane";
                        } else if (cut.HasErrors() || !cut.IsDone()) {
                            failMessage = "BRepAlgoAPI_Cut failed";
                        } else {
                            // Merge split coplanar faces so no seam shows up as a visible line; the history below
                            // is read AFTER this call.
                            cut.SimplifyResult();
                            TopoDS_Shape result = cut.Shape();
                            GProp_GProps p0;
                            BRepGProp::VolumeProperties(*s, p0);
                            const double vOrig = p0.Mass();
                            double vKept = 0.0;
                            if (countSolids(result) > 0) {
                                GProp_GProps p1;
                                BRepGProp::VolumeProperties(result, p1);
                                vKept = p1.Mass();
                            }
                            if (!(vOrig > Precision::Confusion())) {
                                failMessage = "the shape has no volume";
                            } else if (vKept <= 1e-9 * vOrig) {
                                // everything lies on the removed side: no kept shape, empty payload
                            } else if (vKept >= (1.0 - 1e-9) * vOrig) {
                                // the plane does not cut into the material (or only touches a boundary face)
                                kept = *s;
                                hasKept = true;
                            } else {
                                TopTools_IndexedMapOfShape resultFaces;
                                TopExp::MapShapes(result, TopAbs_FACE, resultFaces);
                                TopTools_IndexedMapOfShape cutFaces;
                                for (const TopoDS_Shape& m : cut.Modified(toolFace)) {
                                    if (m.ShapeType() == TopAbs_FACE && resultFaces.Contains(m)) {
                                        cutFaces.Add(m);
                                    }
                                }
                                if (cutFaces.Extent() == 0) {
                                    // Fallback: planar result faces lying in the cutting plane.
                                    for (int i = 1; i <= resultFaces.Extent(); ++i) {
                                        BRepAdaptor_Surface surf(TopoDS::Face(resultFaces(i)));
                                        if (surf.GetType() != GeomAbs_Plane) continue;
                                        const gp_Pln pl = surf.Plane();
                                        const gp_Pnt loc = pl.Location();
                                        const double dist = (loc.X() - base.X()) * nDir.X() + (loc.Y() - base.Y()) * nDir.Y() +
                                                            (loc.Z() - base.Z()) * nDir.Z();
                                        if (std::abs(pl.Axis().Direction().Dot(nDir)) > 1.0 - 1e-9 &&
                                            std::abs(dist) < 1e-7 * L) {
                                            cutFaces.Add(resultFaces(i));
                                        }
                                    }
                                }
                                if (cutFaces.Extent() == 0) {
                                    failMessage = "the cut produced no face on the cutting plane";
                                } else if (cutFaces.Extent() > kMaxSectionFaces) {
                                    limitMessage = "section has more than " + std::to_string(kMaxSectionFaces) + " cut faces";
                                } else {
                                    long long pointCount = 0;
                                    std::vector<double> faces;
                                    try {
                                        for (int i = 1; i <= cutFaces.Extent(); ++i) {
                                            sampleSectionFace(
                                                TopoDS::Face(cutFaces(i)), xDir, yDir, chord, pointCap, pointCount, faces);
                                        }
                                        payload.clear();
                                        payload.push_back(static_cast<double>(cutFaces.Extent()));
                                        payload.insert(payload.end(), faces.begin(), faces.end());
                                        kept = result;
                                        hasKept = true;
                                    } catch (const DrawingLimitError& e) {
                                        limitMessage = e.message;
                                    }
                                }
                            }
                        }
                    }
                    }
                }
            }
        }  // g_mutex released
        if (!found) {
            throwUnknownHandle(env, handle);
            return 0;
        }
        if (tooManyFaces) {
            throwJava(
                env, "java/lang/IllegalArgumentException",
                "nativeSectionCut: input has " + std::to_string(totalFaces) + " faces, limit is " +
                    std::to_string(faceCap));
            return 0;
        }
        if (!limitMessage.empty()) {
            throwJava(env, "java/lang/IllegalArgumentException", "nativeSectionCut: " + limitMessage);
            return 0;
        }
        if (!failMessage.empty()) {
            throwJava(env, "java/lang/IllegalStateException", "nativeSectionCut: " + failMessage);
            return 0;
        }
        jdoubleArray arr = env->NewDoubleArray(static_cast<jsize>(payload.size()));
        if (arr == nullptr) {
            return 0;
        }
        env->SetDoubleArrayRegion(arr, 0, static_cast<jsize>(payload.size()), payload.data());
        if (env->ExceptionCheck()) {
            return 0;
        }
        env->SetObjectArrayElement(outLoops, 0, arr);
        env->DeleteLocalRef(arr);
        if (env->ExceptionCheck()) {
            return 0;
        }
        return hasKept ? registerShape(std::move(kept)) : 0;
    } catch (const Standard_Failure& e) {
        throwJava(
            env, "java/lang/IllegalStateException", std::string("OCCT error computing a section: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error computing a section: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error computing a section");
    }
    return 0;
}

// ------------------------------------------------------------------------------------------
// Welle K: STEP import (XCAF read session). See docs/adr/ADR-0030-read-geometry.adoc.
// Invariants as everywhere in this file: every dereference of a registry object happens inside
// ONE g_mutex critical section; throwJava() only OUTSIDE it; full catch cascade; nothing is
// registered on any failure path.
// ------------------------------------------------------------------------------------------

namespace {
void throwUnknownImportHandle(JNIEnv* env, jlong handle) {
    throwJava(env, "java/lang/IllegalStateException", "Unknown native STEP import session handle: " + std::to_string(handle));
}
}  // namespace

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeReadStepXcaf(JNIEnv* env, jobject /*self*/, jbyteArray content, jintArray limits) {
    if (content == nullptr || limits == nullptr) {
        throwJava(env, "java/lang/NullPointerException", "nativeReadStepXcaf: content and limits must not be null");
        return 0;
    }
    if (env->GetArrayLength(limits) != kImportLimitCount) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeReadStepXcaf: limits must have exactly " + std::to_string(kImportLimitCount) + " entries");
        return 0;
    }
    int lim[kImportLimitCount];
    {
        IntArrayGuard guard(env, limits);
        const jint* src = guard.elements();
        if (src == nullptr) {
            return 0;  // OutOfMemoryError already pending
        }
        for (int i = 0; i < kImportLimitCount; ++i) lim[i] = src[i];
    }
    for (int i = 0; i < kImportLimitCount; ++i) {
        if (lim[i] <= 0) {
            throwJava(
                env, "java/lang/IllegalArgumentException",
                "nativeReadStepXcaf: limits[" + std::to_string(i) + "] must be positive");
            return 0;
        }
    }
    jsize length = env->GetArrayLength(content);
    std::string bytes;
    try {
        bytes.resize(static_cast<size_t>(length));
    } catch (const std::bad_alloc&) {
        throwJava(env, "java/lang/OutOfMemoryError", "nativeReadStepXcaf: cannot allocate input buffer");
        return 0;
    }
    if (length > 0) {
        env->GetByteArrayRegion(content, 0, length, reinterpret_cast<jbyte*>(&bytes[0]));
        if (env->ExceptionCheck()) {
            return 0;
        }
    }

    std::string errClass;
    std::string errMsg;
    jlong handle = 0;
    try {
        std::unique_ptr<ImportSession> session(new ImportSession());
        {
            std::lock_guard<std::mutex> lock(g_mutex);
            if (readXcafLocked(bytes, lim, *session, errClass, errMsg)) {
                handle = g_nextHandle++;
                g_imports[handle] = session.release();
            }
        }  // g_mutex released here; `session` (if still owned) is freed on scope exit
    } catch (const Standard_Failure& e) {
        errClass = "java/lang/IllegalStateException";
        errMsg = std::string("OCCT error reading STEP file: ") + e.GetMessageString();
        handle = 0;
    } catch (const std::exception& e) {
        errClass = "java/lang/IllegalStateException";
        errMsg = std::string("Native error reading STEP file: ") + e.what();
        handle = 0;
    } catch (...) {
        errClass = "java/lang/IllegalStateException";
        errMsg = "Unknown native error reading STEP file";
        handle = 0;
    }
    if (handle == 0) {
        if (errClass.empty()) {
            errClass = "java/lang/IllegalStateException";
            errMsg = "STEP read failed";
        }
        throwJava(env, errClass.c_str(), errMsg);
        return 0;
    }
    return handle;
}

JNIEXPORT jintArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeImportNodeInts(JNIEnv* env, jobject /*self*/, jlong session) {
    std::vector<jint> out;
    bool found = false;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        auto it = g_imports.find(session);
        if (it != g_imports.end()) {
            found = true;
            for (const ImportNode& n : it->second->nodes) {
                out.push_back(n.kind);
                out.push_back(n.parent);
                out.push_back(n.referred);
                out.push_back(n.freeRoot);
                out.push_back(n.rigid);
                out.push_back(n.shapeSlot);
            }
        }
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Native error reading import nodes");
        return nullptr;
    }
    if (!found) {
        throwUnknownImportHandle(env, session);
        return nullptr;
    }
    jintArray result = env->NewIntArray(static_cast<jsize>(out.size()));
    if (result == nullptr) return nullptr;
    if (!out.empty()) env->SetIntArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
    return result;
}

JNIEXPORT jdoubleArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeImportNodeMatrices(JNIEnv* env, jobject /*self*/, jlong session) {
    std::vector<jdouble> out;
    bool found = false;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        auto it = g_imports.find(session);
        if (it != g_imports.end()) {
            found = true;
            for (const ImportNode& n : it->second->nodes) {
                for (int i = 0; i < 12; ++i) out.push_back(n.m[i]);
            }
        }
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Native error reading import matrices");
        return nullptr;
    }
    if (!found) {
        throwUnknownImportHandle(env, session);
        return nullptr;
    }
    jdoubleArray result = env->NewDoubleArray(static_cast<jsize>(out.size()));
    if (result == nullptr) return nullptr;
    if (!out.empty()) env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
    return result;
}

JNIEXPORT jstring JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeImportNodeName(JNIEnv* env, jobject /*self*/, jlong session, jint index) {
    std::u16string name;
    bool found = false;
    bool inRange = false;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        auto it = g_imports.find(session);
        if (it != g_imports.end()) {
            found = true;
            if (index >= 0 && static_cast<size_t>(index) < it->second->nodes.size()) {
                inRange = true;
                name = it->second->nodes[static_cast<size_t>(index)].name;
            }
        }
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Native error reading import node name");
        return nullptr;
    }
    if (!found) {
        throwUnknownImportHandle(env, session);
        return nullptr;
    }
    if (!inRange) {
        throwJava(env, "java/lang/IllegalArgumentException", "node index out of range: " + std::to_string(index));
        return nullptr;
    }
    // UTF-16 straight through: NewStringUTF would use modified UTF-8 and mangle non-BMP characters
    // and embedded NULs.
    return env->NewString(reinterpret_cast<const jchar*>(name.data()), static_cast<jsize>(name.size()));
}

JNIEXPORT jintArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeImportStats(JNIEnv* env, jobject /*self*/, jlong session) {
    jint stats[4] = {0, 0, 0, 0};
    bool found = false;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        auto it = g_imports.find(session);
        if (it != g_imports.end()) {
            found = true;
            stats[0] = it->second->entityCount;
            stats[1] = it->second->unknownEntityCount;
            stats[2] = it->second->freeRootCount;
            stats[3] = static_cast<jint>(it->second->nodes.size());
        }
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Native error reading import stats");
        return nullptr;
    }
    if (!found) {
        throwUnknownImportHandle(env, session);
        return nullptr;
    }
    jintArray result = env->NewIntArray(4);
    if (result == nullptr) return nullptr;
    env->SetIntArrayRegion(result, 0, 4, stats);
    return result;
}

JNIEXPORT jstring JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeImportUnknownTypes(JNIEnv* env, jobject /*self*/, jlong session) {
    std::string joined;
    bool found = false;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        auto it = g_imports.find(session);
        if (it != g_imports.end()) {
            found = true;
            for (size_t i = 0; i < it->second->unknownTypes.size(); ++i) {
                if (i > 0) joined.push_back('\n');
                joined += it->second->unknownTypes[i];
            }
        }
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Native error reading unknown types");
        return nullptr;
    }
    if (!found) {
        throwUnknownImportHandle(env, session);
        return nullptr;
    }
    // sanitizeTypeName guarantees [A-Z0-9_] only, so plain UTF is exact here.
    return env->NewStringUTF(joined.c_str());
}

JNIEXPORT jdoubleArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeImportColors(JNIEnv* env, jobject /*self*/, jlong session) {
    std::vector<jdouble> out;
    bool found = false;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        auto it = g_imports.find(session);
        if (it != g_imports.end()) {
            found = true;
            for (const ImportColor& c : it->second->colors) {
                out.push_back(c.node);
                out.push_back(c.target);
                out.push_back(c.sub);
                out.push_back(c.r);
                out.push_back(c.g);
                out.push_back(c.b);
                out.push_back(c.a);
            }
        }
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Native error reading import colours");
        return nullptr;
    }
    if (!found) {
        throwUnknownImportHandle(env, session);
        return nullptr;
    }
    jdoubleArray result = env->NewDoubleArray(static_cast<jsize>(out.size()));
    if (result == nullptr) return nullptr;
    if (!out.empty()) env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
    return result;
}

JNIEXPORT jintArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeImportLayerRefs(JNIEnv* env, jobject /*self*/, jlong session) {
    std::vector<jint> out;
    bool found = false;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        auto it = g_imports.find(session);
        if (it != g_imports.end()) {
            found = true;
            for (const ImportLayerRef& l : it->second->layerRefs) {
                out.push_back(l.node);
                out.push_back(l.target);
                out.push_back(l.sub);
                out.push_back(l.nameIndex);
            }
        }
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Native error reading import layer references");
        return nullptr;
    }
    if (!found) {
        throwUnknownImportHandle(env, session);
        return nullptr;
    }
    jintArray result = env->NewIntArray(static_cast<jsize>(out.size()));
    if (result == nullptr) return nullptr;
    if (!out.empty()) env->SetIntArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
    return result;
}

JNIEXPORT jstring JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeImportLayerNames(JNIEnv* env, jobject /*self*/, jlong session) {
    std::u16string joined;
    bool found = false;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        auto it = g_imports.find(session);
        if (it != g_imports.end()) {
            found = true;
            for (size_t i = 0; i < it->second->layerNames.size(); ++i) {
                if (i > 0) joined.push_back(u'\n');
                for (char16_t ch : it->second->layerNames[i]) joined.push_back(ch == u'\n' ? u' ' : ch);
            }
        }
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Native error reading layer names");
        return nullptr;
    }
    if (!found) {
        throwUnknownImportHandle(env, session);
        return nullptr;
    }
    return env->NewString(reinterpret_cast<const jchar*>(joined.data()), static_cast<jsize>(joined.size()));
}

JNIEXPORT jintArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeImportStyleStats(JNIEnv* env, jobject /*self*/, jlong session) {
    jint stats[3] = {0, 0, 0};
    bool found = false;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        auto it = g_imports.find(session);
        if (it != g_imports.end()) {
            found = true;
            stats[0] = it->second->styleUnattached;
            stats[1] = it->second->styleInstanceIgnored;
            stats[2] = it->second->styleTruncated;
        }
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Native error reading style stats");
        return nullptr;
    }
    if (!found) {
        throwUnknownImportHandle(env, session);
        return nullptr;
    }
    jintArray result = env->NewIntArray(3);
    if (result == nullptr) return nullptr;
    env->SetIntArrayRegion(result, 0, 3, stats);
    return result;
}

JNIEXPORT jdoubleArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeImportUnitInfo(JNIEnv* env, jobject /*self*/, jlong session) {
    jdouble info[2] = {0.0, 1.0};
    bool found = false;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        auto it = g_imports.find(session);
        if (it != g_imports.end()) {
            found = true;
            info[0] = it->second->unitState;
            info[1] = it->second->unitFactorToMm;
        }
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Native error reading unit info");
        return nullptr;
    }
    if (!found) {
        throwUnknownImportHandle(env, session);
        return nullptr;
    }
    jdoubleArray result = env->NewDoubleArray(2);
    if (result == nullptr) return nullptr;
    env->SetDoubleArrayRegion(result, 0, 2, info);
    return result;
}

JNIEXPORT jstring JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeImportUnitNames(JNIEnv* env, jobject /*self*/, jlong session) {
    std::string joined;
    bool found = false;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        auto it = g_imports.find(session);
        if (it != g_imports.end()) {
            found = true;
            for (size_t i = 0; i < it->second->unitNames.size(); ++i) {
                if (i > 0) joined.push_back('\n');
                joined += it->second->unitNames[i];
            }
        }
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Native error reading unit names");
        return nullptr;
    }
    if (!found) {
        throwUnknownImportHandle(env, session);
        return nullptr;
    }
    return env->NewStringUTF(joined.c_str());  // sanitizeUnitName guarantees printable ASCII
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeImportPartShape(JNIEnv* env, jobject /*self*/, jlong session, jint nodeIndex) {
    bool found = false;
    std::string argError;
    jlong handle = 0;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        auto it = g_imports.find(session);
        if (it != g_imports.end()) {
            found = true;
            ImportSession* s = it->second;
            if (nodeIndex < 0 || static_cast<size_t>(nodeIndex) >= s->nodes.size()) {
                argError = "node index out of range: " + std::to_string(nodeIndex);
            } else {
                const ImportNode& n = s->nodes[static_cast<size_t>(nodeIndex)];
                if (n.kind != kImportKindPart) {
                    argError = "node " + std::to_string(nodeIndex) + " is not a part";
                } else if (n.shapeSlot < 0 || static_cast<size_t>(n.shapeSlot) >= s->partShapes.size()) {
                    argError = "part " + std::to_string(nodeIndex) + " has no geometry";
                } else {
                    handle = registerShapeLocked(TopoDS_Shape(s->partShapes[static_cast<size_t>(n.shapeSlot)]));
                }
            }
        }
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("OCCT error copying part shape: ") + e.GetMessageString());
        return 0;
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Native error copying part shape");
        return 0;
    }
    if (!found) {
        throwUnknownImportHandle(env, session);
        return 0;
    }
    if (!argError.empty()) {
        throwJava(env, "java/lang/IllegalArgumentException", argError);
        return 0;
    }
    return handle;
}

JNIEXPORT void JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeReleaseImport(JNIEnv* env, jobject /*self*/, jlong session) {
    // Idempotent, like nativeReleaseShape: an unknown handle is a silent no-op.
    ImportSession* toDelete = nullptr;
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        auto it = g_imports.find(session);
        if (it != g_imports.end()) {
            toDelete = it->second;
            g_imports.erase(it);
        }
    }
    delete toDelete;
    (void)env;
}

JNIEXPORT jint JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeImportSessionCount(JNIEnv* env, jobject /*self*/) {
    (void)env;
    std::lock_guard<std::mutex> lock(g_mutex);
    return static_cast<jint>(g_imports.size());
}

JNIEXPORT jintArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeShapeSurfaceTypeCounts(JNIEnv* env, jobject /*self*/, jlong handle) {
    // Counts of faces per GeomAbs_SurfaceType ordinal 0..10 (Plane .. OtherSurface), in MapShapes(FACE) order.
    jint counts[11] = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    bool found = false;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        TopoDS_Shape* shape = findShapeLocked(handle);
        if (shape != nullptr) {
            found = true;
            TopTools_IndexedMapOfShape faces;
            TopExp::MapShapes(*shape, TopAbs_FACE, faces);
            for (int i = 1; i <= faces.Extent(); ++i) {
                const int t = static_cast<int>(BRepAdaptor_Surface(TopoDS::Face(faces(i))).GetType());
                counts[(t >= 0 && t <= 10) ? t : 10]++;
            }
        }
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("OCCT error counting surface types: ") + e.GetMessageString());
        return nullptr;
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Native error counting surface types");
        return nullptr;
    }
    if (!found) {
        throwUnknownHandle(env, handle);
        return nullptr;
    }
    jintArray result = env->NewIntArray(11);
    if (result == nullptr) return nullptr;
    env->SetIntArrayRegion(result, 0, 11, counts);
    return result;
}

JNIEXPORT jdoubleArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeShapeRevolutionAxes(JNIEnv* env, jobject /*self*/, jlong handle) {
    // Wave 7l (ADR-0180): the axis of every analytic surface of revolution. 12 doubles per face, at most 256 faces:
    // [type (1 cylinder, 2 cone, 3 sphere, 4 torus), px, py, pz, dx, dy, dz, rMin, rMax, uSpan, axMin, axMax].
    // axMin/axMax are the axial extent measured from (px, py, pz) along d. uSpan is the angular span in radians (<= 2 pi).
    constexpr int kMaxRevolutionFaces = 256;
    std::vector<double> out;
    bool found = false;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        TopoDS_Shape* shape = findShapeLocked(handle);
        if (shape != nullptr) {
            found = true;
            TopTools_IndexedMapOfShape faces;
            TopExp::MapShapes(*shape, TopAbs_FACE, faces);
            for (int i = 1; i <= faces.Extent() && static_cast<int>(out.size()) < kMaxRevolutionFaces * 12; ++i) {
                const TopoDS_Face face = TopoDS::Face(faces(i));
                BRepAdaptor_Surface surf(face);
                const GeomAbs_SurfaceType st = surf.GetType();
                double type = 0.0;
                gp_Ax1 axis;
                double rMin = 0.0, rMax = 0.0, axMin = 0.0, axMax = 0.0;
                double u0 = 0.0, u1 = 0.0, v0 = 0.0, v1 = 0.0;
                BRepTools::UVBounds(face, u0, u1, v0, v1);
                if (st == GeomAbs_Cylinder) {
                    const gp_Cylinder c = surf.Cylinder();
                    type = 1.0;
                    axis = c.Axis();
                    rMin = rMax = c.Radius();
                    axMin = std::min(v0, v1);
                    axMax = std::max(v0, v1);
                } else if (st == GeomAbs_Cone) {
                    const gp_Cone c = surf.Cone();
                    type = 2.0;
                    axis = c.Axis();
                    const double sa = c.SemiAngle();
                    const double r0 = c.RefRadius() + v0 * std::sin(sa);
                    const double r1 = c.RefRadius() + v1 * std::sin(sa);
                    rMin = std::min(std::fabs(r0), std::fabs(r1));
                    rMax = std::max(std::fabs(r0), std::fabs(r1));
                    axMin = std::min(v0, v1) * std::cos(sa);
                    axMax = std::max(v0, v1) * std::cos(sa);
                } else if (st == GeomAbs_Sphere) {
                    const gp_Sphere sp = surf.Sphere();
                    type = 3.0;
                    axis = gp_Ax1(sp.Location(), gp_Dir(0.0, 0.0, 1.0));
                    rMin = rMax = sp.Radius();
                    axMin = -sp.Radius();
                    axMax = sp.Radius();
                } else if (st == GeomAbs_Torus) {
                    const gp_Torus t = surf.Torus();
                    type = 4.0;
                    axis = t.Axis();
                    rMin = std::max(0.0, t.MajorRadius() - t.MinorRadius());
                    rMax = t.MajorRadius() + t.MinorRadius();
                    axMin = -t.MinorRadius();
                    axMax = t.MinorRadius();
                } else {
                    continue;
                }
                const gp_Pnt p = axis.Location();
                const gp_Dir d = axis.Direction();
                const double span = std::min(u1 - u0, 2.0 * M_PI);
                const double vals[12] = {type, p.X(), p.Y(), p.Z(), d.X(), d.Y(), d.Z(),
                                         rMin, rMax, span, axMin, axMax};
                bool ok = true;
                for (double v : vals) {
                    if (!std::isfinite(v)) ok = false;
                }
                const double norm = std::sqrt(d.X() * d.X() + d.Y() * d.Y() + d.Z() * d.Z());
                if (!ok || norm < 1e-12 || span <= 0.0) continue;
                for (double v : vals) out.push_back(v);
            }
        }
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("OCCT error reading revolution axes: ") + e.GetMessageString());
        return nullptr;
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error reading revolution axes: ") + e.what());
        return nullptr;
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error reading revolution axes");
        return nullptr;
    }
    if (!found) {
        throwUnknownHandle(env, handle);
        return nullptr;
    }
    jdoubleArray result = env->NewDoubleArray(static_cast<jsize>(out.size()));
    if (result == nullptr) return nullptr;
    if (!out.empty()) env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
    return result;
}

// Shared by nativeShapeBoundingBox (exact box) and nativeShapeOuterBox (never too small, ADR-0216).
static jdoubleArray shapeBox(JNIEnv* env, jlong handle, bool outer) {
    bool found = false;
    bool isVoid = true;
    double box[6] = {0, 0, 0, 0, 0, 0};
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        TopoDS_Shape* shape = findShapeLocked(handle);
        if (shape != nullptr) {
            found = true;
            Bnd_Box b;
            if (outer) {
                // Enlarged by the shape tolerances: never too small, so a safe lower bound for a distance.
                BRepBndLib::Add(*shape, b, Standard_False);
            } else {
                b.SetGap(0.0);
                // AddOptimal without triangulation and without tolerance inflation: the exact box.
                BRepBndLib::AddOptimal(*shape, b, Standard_False, Standard_False);
            }
            // An open (infinite) outer box is treated like an empty one.
            if (!b.IsVoid() && !(outer && b.IsOpen())) {
                isVoid = false;
                b.Get(box[0], box[1], box[2], box[3], box[4], box[5]);
            }
        }
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("OCCT error computing bounding box: ") + e.GetMessageString());
        return nullptr;
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error computing bounding box: ") + e.what());
        return nullptr;
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error computing bounding box");
        return nullptr;
    }
    if (!found) {
        throwUnknownHandle(env, handle);
        return nullptr;
    }
    jdoubleArray result = env->NewDoubleArray(isVoid ? 0 : 6);
    if (result == nullptr) return nullptr;
    if (!isVoid) env->SetDoubleArrayRegion(result, 0, 6, box);
    return result;
}

JNIEXPORT jdoubleArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeShapeBoundingBox(JNIEnv* env, jobject /*self*/, jlong handle) {
    return shapeBox(env, handle, false);
}

JNIEXPORT jdoubleArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeShapeOuterBox(JNIEnv* env, jobject /*self*/, jlong handle) {
    return shapeBox(env, handle, true);
}

// ------------------------------------------------------------------------------------------
// Welle L: edge/face geometry queries and sketch regions. See ADR-0031. Same invariants as the
// rest of this file: every dereference of a registry shape inside ONE g_mutex critical section;
// throwJava()/NewXArray()/registerShape() only OUTSIDE it; nothing is registered on a failure path.
// Edge order = TopExp::MapShapes(TopAbs_EDGE), face order = MapShapes(TopAbs_FACE).
// ------------------------------------------------------------------------------------------

JNIEXPORT jdoubleArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeShapeEdgeInfo(JNIEnv* env, jobject /*self*/, jlong handle) {
    bool found = false;
    bool tooMany = false;
    int edgeCount = 0;
    std::vector<double> rec;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        TopoDS_Shape* shape = findShapeLocked(handle);
        if (shape != nullptr) {
            found = true;
            TopTools_IndexedMapOfShape edges;
            TopExp::MapShapes(*shape, TopAbs_EDGE, edges);
            TopTools_IndexedMapOfShape faces;
            TopExp::MapShapes(*shape, TopAbs_FACE, faces);
            edgeCount = edges.Extent();
            if (edgeCount > kMaxQueryEdges || faces.Extent() > kMaxQueryFaces) {
                tooMany = true;
            } else {
                std::vector<double> seam(static_cast<size_t>(edgeCount), 0.0);
                for (int f = 1; f <= faces.Extent(); ++f) {
                    const TopoDS_Face face = TopoDS::Face(faces(f));
                    TopTools_IndexedMapOfShape local;
                    TopExp::MapShapes(face, TopAbs_EDGE, local);
                    for (int i = 1; i <= local.Extent(); ++i) {
                        const TopoDS_Edge e = TopoDS::Edge(local(i));
                        if (BRep_Tool::IsClosed(e, face)) {
                            int idx = edges.FindIndex(e);
                            if (idx > 0) seam[static_cast<size_t>(idx - 1)] = 1.0;
                        }
                    }
                }
                rec.assign(static_cast<size_t>(edgeCount) * kEdgeRecord, 0.0);
                for (int i = 1; i <= edgeCount; ++i) {
                    double* r = &rec[static_cast<size_t>(i - 1) * kEdgeRecord];
                    const TopoDS_Edge e = TopoDS::Edge(edges(i));
                    r[18] = seam[static_cast<size_t>(i - 1)];
                    if (BRep_Tool::Degenerated(e)) {
                        r[0] = 2.0;
                        r[19] = 1.0;
                        continue;
                    }
                    BRepAdaptor_Curve curve(e);
                    const double first = curve.FirstParameter();
                    const double last = curve.LastParameter();
                    gp_Pnt s = curve.Value(first);
                    gp_Pnt t = curve.Value(last);
                    gp_Pnt m = curve.Value((first + last) / 2.0);
                    r[1] = GCPnts_AbscissaPoint::Length(curve);
                    r[2] = s.X(); r[3] = s.Y(); r[4] = s.Z();
                    r[5] = t.X(); r[6] = t.Y(); r[7] = t.Z();
                    r[8] = m.X(); r[9] = m.Y(); r[10] = m.Z();
                    if (curve.GetType() == GeomAbs_Line) {
                        r[0] = 0.0;
                        gp_Vec v(s, t);
                        if (v.Magnitude() > Precision::Confusion()) {
                            v.Normalize();
                            r[11] = v.X(); r[12] = v.Y(); r[13] = v.Z();
                        }
                    } else if (curve.GetType() == GeomAbs_Circle) {
                        r[0] = 1.0;
                        gp_Circ c = curve.Circle();
                        gp_Dir axis = c.Axis().Direction();
                        r[11] = axis.X(); r[12] = axis.Y(); r[13] = axis.Z();
                        r[14] = c.Location().X(); r[15] = c.Location().Y(); r[16] = c.Location().Z();
                        r[17] = c.Radius();
                    } else {
                        r[0] = 2.0;
                    }
                }
            }
        }
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("OCCT error reading edge info: ") + e.GetMessageString());
        return nullptr;
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error reading edge info: ") + e.what());
        return nullptr;
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error reading edge info");
        return nullptr;
    }
    if (!found) {
        throwUnknownHandle(env, handle);
        return nullptr;
    }
    if (tooMany) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeShapeEdgeInfo: shape exceeds the query limits (" + std::to_string(kMaxQueryEdges) + " edges / " +
                std::to_string(kMaxQueryFaces) + " faces)");
        return nullptr;
    }
    jdoubleArray result = env->NewDoubleArray(static_cast<jsize>(rec.size()));
    if (result == nullptr) return nullptr;
    if (!rec.empty()) env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(rec.size()), rec.data());
    return result;
}

JNIEXPORT jdoubleArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeShapeFaceInfo(JNIEnv* env, jobject /*self*/, jlong handle) {
    bool found = false;
    bool tooMany = false;
    std::vector<double> rec;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        TopoDS_Shape* shape = findShapeLocked(handle);
        if (shape != nullptr) {
            found = true;
            TopTools_IndexedMapOfShape faces;
            TopExp::MapShapes(*shape, TopAbs_FACE, faces);
            if (faces.Extent() > kMaxQueryFaces) {
                tooMany = true;
            } else {
                rec.assign(static_cast<size_t>(faces.Extent()) * kFaceRecord, 0.0);
                for (int i = 1; i <= faces.Extent(); ++i) {
                    double* r = &rec[static_cast<size_t>(i - 1) * kFaceRecord];
                    const TopoDS_Face face = TopoDS::Face(faces(i));
                    BRepAdaptor_Surface surf(face);
                    GProp_GProps props;
                    BRepGProp::SurfaceProperties(face, props);
                    r[1] = props.Mass();
                    gp_Pnt c = props.CentreOfMass();
                    r[2] = c.X(); r[3] = c.Y(); r[4] = c.Z();
                    if (surf.GetType() == GeomAbs_Plane) {
                        r[0] = 0.0;
                        gp_Dir n = surf.Plane().Axis().Direction();
                        double sign = face.Orientation() == TopAbs_REVERSED ? -1.0 : 1.0;
                        r[5] = sign * n.X(); r[6] = sign * n.Y(); r[7] = sign * n.Z();
                    } else if (surf.GetType() == GeomAbs_Cylinder) {
                        r[0] = 1.0;
                        gp_Cylinder cyl = surf.Cylinder();
                        gp_Dir a = cyl.Axis().Direction();
                        r[5] = a.X(); r[6] = a.Y(); r[7] = a.Z();
                        r[8] = cyl.Location().X(); r[9] = cyl.Location().Y(); r[10] = cyl.Location().Z();
                        r[11] = cyl.Radius();
                    } else {
                        r[0] = 2.0;
                    }
                }
            }
        }
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("OCCT error reading face info: ") + e.GetMessageString());
        return nullptr;
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error reading face info: ") + e.what());
        return nullptr;
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error reading face info");
        return nullptr;
    }
    if (!found) {
        throwUnknownHandle(env, handle);
        return nullptr;
    }
    if (tooMany) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeShapeFaceInfo: shape has more than " + std::to_string(kMaxQueryFaces) + " faces");
        return nullptr;
    }
    jdoubleArray result = env->NewDoubleArray(static_cast<jsize>(rec.size()));
    if (result == nullptr) return nullptr;
    if (!rec.empty()) env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(rec.size()), rec.data());
    return result;
}

/** CSR layout: [faceCount, offsets (faceCount+1)..., edge indices...] into the global edge map. */
JNIEXPORT jintArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeShapeFaceEdges(JNIEnv* env, jobject /*self*/, jlong handle) {
    bool found = false;
    bool tooMany = false;
    std::vector<jint> csr;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        TopoDS_Shape* shape = findShapeLocked(handle);
        if (shape != nullptr) {
            found = true;
            TopTools_IndexedMapOfShape edges;
            TopExp::MapShapes(*shape, TopAbs_EDGE, edges);
            TopTools_IndexedMapOfShape faces;
            TopExp::MapShapes(*shape, TopAbs_FACE, faces);
            if (edges.Extent() > kMaxQueryEdges || faces.Extent() > kMaxQueryFaces) {
                tooMany = true;
            } else {
                std::vector<jint> offsets;
                std::vector<jint> indices;
                offsets.push_back(0);
                for (int f = 1; f <= faces.Extent(); ++f) {
                    TopTools_IndexedMapOfShape local;
                    TopExp::MapShapes(faces(f), TopAbs_EDGE, local);
                    for (int i = 1; i <= local.Extent(); ++i) {
                        int idx = edges.FindIndex(local(i));
                        if (idx > 0) indices.push_back(static_cast<jint>(idx - 1));
                    }
                    offsets.push_back(static_cast<jint>(indices.size()));
                }
                csr.push_back(static_cast<jint>(faces.Extent()));
                csr.insert(csr.end(), offsets.begin(), offsets.end());
                csr.insert(csr.end(), indices.begin(), indices.end());
            }
        }
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("OCCT error reading face edges: ") + e.GetMessageString());
        return nullptr;
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error reading face edges: ") + e.what());
        return nullptr;
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error reading face edges");
        return nullptr;
    }
    if (!found) {
        throwUnknownHandle(env, handle);
        return nullptr;
    }
    if (tooMany) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeShapeFaceEdges: shape exceeds the query limits (" + std::to_string(kMaxQueryEdges) + " edges / " +
                std::to_string(kMaxQueryFaces) + " faces)");
        return nullptr;
    }
    jintArray result = env->NewIntArray(static_cast<jsize>(csr.size()));
    if (result == nullptr) return nullptr;
    env->SetIntArrayRegion(result, 0, static_cast<jsize>(csr.size()), csr.data());
    return result;
}

static jlong extrudeRegionImpl(
    JNIEnv* env, jintArray loopSizes, jintArray segKinds, jdoubleArray segData, jdouble height,
    const NamingQuery* query, jobjectArray outMap) {
    if (!std::isfinite(height) || std::abs(height) <= kMinDimension || std::abs(height) > kMaxDimension) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeExtrudeRegion: height magnitude must be finite and within (" + std::to_string(kMinDimension) + ", " +
                std::to_string(kMaxDimension) + "], got " + std::to_string(height));
        return 0;
    }
    try {
        TopoDS_Face face;
        std::vector<gp_Pnt> samples;
        if (!buildRegionFace(env, loopSizes, segKinds, segData, "nativeExtrudeRegion", face, samples)) {
            return 0;
        }
        TopoDS_Shape result;
        std::vector<jint> map;
        if (!buildSweep(env, face, false, height, 0.0, gp::OX(), query, result, map)) {
            return 0;
        }
        if (!postCheckSolid(env, result, "nativeExtrudeRegion", "java/lang/IllegalArgumentException")) {
            return 0;
        }
        if (outMap != nullptr && !publishHistory(env, outMap, map)) {
            return 0;
        }
        return registerShape(std::move(result));
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("OCCT error extruding region: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error extruding region: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error extruding region");
    }
    return 0;
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeExtrudeRegion(
    JNIEnv* env, jobject /*self*/, jintArray loopSizes, jintArray segKinds, jdoubleArray segData, jdouble height) {
    return extrudeRegionImpl(env, loopSizes, segKinds, segData, height, nullptr, nullptr);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeExtrudeRegionNamed(
    JNIEnv* env, jobject /*self*/, jintArray loopSizes, jintArray segKinds, jdoubleArray segData, jdouble height,
    jdoubleArray vertexXy, jdoubleArray segQuery, jobjectArray outMap) {
    if (!checkHistoryHolder(env, outMap, "nativeExtrudeRegionNamed")) {
        return 0;
    }
    NamingQuery query;
    if (!readNamingQuery(env, vertexXy, segQuery, "nativeExtrudeRegionNamed", query)) {
        return 0;
    }
    return extrudeRegionImpl(env, loopSizes, segKinds, segData, height, &query, outMap);
}

// ------------------------------------------------------------------------------------------
// ADR-0108: sweep and loft. Limits hand-synchronized with dev.kstep.geometry.OcctKernel. Measured
// (OCCT 7.9.3, macOS arm64, scripts/interop/measure-sweep-loft.sh): profile features of 1e-5 or less
// crash (SIGSEGV), 1e-4 works; BRepAlgoAPI_Check costs ~1.8 s / 280 MB at 258 faces, ~7.5 s / 1.2 GB at 1026.
// ------------------------------------------------------------------------------------------
constexpr double kMinSweepLoftFeature = 1e-3;
constexpr int kMaxSweepPathSegments = 64;
constexpr int kMaxSweepLateralFaces = 256;
constexpr double kMaxSweepSlenderness = 1000.0;
constexpr double kSweepBendClearance = 1.05;
constexpr double kSweepTangentTolerance = 1e-7;
constexpr int kMaxLoftSections = 16;
constexpr int kMaxLoftSegments = 256;
constexpr int kMaxLoftLateralFaces = 256;
constexpr double kMaxLoftSlenderness = 1000.0;
constexpr double kMaxLoftScaleRatio = 1000.0;
// The native samples are coarser than Kotlin's, so the size-relative limits get this slack here.
constexpr double kSweepLoftNativeSlack = 1.05;

/** Rejects (IAE, returns false) a segment smaller than kMinSweepLoftFeature. Data was validated finite before. */
static bool checkSegmentSizes(
    JNIEnv* env, const std::vector<jint>& kinds, const std::vector<double>& data, const std::string& fn) {
    for (size_t s = 0; s < kinds.size(); ++s) {
        const double* d = &data[s * kSegmentRecord];
        double size = 0.0;
        if (kinds[s] == 2) {
            size = d[2];
        } else if (kinds[s] == 0) {
            size = std::hypot(d[2] - d[0], d[3] - d[1]);
        } else if (kinds[s] == 1) {
            size = std::hypot(d[4] - d[0], d[5] - d[1]);
        } else {
            continue;  // reported by the wire builder
        }
        if (!(size >= kMinSweepLoftFeature * (1.0 - 1e-9))) {
            throwJava(
                env, "java/lang/IllegalArgumentException",
                fn + ": profile segment " + std::to_string(s) + " is smaller than " + std::to_string(kMinSweepLoftFeature));
            return false;
        }
    }
    return true;
}

/** Mean width 2A/P of a wire with more than one edge; circles are covered by the radius floor. */
static bool wireThickEnough(const TopoDS_Wire& wire) {
    GProp_GProps lineProps;
    BRepGProp::LinearProperties(wire, lineProps);
    BRepBuilderAPI_MakeFace face(wire, Standard_True);
    if (!face.IsDone()) return false;
    GProp_GProps areaProps;
    BRepGProp::SurfaceProperties(face.Face(), areaProps);
    return 2.0 * std::abs(areaProps.Mass()) / lineProps.Mass() >= kMinSweepLoftFeature * 0.98;
}

/**
 * Common checks of sweep and loft: one solid, BRepCheck, positive volume, no self-interference. `inOut` is replaced by
 * the unwrapped solid; nothing is registered, so a named build can encode its generation map against exactly the shape
 * that is registered afterwards (ADR-0129).
 */
static bool checkSweptSolid(JNIEnv* env, TopoDS_Shape& inOut, const char* fnName) {
    const std::string fn(fnName);
    if (countSolids(inOut) != 1) {
        throwJava(env, "java/lang/IllegalArgumentException", fn + ": the result is not exactly one solid");
        return false;
    }
    inOut = unwrapSingleSolid(inOut);
    if (!postCheckSolid(env, inOut, fnName, "java/lang/IllegalArgumentException")) return false;
    // BRepCheck does not find intersecting faces. The result is fresh (shares nothing registered): no lock.
    BRepAlgoAPI_Check check(inOut, Standard_True, Standard_True);
    if (!check.IsValid()) {
        throwJava(env, "java/lang/IllegalArgumentException", fn + ": resulting solid intersects itself");
        return false;
    }
    return true;
}

/** Reports a failed generation-map encoding (1 = too large, 2 = a query matches nothing) as IAE. */
static bool reportGenerationStatus(JNIEnv* env, int status, const std::string& error) {
    if (status == 1) {
        throwJava(env, "java/lang/IllegalArgumentException", "generation map exceeds the size limit");
        return false;
    }
    if (status == 2) {
        throwJava(env, "java/lang/IllegalArgumentException", "generation map: " + error);
        return false;
    }
    return true;
}

/** Layout strides of the loft naming queries, hand-synchronized with OcctKernel (ADR-0129). */
constexpr int kLoftVertexQueryStride = 3;   // section, x, y
constexpr int kLoftSegmentQueryStride = 7;  // section, sx, sy, ex, ey, mx, my

/** Coordinate queries of one named loft: vertices (section x y) and segments (section sx sy ex ey mx my). */
struct LoftNamingQuery {
    std::vector<double> vertices;
    std::vector<double> segments;
};

/** Reads and validates the loft query arrays; `sections` is the loft's section count. Pending exception on false. */
static bool readLoftNamingQuery(
    JNIEnv* env, jdoubleArray verticesArr, jdoubleArray segmentsArr, const char* fnName, int sections,
    LoftNamingQuery& out) {
    const std::string fn(fnName);
    if (verticesArr == nullptr || segmentsArr == nullptr) {
        throwJava(env, "java/lang/NullPointerException", fn + ": naming queries must not be null");
        return false;
    }
    const jsize vLen = env->GetArrayLength(verticesArr);
    const jsize sLen = env->GetArrayLength(segmentsArr);
    if (vLen % kLoftVertexQueryStride != 0 || vLen / kLoftVertexQueryStride > kMaxNamingVertices) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            fn + ": vertex query must be section,x,y triples with at most " + std::to_string(kMaxNamingVertices) +
                " points");
        return false;
    }
    if (sLen % kLoftSegmentQueryStride != 0 || sLen / kLoftSegmentQueryStride > kMaxNamingSegments) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            fn + ": segment query must be 7 values per segment with at most " + std::to_string(kMaxNamingSegments) +
                " segments");
        return false;
    }
    if (vLen + sLen == 0) {
        throwJava(env, "java/lang/IllegalArgumentException", fn + ": naming query must not be empty");
        return false;
    }
    out.vertices.assign(static_cast<size_t>(vLen), 0.0);
    out.segments.assign(static_cast<size_t>(sLen), 0.0);
    if (vLen > 0) env->GetDoubleArrayRegion(verticesArr, 0, vLen, out.vertices.data());
    if (sLen > 0) env->GetDoubleArrayRegion(segmentsArr, 0, sLen, out.segments.data());
    if (env->ExceptionCheck()) return false;
    auto bad = [](double v) { return !std::isfinite(v) || std::abs(v) > kMaxAbsCoordinate; };
    auto badSection = [&](double v) { return !std::isfinite(v) || v != std::floor(v) || v < 0.0 || v >= sections; };
    auto reject = [&](const char* what) {
        throwJava(env, "java/lang/IllegalArgumentException", fn + ": " + what);
        return false;
    };
    for (size_t v = 0; v + 2 < out.vertices.size(); v += kLoftVertexQueryStride) {
        if (badSection(out.vertices[v])) return reject("naming query section must be an integer within the loft");
        if (bad(out.vertices[v + 1]) || bad(out.vertices[v + 2])) {
            return reject("naming query coordinates must be finite and bounded");
        }
    }
    for (size_t s = 0; s + 6 < out.segments.size(); s += kLoftSegmentQueryStride) {
        if (badSection(out.segments[s])) return reject("naming query section must be an integer within the loft");
        for (size_t k = 1; k <= 4; ++k) {
            if (bad(out.segments[s + k])) return reject("naming query coordinates must be finite and bounded");
        }
        const double mx = out.segments[s + 5];
        const double my = out.segments[s + 6];
        const bool midAbsent = std::isnan(mx) && std::isnan(my);
        if (!midAbsent && (bad(mx) || bad(my))) return reject("naming query midpoint must be finite or absent");
    }
    return true;
}

/**
 * Encodes the images of the queried section vertices (SIDE: `Generated(vertex)` edges) and section edges (START: edges
 * of the first cap that lie in the faces generated from a section-0 edge; END: the same for the last section) as
 * indices into the edge map of `result`. Same layout as encodeGeneration. A segment query on an inner section is an
 * error (it has no image of its own). Returns 0, 1 (too large) or 2 (`error` set). Fresh shapes: no lock needed.
 */
static int encodeLoftGeneration(
    BRepOffsetAPI_ThruSections& maker, const std::vector<TopoDS_Wire>& wires, const LoftNamingQuery& q,
    const TopoDS_Shape& result, std::vector<jint>& out, std::string& error) {
    TopTools_IndexedMapOfShape resultEdges;
    TopExp::MapShapes(result, TopAbs_EDGE, resultEdges);
    std::vector<TopTools_IndexedMapOfShape> verts(wires.size());
    std::vector<TopTools_IndexedMapOfShape> edges(wires.size());
    std::vector<double> zs(wires.size(), 0.0);
    for (size_t k = 0; k < wires.size(); ++k) {
        TopExp::MapShapes(wires[k], TopAbs_VERTEX, verts[k]);
        TopExp::MapShapes(wires[k], TopAbs_EDGE, edges[k]);
        if (verts[k].Extent() > 0) zs[k] = BRep_Tool::Pnt(TopoDS::Vertex(verts[k](1))).Z();
    }
    out.clear();
    const size_t vCount = q.vertices.size() / kLoftVertexQueryStride;
    out.push_back(static_cast<jint>(vCount));
    for (size_t i = 0; i < vCount; ++i) {
        const double* d = &q.vertices[i * kLoftVertexQueryStride];
        const size_t k = static_cast<size_t>(d[0]);
        int vi = 0;
        int status = findNamingVertex(verts[k], d[1], d[2], vi);
        if (status != 0) {
            error = std::string("vertex query ") + std::to_string(i) +
                (status == 1 ? " matches no vertex of its loft section" : " is ambiguous (two vertices within tolerance)");
            return 2;
        }
        std::vector<jint> images;
        const TopTools_ListOfShape& generated = maker.Generated(verts[k](vi));
        for (TopTools_ListOfShape::Iterator it(generated); it.More(); it.Next()) {
            if (it.Value().ShapeType() != TopAbs_EDGE) continue;
            collectResultEdges(it.Value(), resultEdges, images);
        }
        out.push_back(static_cast<jint>(images.size()));
        for (jint image : images) out.push_back(image);
        if (out.size() > kMaxHistoryInts) return 1;
    }
    const size_t sCount = q.segments.size() / kLoftSegmentQueryStride;
    out.push_back(static_cast<jint>(sCount));
    for (size_t i = 0; i < sCount; ++i) {
        const double* d = &q.segments[i * kLoftSegmentQueryStride];
        const size_t k = static_cast<size_t>(d[0]);
        if (k != 0 && k + 1 != wires.size()) {
            error = std::string("segment query ") + std::to_string(i) +
                " names an inner loft section (only the first and the last section have START / END images)";
            return 2;
        }
        TopoDS_Edge matched;
        if (matchProfileSegment(verts[k], edges[k], d + 1, zs[k], i, matched, error) != 0) return 2;
        std::vector<jint> lateral;
        const TopTools_ListOfShape& generated = maker.Generated(matched);
        for (TopTools_ListOfShape::Iterator it(generated); it.More(); it.Next()) {
            collectResultEdges(it.Value(), resultEdges, lateral);
        }
        std::vector<jint> cap;
        collectResultEdges(k == 0 ? maker.FirstShape() : maker.LastShape(), resultEdges, cap);
        std::vector<jint> images;
        for (jint c : cap) {
            if (std::find(lateral.begin(), lateral.end(), c) != lateral.end()) images.push_back(c);
        }
        const std::vector<jint> none;
        const std::vector<jint>& starts = k == 0 ? images : none;
        const std::vector<jint>& ends = k == 0 ? none : images;
        out.push_back(static_cast<jint>(starts.size()));
        for (jint image : starts) out.push_back(image);
        out.push_back(static_cast<jint>(ends.size()));
        for (jint image : ends) out.push_back(image);
        if (out.size() > kMaxHistoryInts) return 1;
    }
    return 0;
}

struct PathInfo {
    double length = 0.0;
    double minRadius = 0.0;  // 0 = no arc
};

static bool readSweepPath(
    JNIEnv* env, jdoubleArray startArr, jintArray kindsArr, jdoubleArray dataArr, int profileSegments,
    TopoDS_Wire& spine, PathInfo& info) {
    const std::string fn = "nativeSweepRegion";
    auto fail = [&](const std::string& msg) {
        throwJava(env, "java/lang/IllegalArgumentException", fn + ": " + msg);
        return false;
    };
    if (startArr == nullptr || kindsArr == nullptr || dataArr == nullptr) {
        throwJava(env, "java/lang/NullPointerException", fn + ": path arrays must not be null");
        return false;
    }
    const jsize n = env->GetArrayLength(kindsArr);
    if (n < 1 || n > kMaxSweepPathSegments) return fail("path must have 1.." + std::to_string(kMaxSweepPathSegments) + " segments");
    if (env->GetArrayLength(startArr) != 3 || env->GetArrayLength(dataArr) != n * 6) return fail("wrong path array length");
    if (static_cast<long long>(profileSegments) * n > kMaxSweepLateralFaces) {
        return fail("profile segments x path segments must be at most " + std::to_string(kMaxSweepLateralFaces));
    }
    double start[3];
    std::vector<jint> kinds(n);
    std::vector<double> data(static_cast<size_t>(n) * 6);
    env->GetDoubleArrayRegion(startArr, 0, 3, start);
    env->GetIntArrayRegion(kindsArr, 0, n, kinds.data());
    env->GetDoubleArrayRegion(dataArr, 0, n * 6, data.data());
    if (env->ExceptionCheck()) return false;
    auto bounded = [](double v) { return std::isfinite(v) && std::abs(v) <= kMaxAbsCoordinate; };
    for (double v : start) {
        if (!bounded(v)) return fail("path coordinates must be finite and in range");
    }
    for (double v : data) {
        if (!bounded(v)) return fail("path coordinates must be finite and in range");
    }
    if (std::abs(start[2]) > 1e-9) return fail("the path must start at z = 0");

    BRepBuilderAPI_MakeWire wire;
    const gp_Pnt origin(start[0], start[1], start[2]);
    gp_Pnt from = origin;
    gp_Vec previous(0.0, 0.0, 1.0);
    std::vector<gp_Pnt> points;
    for (jsize i = 0; i < n; ++i) {
        const double* d = &data[static_cast<size_t>(i) * 6];
        const gp_Pnt mid(d[0], d[1], d[2]);
        const gp_Pnt end(d[3], d[4], d[5]);
        const std::string where = "path segment " + std::to_string(i);
        if (!(from.Distance(end) >= kMinSweepLoftFeature * (1.0 - 1e-9))) return fail(where + " is too short");
        gp_Vec head;
        gp_Vec tail;
        if (kinds[i] == 0) {
            BRepBuilderAPI_MakeEdge edge(from, end);
            if (!edge.IsDone()) return fail(where + " could not be built");
            wire.Add(edge.Edge());
            head = tail = gp_Vec(from, end);
            info.length += from.Distance(end);
        } else if (kinds[i] == 1) {
            if (from.Distance(mid) <= kRegionContinuityTolerance || mid.Distance(end) <= kRegionContinuityTolerance) {
                return fail(where + " has coincident arc points");
            }
            GC_MakeArcOfCircle arc(from, mid, end);
            if (!arc.IsDone()) return fail(where + " is not a valid three-point arc");
            Handle(Geom_TrimmedCurve) curve = arc.Value();
            Handle(Geom_Circle) circle = Handle(Geom_Circle)::DownCast(curve->BasisCurve());
            if (circle.IsNull()) return fail(where + " is not a circular arc");
            const double radius = circle->Radius();
            if (!(radius > kMinDimension && radius <= kMaxDimension)) return fail(where + " radius out of range");
            gp_Pnt p;
            curve->D1(curve->FirstParameter(), p, head);
            curve->D1(curve->LastParameter(), p, tail);
            BRepBuilderAPI_MakeEdge edge(curve, curve->FirstParameter(), curve->LastParameter());
            if (!edge.IsDone()) return fail(where + " could not be built");
            wire.Add(edge.Edge());
            info.length += radius * (curve->LastParameter() - curve->FirstParameter());
            if (info.minRadius == 0.0 || radius < info.minRadius) info.minRadius = radius;
            points.push_back(mid);
        } else {
            return fail("path segment kind must be 0 (line) or 1 (arc)");
        }
        // The tangent tolerance is doubled natively: Kotlin computes the same angles from its own arc centres.
        if (!(previous.Dot(head) > 0.0) ||
            previous.Normalized().Crossed(head.Normalized()).Magnitude() > 2.0 * kSweepTangentTolerance) {
            return fail(i == 0 ? "the path must start with tangent +Z" : where + " starts with a corner");
        }
        previous = tail;
        points.push_back(end);
        from = end;
    }
    double extent = 0.0;
    for (const gp_Pnt& p : points) extent = std::max(extent, origin.Distance(p));
    const double tolerance = std::max(kRegionContinuityTolerance, 1e-9 * extent);
    double ux = 0.0;
    double uy = 0.0;
    for (const gp_Pnt& p : points) {
        const double dx = p.X() - origin.X();
        const double dy = p.Y() - origin.Y();
        const double l = std::hypot(dx, dy);
        if (ux == 0.0 && uy == 0.0) {
            if (l > tolerance) {
                ux = dx / l;
                uy = dy / l;
            }
        } else if (std::abs(ux * dy - uy * dx) > 2.0 * tolerance) {
            return fail("the path is not planar");
        }
    }
    if (!(info.length <= kMaxDimension)) return fail("path is too long");
    if (!wire.IsDone()) return fail("failed to assemble the path wire");
    spine = wire.Wire();
    return true;
}

/** Copies the region arrays for the size checks (buildRegionFace has already validated them). */
static void copyRegionArrays(
    JNIEnv* env, jintArray kindsArr, jdoubleArray dataArr, std::vector<jint>& kinds, std::vector<double>& data) {
    kinds.resize(env->GetArrayLength(kindsArr));
    data.resize(env->GetArrayLength(dataArr));
    env->GetIntArrayRegion(kindsArr, 0, static_cast<jsize>(kinds.size()), kinds.data());
    env->GetDoubleArrayRegion(dataArr, 0, static_cast<jsize>(data.size()), data.data());
}

/** The ONE construction path of sweepRegion (plain, query == nullptr) and sweepRegionNamed (ADR-0129). */
static jlong sweepRegionImpl(
    JNIEnv* env, jintArray loopSizes, jintArray segKinds, jdoubleArray segData, jdoubleArray pathStart,
    jintArray pathKinds, jdoubleArray pathData, const NamingQuery* query, jobjectArray outMap) {
    try {
        TopoDS_Face face;
        std::vector<gp_Pnt> samples;
        if (!buildRegionFace(env, loopSizes, segKinds, segData, "nativeSweepRegion", face, samples)) return 0;
        std::vector<jint> kinds;
        std::vector<double> data;
        copyRegionArrays(env, segKinds, segData, kinds, data);
        if (!checkSegmentSizes(env, kinds, data, "nativeSweepRegion")) return 0;
        auto fail = [&](const std::string& msg) {
            throwJava(env, "java/lang/IllegalArgumentException", "nativeSweepRegion: " + msg);
            return static_cast<jlong>(0);
        };
        for (TopExp_Explorer ex(face, TopAbs_WIRE); ex.More(); ex.Next()) {
            int edges = 0;
            for (TopExp_Explorer e(ex.Current(), TopAbs_EDGE); e.More(); e.Next()) ++edges;
            if (edges > 1 && !wireThickEnough(TopoDS::Wire(ex.Current()))) return fail("a profile loop is too thin");
        }
        TopoDS_Wire spine;
        PathInfo info;
        if (!readSweepPath(env, pathStart, pathKinds, pathData, static_cast<int>(kinds.size()), spine, info)) return 0;
        double start[3];
        env->GetDoubleArrayRegion(pathStart, 0, 3, start);
        double reach = 0.0;
        double minX = samples.front().X(), maxX = minX, minY = samples.front().Y(), maxY = minY;
        for (const gp_Pnt& p : samples) {
            reach = std::max(reach, std::hypot(p.X() - start[0], p.Y() - start[1]));
            minX = std::min(minX, p.X());
            maxX = std::max(maxX, p.X());
            minY = std::min(minY, p.Y());
            maxY = std::max(maxY, p.Y());
        }
        const double halfExtent = std::max(maxX - minX, maxY - minY) / 2.0;
        if (info.minRadius != 0.0 && info.minRadius < reach * kSweepBendClearance * (1.0 - 1e-9)) {
            return fail("the path bends too tightly for the profile");
        }
        if (info.length > kMaxSweepSlenderness * halfExtent * kSweepLoftNativeSlack) return fail("the sweep is too slender");
        BRepOffsetAPI_MakePipe maker(spine, face);
        maker.Build();
        if (!maker.IsDone()) {
            throwJava(env, "java/lang/IllegalStateException", "OCCT could not sweep the region");
            return 0;
        }
        TopoDS_Shape result = maker.Shape();
        if (!checkSweptSolid(env, result, "nativeSweepRegion")) return 0;
        if (query != nullptr) {
            std::vector<jint> map;
            std::string error;
            const int status = encodeGeneration(maker, face, *query, result, map, error);
            if (!reportGenerationStatus(env, status, error)) return 0;
            if (outMap != nullptr && !publishHistory(env, outMap, map)) return 0;
        }
        return registerShape(std::move(result));
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("OCCT error sweeping region: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error sweeping region: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error sweeping region");
    }
    return 0;
}

/** The ONE construction path of loft (plain, query == nullptr) and loftNamed (ADR-0129). */
static jlong loftImpl(
    JNIEnv* env, jintArray sizesArr, jintArray kindsArr, jdoubleArray dataArr, jdoubleArray zsArr, jboolean ruled,
    const LoftNamingQuery* query, jobjectArray outMap) {
    auto fail = [&](const std::string& msg) {
        throwJava(env, "java/lang/IllegalArgumentException", "nativeLoft: " + msg);
        return false;
    };
    try {
        if (sizesArr == nullptr || kindsArr == nullptr || dataArr == nullptr || zsArr == nullptr) {
            throwJava(env, "java/lang/NullPointerException", "nativeLoft: arrays must not be null");
            return 0;
        }
        const jsize n = env->GetArrayLength(sizesArr);
        const jsize segments = env->GetArrayLength(kindsArr);
        if (n < 2 || n > kMaxLoftSections) return fail("a loft needs 2.." + std::to_string(kMaxLoftSections) + " sections");
        if (segments < n || segments > kMaxLoftSegments) return fail("segment count out of range");
        if (env->GetArrayLength(zsArr) != n || env->GetArrayLength(dataArr) != segments * kSegmentRecord) {
            return fail("wrong array length");
        }
        std::vector<jint> sizes(n);
        std::vector<double> zs(n);
        std::vector<jint> kinds;
        std::vector<double> data;
        env->GetIntArrayRegion(sizesArr, 0, n, sizes.data());
        env->GetDoubleArrayRegion(zsArr, 0, n, zs.data());
        copyRegionArrays(env, kindsArr, dataArr, kinds, data);
        if (env->ExceptionCheck()) return 0;
        long long total = 0;
        bool sameCount = true;
        for (jint size : sizes) {
            if (size < 1 || size > segments) return fail("every section needs between one and all segments");
            total += size;
            sameCount = sameCount && size == sizes[0];
        }
        if (total != segments) return fail("section sizes must sum to the segment count");
        const long long perSpan = sameCount ? sizes[0] : segments;
        if ((n - 1) * perSpan > kMaxLoftLateralFaces) return fail("too many lateral faces");
        for (double v : data) {
            if (!std::isfinite(v) || std::abs(v) > kMaxAbsCoordinate) return fail("segment data must be finite and in range");
        }
        for (jsize i = 0; i < n; ++i) {
            if (!std::isfinite(zs[i]) || std::abs(zs[i]) > kMaxAbsCoordinate) return fail("z must be finite and in range");
            if (i > 0 && !(zs[i] - zs[i - 1] >= kMinSweepLoftFeature * (1.0 - 1e-9))) return fail("z must strictly increase");
        }
        if (!checkSegmentSizes(env, kinds, data, "nativeLoft")) return 0;
        for (jint s = 0; s < segments; ++s) {
            if (kinds[s] == 2 && data[static_cast<size_t>(s) * kSegmentRecord + 2] > kMaxDimension) return fail("radius too large");
        }
        BRepOffsetAPI_ThruSections maker(Standard_True, ruled == JNI_TRUE, 1e-6);
        std::vector<TopoDS_Wire> sectionWires;
        int segIndex = 0;
        double smallest = 0.0;
        double largest = 0.0;
        double span = 0.0;
        gp_Pnt previousCenter;
        for (jsize i = 0; i < n; ++i) {
            RegionLoop loop;
            if (!buildLoopWire(fail, kinds, data, segIndex, sizes[i], static_cast<int>(i), zs[i], loop)) return 0;
            if (sizes[i] > 1 && !wireThickEnough(loop.wire)) return fail("a section is too thin");
            double minX = loop.samples.front().X(), maxX = minX, minY = loop.samples.front().Y(), maxY = minY;
            for (const gp_Pnt& p : loop.samples) {
                minX = std::min(minX, p.X());
                maxX = std::max(maxX, p.X());
                minY = std::min(minY, p.Y());
                maxY = std::max(maxY, p.Y());
            }
            const double extent = std::max(maxX - minX, maxY - minY);
            const gp_Pnt center((minX + maxX) / 2.0, (minY + maxY) / 2.0, zs[i]);
            if (i > 0) span += center.Distance(previousCenter);
            previousCenter = center;
            smallest = i == 0 ? extent : std::min(smallest, extent);
            largest = std::max(largest, extent);
            TopoDS_Wire wire = loop.wire;
            if (loop.signedArea < 0.0) wire.Reverse();
            maker.AddWire(wire);
            sectionWires.push_back(wire);
        }
        if (largest > kMaxLoftScaleRatio * smallest * kSweepLoftNativeSlack) return fail("section sizes differ too much");
        if (span > kMaxLoftSlenderness * smallest * kSweepLoftNativeSlack) return fail("the loft is too slender");
        maker.CheckCompatibility(Standard_True);
        maker.Build();
        if (!maker.IsDone() || maker.GetStatus() != BRepFill_ThruSectionErrorStatus_Done) {
            throwJava(env, "java/lang/IllegalStateException", "OCCT could not loft the sections");
            return 0;
        }
        TopoDS_Shape result = maker.Shape();
        if (!checkSweptSolid(env, result, "nativeLoft")) return 0;
        if (query != nullptr) {
            std::vector<jint> map;
            std::string error;
            const int status = encodeLoftGeneration(maker, sectionWires, *query, result, map, error);
            if (!reportGenerationStatus(env, status, error)) return 0;
            if (outMap != nullptr && !publishHistory(env, outMap, map)) return 0;
        }
        return registerShape(std::move(result));
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("OCCT error lofting: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error lofting: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error lofting");
    }
    return 0;
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeSweepRegion(
    JNIEnv* env, jobject /*self*/, jintArray loopSizes, jintArray segKinds, jdoubleArray segData, jdoubleArray pathStart,
    jintArray pathKinds, jdoubleArray pathData) {
    return sweepRegionImpl(env, loopSizes, segKinds, segData, pathStart, pathKinds, pathData, nullptr, nullptr);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeSweepRegionNamed(
    JNIEnv* env, jobject /*self*/, jintArray loopSizes, jintArray segKinds, jdoubleArray segData, jdoubleArray pathStart,
    jintArray pathKinds, jdoubleArray pathData, jdoubleArray vertexXy, jdoubleArray segQuery, jobjectArray outMap) {
    if (!checkHistoryHolder(env, outMap, "nativeSweepRegionNamed")) return 0;
    NamingQuery query;
    if (!readNamingQuery(env, vertexXy, segQuery, "nativeSweepRegionNamed", query)) return 0;
    return sweepRegionImpl(env, loopSizes, segKinds, segData, pathStart, pathKinds, pathData, &query, outMap);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeLoft(
    JNIEnv* env, jobject /*self*/, jintArray loopSizes, jintArray segKinds, jdoubleArray segData, jdoubleArray zs,
    jboolean ruled) {
    return loftImpl(env, loopSizes, segKinds, segData, zs, ruled, nullptr, nullptr);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeLoftNamed(
    JNIEnv* env, jobject /*self*/, jintArray loopSizes, jintArray segKinds, jdoubleArray segData, jdoubleArray zs,
    jboolean ruled, jdoubleArray vertexQuery, jdoubleArray segQuery, jobjectArray outMap) {
    if (!checkHistoryHolder(env, outMap, "nativeLoftNamed")) return 0;
    if (loopSizes == nullptr) {
        throwJava(env, "java/lang/NullPointerException", "nativeLoftNamed: arrays must not be null");
        return 0;
    }
    LoftNamingQuery query;
    if (!readLoftNamingQuery(
            env, vertexQuery, segQuery, "nativeLoftNamed", static_cast<int>(env->GetArrayLength(loopSizes)), query)) {
        return 0;
    }
    return loftImpl(env, loopSizes, segKinds, segData, zs, ruled, &query, outMap);
}

static jlong revolveRegionImpl(
    JNIEnv* env, jintArray loopSizes, jintArray segKinds, jdoubleArray segData, jdouble angleDeg, jint axis,
    const RevolveLine2d* line, const NamingQuery* query, jobjectArray outMap) {
    const std::string fn = line != nullptr ? "nativeRevolveRegionLine" : "nativeRevolveRegion";
    if (!std::isfinite(angleDeg) || angleDeg < kMinRevolveAngleDeg || angleDeg > kMaxRevolveAngleDeg) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            fn + ": angle must be finite and within [" + std::to_string(kMinRevolveAngleDeg) + ", " +
                std::to_string(kMaxRevolveAngleDeg) + "] degrees, got " + std::to_string(angleDeg));
        return 0;
    }
    if (line == nullptr && axis != 0 && axis != 1) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeRevolveRegion: axis must be 0 (X) or 1 (Y), got " + std::to_string(axis));
        return 0;
    }
    try {
        TopoDS_Face face;
        std::vector<gp_Pnt> samples;
        if (!buildRegionFace(env, loopSizes, segKinds, segData, fn.c_str(), face, samples)) {
            return 0;
        }
        bool anyPositive = false;
        bool anyNegative = false;
        for (const gp_Pnt& p : samples) {
            if (line != nullptr) break;
            double c = axis == 1 ? p.X() : p.Y();
            if (c > 1e-9) anyPositive = true;
            if (c < -1e-9) anyNegative = true;
        }
        if (anyPositive && anyNegative) {
            throwJava(
                env, "java/lang/IllegalArgumentException",
                std::string("nativeRevolveRegion: region crosses the rotation axis (all ") + (axis == 1 ? "x" : "y") +
                    " coordinates must have the same sign)");
            return 0;
        }
        if (line != nullptr) {
            std::vector<std::pair<double, double>> points;
            for (const gp_Pnt& p : samples) points.emplace_back(p.X(), p.Y());
            if (!checkLineSides(env, *line, points, fn, "region")) {
                return 0;
            }
        }
        TopoDS_Shape result;
        std::vector<jint> map;
        const gp_Ax1 rotationAxis =
            line != nullptr ? toAx1(*line) : gp_Ax1(gp::Origin(), axis == 1 ? gp::DY() : gp::DX());
        if (!buildSweep(env, face, true, 0.0, angleDeg, rotationAxis, query, result, map)) {
            return 0;
        }
        if (!postCheckSolid(env, result, fn.c_str(), "java/lang/IllegalArgumentException")) {
            return 0;
        }
        if (outMap != nullptr && !publishHistory(env, outMap, map)) {
            return 0;
        }
        return registerShape(std::move(result));
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("OCCT error revolving region: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error revolving region: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error revolving region");
    }
    return 0;
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeRevolveRegion(
    JNIEnv* env, jobject /*self*/, jintArray loopSizes, jintArray segKinds, jdoubleArray segData, jdouble angleDeg,
    jint axis) {
    return revolveRegionImpl(env, loopSizes, segKinds, segData, angleDeg, axis, nullptr, nullptr, nullptr);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeRevolveRegionNamed(
    JNIEnv* env, jobject /*self*/, jintArray loopSizes, jintArray segKinds, jdoubleArray segData, jdouble angleDeg,
    jint axis, jdoubleArray vertexXy, jdoubleArray segQuery, jobjectArray outMap) {
    if (!checkHistoryHolder(env, outMap, "nativeRevolveRegionNamed")) {
        return 0;
    }
    NamingQuery query;
    if (!readNamingQuery(env, vertexXy, segQuery, "nativeRevolveRegionNamed", query)) {
        return 0;
    }
    return revolveRegionImpl(env, loopSizes, segKinds, segData, angleDeg, axis, nullptr, &query, outMap);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeRevolveRegionLine(
    JNIEnv* env, jobject /*self*/, jintArray loopSizes, jintArray segKinds, jdoubleArray segData, jdouble angleDeg,
    jdouble ox, jdouble oy, jdouble dx, jdouble dy) {
    RevolveLine2d line;
    if (!readRevolveLine(env, ox, oy, dx, dy, "nativeRevolveRegionLine", line)) {
        return 0;
    }
    return revolveRegionImpl(env, loopSizes, segKinds, segData, angleDeg, 0, &line, nullptr, nullptr);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeRevolveRegionLineNamed(
    JNIEnv* env, jobject /*self*/, jintArray loopSizes, jintArray segKinds, jdoubleArray segData, jdouble angleDeg,
    jdouble ox, jdouble oy, jdouble dx, jdouble dy, jdoubleArray vertexXy, jdoubleArray segQuery,
    jobjectArray outMap) {
    if (!checkHistoryHolder(env, outMap, "nativeRevolveRegionLineNamed")) {
        return 0;
    }
    NamingQuery query;
    if (!readNamingQuery(env, vertexXy, segQuery, "nativeRevolveRegionLineNamed", query)) {
        return 0;
    }
    RevolveLine2d line;
    if (!readRevolveLine(env, ox, oy, dx, dy, "nativeRevolveRegionLineNamed", line)) {
        return 0;
    }
    return revolveRegionImpl(env, loopSizes, segKinds, segData, angleDeg, 0, &line, &query, outMap);
}

/** Number of shapes currently registered (test-only: handle hygiene). */
JNIEXPORT jint JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeLiveShapeCount(JNIEnv* env, jobject /*self*/) {
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        return static_cast<jint>(g_shapes.size());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error counting shapes: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error counting shapes");
    }
    return 0;
}

// ------------------------------------------------------------------------------------------
// Welle M (multi-body results). See docs/adr/ADR-0032-sketch-extensions.adoc.
// ------------------------------------------------------------------------------------------
constexpr jsize kMaxCompoundParts = 32;
constexpr jsize kMaxSolidSummaries = 1024;

/**
 * Combines 1..32 registered single-solid shapes into ONE compound of independent copies. The parts must
 * be pairwise separated by more than Precision::Confusion() -- touching or overlapping solids are
 * rejected (IllegalArgumentException), so the compound is a set of disjoint bodies.
 *
 * With `outMap` (ADR-0110) it also publishes `[partCount, (nEdges_k, compoundIndex...)*]`: for every edge i of part k
 * (indexing of `TopExp::MapShapes(part, TopAbs_EDGE)`) the 0-based index of its copy in the compound, taken from the
 * Copy history (never from offset arithmetic). The mapping must be total, injective and cover every compound edge.
 */
static jlong makeCompoundImpl(JNIEnv* env, jlongArray handles, jobjectArray outMap, const char* fnName) {
    const std::string name(fnName);
    if (handles == nullptr) {
        throwJava(env, "java/lang/NullPointerException", name + ": handles must not be null");
        return 0;
    }
    jsize n = env->GetArrayLength(handles);
    if (n < 1 || n > kMaxCompoundParts) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            name + ": between 1 and " + std::to_string(kMaxCompoundParts) + " parts are required, got " +
                std::to_string(n));
        return 0;
    }
    std::vector<jlong> ids(static_cast<size_t>(n));
    env->GetLongArrayRegion(handles, 0, n, ids.data());
    if (env->ExceptionCheck()) {
        return 0;
    }
    try {
        std::vector<TopoDS_Shape> copies;
        copies.reserve(static_cast<size_t>(n));
        bool allFound = true;
        jlong missing = 0;
        bool notSingle = false;
        bool mapTooLarge = false;
        // Per part: the copy of each of its edges, in the part's own edge order (ADR-0110).
        std::vector<std::vector<TopoDS_Shape>> edgeCopies;
        size_t mapSize = 1;
        {
            std::lock_guard<std::mutex> lock(g_mutex);
            for (jlong id : ids) {
                TopoDS_Shape* shape = findShapeLocked(id);
                if (shape == nullptr) {
                    allFound = false;
                    missing = id;
                    break;
                }
                if (countSolids(*shape) != 1) {
                    notSingle = true;
                    break;
                }
                // Independent copy: the compound must share no TShape with a registered shape (mesh
                // generation mutates TShapes under g_mutex).
                BRepBuilderAPI_Copy copier(unwrapSingleSolid(*shape), Standard_True, Standard_False);
                copies.push_back(copier.Shape());
                if (outMap != nullptr) {
                    TopTools_IndexedMapOfShape partEdges;
                    TopExp::MapShapes(*shape, TopAbs_EDGE, partEdges);
                    mapSize += 1 + static_cast<size_t>(partEdges.Extent());
                    if (mapSize > kMaxHistoryInts) {
                        mapTooLarge = true;
                        break;
                    }
                    std::vector<TopoDS_Shape> images;
                    images.reserve(static_cast<size_t>(partEdges.Extent()));
                    for (int e = 1; e <= partEdges.Extent(); ++e) {
                        images.push_back(copier.ModifiedShape(partEdges(e)));
                    }
                    edgeCopies.push_back(std::move(images));
                }
            }
        }
        if (!allFound) {
            throwUnknownHandle(env, missing);
            return 0;
        }
        if (notSingle) {
            throwJava(env, "java/lang/IllegalArgumentException", name + ": every part must be exactly one solid");
            return 0;
        }
        if (mapTooLarge) {
            throwJava(env, "java/lang/IllegalArgumentException", name + ": the edge map exceeds the size limit");
            return 0;
        }
        // Pairwise separation: bounding boxes first, exact distance only for boxes that overlap.
        std::vector<Bnd_Box> boxes(copies.size());
        for (size_t i = 0; i < copies.size(); ++i) {
            BRepBndLib::Add(copies[i], boxes[i]);
            boxes[i].SetGap(Precision::Confusion());
        }
        for (size_t i = 0; i < copies.size(); ++i) {
            for (size_t j = i + 1; j < copies.size(); ++j) {
                if (boxes[i].IsOut(boxes[j])) {
                    continue;
                }
                BRepExtrema_DistShapeShape dist(copies[i], copies[j]);
                if (!dist.IsDone() || dist.Value() <= Precision::Confusion()) {
                    throwJava(
                        env, "java/lang/IllegalArgumentException",
                        name + ": solids " + std::to_string(i) + " and " + std::to_string(j) +
                            " touch or overlap");
                    return 0;
                }
            }
        }
        BRep_Builder builder;
        TopoDS_Compound compound;
        builder.MakeCompound(compound);
        for (const TopoDS_Shape& part : copies) {
            builder.Add(compound, part);
        }
        TopoDS_Shape result(compound);
        if (countSolids(result) != static_cast<int>(n)) {
            throwJava(env, "java/lang/IllegalStateException", name + ": unexpected solid count");
            return 0;
        }
        if (!postCheckSolid(env, result, fnName, "java/lang/IllegalArgumentException")) {
            return 0;
        }
        if (outMap != nullptr) {
            // `result` is not registered yet and shares no TShape with a registered shape: no lock needed.
            TopTools_IndexedMapOfShape compoundEdges;
            TopExp::MapShapes(result, TopAbs_EDGE, compoundEdges);
            std::vector<bool> used(static_cast<size_t>(compoundEdges.Extent()), false);
            std::vector<jint> map;
            map.reserve(mapSize);
            map.push_back(static_cast<jint>(n));
            size_t total = 0;
            bool consistent = edgeCopies.size() == static_cast<size_t>(n);
            for (const auto& part : edgeCopies) {
                map.push_back(static_cast<jint>(part.size()));
                for (const TopoDS_Shape& image : part) {
                    const int idx = compoundEdges.FindIndex(image);
                    if (idx <= 0 || used[static_cast<size_t>(idx - 1)]) {
                        consistent = false;
                        break;
                    }
                    used[static_cast<size_t>(idx - 1)] = true;
                    map.push_back(static_cast<jint>(idx - 1));
                    ++total;
                }
                if (!consistent) break;
            }
            if (!consistent || total != static_cast<size_t>(compoundEdges.Extent())) {
                throwJava(env, "java/lang/IllegalStateException", name + ": the edge copies do not match the compound one-to-one");
                return 0;
            }
            if (!publishHistory(env, outMap, map)) {
                return 0;
            }
        }
        return registerShape(std::move(result));
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("OCCT error building compound: ") + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error building compound: ") + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error building compound");
    }
    return 0;
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeMakeCompound(JNIEnv* env, jobject /*self*/, jlongArray handles) {
    return makeCompoundImpl(env, handles, nullptr, "nativeMakeCompound");
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeMakeCompoundMapped(
    JNIEnv* env, jobject /*self*/, jlongArray handles, jobjectArray outMap) {
    if (!checkHistoryHolder(env, outMap, "nativeMakeCompoundMapped")) {
        return 0;
    }
    return makeCompoundImpl(env, handles, outMap, "nativeMakeCompoundMapped");
}

/** Per-solid summary of a shape: [volume, faceCount] for each solid, at most 1024 solids. */
JNIEXPORT jdoubleArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeSolidSummaries(JNIEnv* env, jobject /*self*/, jlong handle) {
    std::vector<jdouble> out;
    bool found = true;
    bool tooMany = false;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        TopoDS_Shape* shape = findShapeLocked(handle);
        if (shape == nullptr) {
            found = false;
        } else if (countSolids(*shape) > kMaxSolidSummaries) {
            tooMany = true;
        } else {
            for (TopExp_Explorer ex(*shape, TopAbs_SOLID); ex.More(); ex.Next()) {
                GProp_GProps props;
                BRepGProp::VolumeProperties(ex.Current(), props);
                TopTools_IndexedMapOfShape faces;
                TopExp::MapShapes(ex.Current(), TopAbs_FACE, faces);
                out.push_back(props.Mass());
                out.push_back(static_cast<jdouble>(faces.Extent()));
            }
        }
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("OCCT error summarising solids: ") + e.GetMessageString());
        return nullptr;
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error summarising solids: ") + e.what());
        return nullptr;
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error summarising solids");
        return nullptr;
    }
    if (!found) {
        throwUnknownHandle(env, handle);
        return nullptr;
    }
    if (tooMany) {
        throwJava(env, "java/lang/IllegalArgumentException", "nativeSolidSummaries: more than 1024 solids");
        return nullptr;
    }
    jdoubleArray result = env->NewDoubleArray(static_cast<jsize>(out.size()));
    if (result == nullptr) return nullptr;
    env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
    return result;
}

// ------------------------------------------------------------------------------------------
// Welle Q (ADR-0037): vertex and distance queries, shell (hollowing). Same invariants as the rest of this file:
// every dereference of a registry shape inside ONE g_mutex critical section; throwJava()/NewXArray()/
// registerShape() only OUTSIDE it; nothing is registered on a failure path. Vertex order =
// TopExp::MapShapes(TopAbs_VERTEX). Hand-synchronized with dev.kstep.geometry.OcctKernel's MAX_QUERY_VERTICES /
// MAX_NEAREST_CANDIDATES / MAX_SHELL_INPUT_FACES / MAX_SHELL_OPEN_FACES and with ShellDirection.
// ------------------------------------------------------------------------------------------
constexpr int kMaxQueryVertices = 20000;
constexpr int kMaxNearestCandidates = 20000;  // 9 744 point-to-edge queries: 29 ms (OCCT 7.9.3, ADR-0037)
constexpr int kMaxShellInputFaces = 200;      // shell of a 200-face prism: 0.54 s, of a 400-face prism 2.0 s
constexpr int kMaxShellOpenFaces = 64;
constexpr int kShellInward = 0;
constexpr int kShellOutward = 1;
constexpr int kDistanceKindEdge = 1;
constexpr int kDistanceKindFace = 2;

JNIEXPORT jdoubleArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeShapeVertexInfo(JNIEnv* env, jobject /*self*/, jlong handle) {
    bool found = false;
    bool tooMany = false;
    std::vector<double> rec;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        TopoDS_Shape* shape = findShapeLocked(handle);
        if (shape != nullptr) {
            found = true;
            TopTools_IndexedMapOfShape vertices;
            TopExp::MapShapes(*shape, TopAbs_VERTEX, vertices);
            if (vertices.Extent() > kMaxQueryVertices) {
                tooMany = true;
            } else {
                rec.reserve(static_cast<size_t>(vertices.Extent()) * 3);
                for (int i = 1; i <= vertices.Extent(); ++i) {
                    const gp_Pnt p = BRep_Tool::Pnt(TopoDS::Vertex(vertices(i)));
                    rec.push_back(p.X());
                    rec.push_back(p.Y());
                    rec.push_back(p.Z());
                }
            }
        }
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("OCCT error reading vertex info: ") + e.GetMessageString());
        return nullptr;
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error reading vertex info: ") + e.what());
        return nullptr;
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error reading vertex info");
        return nullptr;
    }
    if (!found) {
        throwUnknownHandle(env, handle);
        return nullptr;
    }
    if (tooMany) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeShapeVertexInfo: shape has more than " + std::to_string(kMaxQueryVertices) + " vertices");
        return nullptr;
    }
    jdoubleArray result = env->NewDoubleArray(static_cast<jsize>(rec.size()));
    if (result == nullptr) return nullptr;
    if (!rec.empty()) env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(rec.size()), rec.data());
    return result;
}

/**
 * CSR layout: [vertexCount, offsets (vertexCount + 1)..., edge indices...]. The vertex order is the vertex map's, NOT
 * the key order of the ancestor map (which TopExp::MapShapesAndAncestors does not promise to equal): each vertex is
 * looked up in the ancestor map by key. Edge indices are ascending and free of duplicates.
 */
JNIEXPORT jintArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeShapeVertexEdges(JNIEnv* env, jobject /*self*/, jlong handle) {
    bool found = false;
    bool tooMany = false;
    std::vector<jint> csr;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        TopoDS_Shape* shape = findShapeLocked(handle);
        if (shape != nullptr) {
            found = true;
            TopTools_IndexedMapOfShape vertices;
            TopExp::MapShapes(*shape, TopAbs_VERTEX, vertices);
            TopTools_IndexedMapOfShape edges;
            TopExp::MapShapes(*shape, TopAbs_EDGE, edges);
            if (vertices.Extent() > kMaxQueryVertices || edges.Extent() > kMaxQueryEdges) {
                tooMany = true;
            } else {
                TopTools_IndexedDataMapOfShapeListOfShape ancestors;
                TopExp::MapShapesAndAncestors(*shape, TopAbs_VERTEX, TopAbs_EDGE, ancestors);
                std::vector<jint> offsets;
                std::vector<jint> indices;
                offsets.push_back(0);
                for (int v = 1; v <= vertices.Extent(); ++v) {
                    std::vector<jint> local;
                    if (ancestors.Contains(vertices(v))) {
                        for (TopTools_ListOfShape::Iterator it(ancestors.FindFromKey(vertices(v))); it.More(); it.Next()) {
                            const int idx = edges.FindIndex(it.Value());
                            if (idx > 0) local.push_back(static_cast<jint>(idx - 1));
                        }
                    }
                    std::sort(local.begin(), local.end());
                    local.erase(std::unique(local.begin(), local.end()), local.end());
                    indices.insert(indices.end(), local.begin(), local.end());
                    offsets.push_back(static_cast<jint>(indices.size()));
                }
                csr.push_back(static_cast<jint>(vertices.Extent()));
                csr.insert(csr.end(), offsets.begin(), offsets.end());
                csr.insert(csr.end(), indices.begin(), indices.end());
            }
        }
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("OCCT error reading vertex edges: ") + e.GetMessageString());
        return nullptr;
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error reading vertex edges: ") + e.what());
        return nullptr;
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error reading vertex edges");
        return nullptr;
    }
    if (!found) {
        throwUnknownHandle(env, handle);
        return nullptr;
    }
    if (tooMany) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeShapeVertexEdges: shape exceeds the query limits (" + std::to_string(kMaxQueryVertices) + " vertices / " +
                std::to_string(kMaxQueryEdges) + " edges)");
        return nullptr;
    }
    jintArray result = env->NewIntArray(static_cast<jsize>(csr.size()));
    if (result == nullptr) return nullptr;
    env->SetIntArrayRegion(result, 0, static_cast<jsize>(csr.size()), csr.data());
    return result;
}

/**
 * Geometric distance from the point to every edge (kind 1) or face (kind 2), in MapShapes order, via one
 * BRepExtrema_DistShapeShape per sub-shape. The temporary vertex is a local, never registered. A sub-shape OCCT cannot
 * measure (IsDone() == false, or a non-finite value) aborts the whole query: a distance is never guessed.
 */
JNIEXPORT jdoubleArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeShapeDistances(
    JNIEnv* env, jobject /*self*/, jlong handle, jint kind, jdouble x, jdouble y, jdouble z) {
    if (kind != kDistanceKindEdge && kind != kDistanceKindFace) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeShapeDistances: kind must be 1 (edge) or 2 (face), got " + std::to_string(kind));
        return nullptr;
    }
    for (double c : {x, y, z}) {
        if (!std::isfinite(c) || std::abs(c) > kMaxAbsCoordinate) {
            throwJava(
                env, "java/lang/IllegalArgumentException",
                "nativeShapeDistances: the point must be finite and within +/-" + std::to_string(kMaxAbsCoordinate));
            return nullptr;
        }
    }
    bool found = false;
    bool tooMany = false;
    int failedIndex = -1;
    std::vector<double> out;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        TopoDS_Shape* shape = findShapeLocked(handle);
        if (shape != nullptr) {
            found = true;
            TopTools_IndexedMapOfShape subs;
            TopExp::MapShapes(*shape, kind == kDistanceKindEdge ? TopAbs_EDGE : TopAbs_FACE, subs);
            if (subs.Extent() > kMaxNearestCandidates) {
                tooMany = true;
            } else {
                BRepBuilderAPI_MakeVertex maker(gp_Pnt(x, y, z));
                const TopoDS_Vertex probe = maker.Vertex();
                out.reserve(static_cast<size_t>(subs.Extent()));
                for (int i = 1; i <= subs.Extent(); ++i) {
                    BRepExtrema_DistShapeShape dist(probe, subs(i));
                    if (!dist.IsDone() || dist.NbSolution() < 1 || !std::isfinite(dist.Value())) {
                        failedIndex = i - 1;
                        break;
                    }
                    out.push_back(std::max(0.0, dist.Value()));
                }
            }
        }
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("OCCT error measuring distances: ") + e.GetMessageString());
        return nullptr;
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error measuring distances: ") + e.what());
        return nullptr;
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error measuring distances");
        return nullptr;
    }
    if (!found) {
        throwUnknownHandle(env, handle);
        return nullptr;
    }
    if (tooMany) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            "nativeShapeDistances: more than " + std::to_string(kMaxNearestCandidates) + " " +
                (kind == kDistanceKindEdge ? "edges" : "faces") + " to measure to");
        return nullptr;
    }
    if (failedIndex >= 0) {
        throwJava(
            env, "java/lang/IllegalStateException",
            std::string("distance query failed for ") + (kind == kDistanceKindEdge ? "edge " : "face ") +
                std::to_string(failedIndex));
        return nullptr;
    }
    jdoubleArray result = env->NewDoubleArray(static_cast<jsize>(out.size()));
    if (result == nullptr) return nullptr;
    if (!out.empty()) env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
    return result;
}

/**
 * Hollows a single solid. OCCT's MakeThickSolidByJoin takes a SIGNED offset: negative moves the new skin into the
 * material (the original surface stays the outside), positive moves it outwards. kSTEP exposes a positive thickness plus
 * a direction; the mapping to the OCCT sign lives only here (measured: -2 on a 40x30x20 box keeps the bounding box and
 * gives V = 7152, +2 gives [-2,42]x[-2,32]x[-2,20] and V = 8912, ADR-0037). The sign is never trusted: the result's
 * bounding box is checked against the requested direction and a mismatch is an error, not a wrong body.
 * Lookup, every OCCT call and every check run inside ONE g_mutex critical section.
 */
static jlong shellShapeImpl(
    JNIEnv* env, jlong handle, jintArray openFaces, jdouble thickness, jint direction, const char* fn,
    jobjectArray outHistory, const std::vector<DerivedQuery>* queries = nullptr, jobjectArray outMap = nullptr) {
    const std::string name(fn);
    if (openFaces == nullptr) {
        throwJava(env, "java/lang/NullPointerException", name + ": openFaces must not be null");
        return 0;
    }
    const jsize openCount = env->GetArrayLength(openFaces);
    if (openCount < 1 || openCount > kMaxShellOpenFaces) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            name + ": openFaces must have between 1 and " + std::to_string(kMaxShellOpenFaces) + " entries, got " +
                std::to_string(openCount));
        return 0;
    }
    if (!std::isfinite(thickness) || thickness < kMinDimension || thickness > kMaxDimension) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            name + ": thickness must be finite and within [" + std::to_string(kMinDimension) + ", " +
                std::to_string(kMaxDimension) + "], got " + std::to_string(thickness));
        return 0;
    }
    if (direction != kShellInward && direction != kShellOutward) {
        throwJava(
            env, "java/lang/IllegalArgumentException",
            name + ": direction must be 0 (inward) or 1 (outward), got " + std::to_string(direction));
        return 0;
    }
    std::vector<jint> open(static_cast<size_t>(openCount));
    env->GetIntArrayRegion(openFaces, 0, openCount, open.data());
    if (env->ExceptionCheck()) {
        return 0;
    }
    enum Failure {
        kOk, kUnknownHandle, kNotSingleSolid, kTooManyFaces, kBadFace, kTooThick, kFailed, kNotOneSolid, kInvalid,
        kOrientation, kBounds, kHistory, kBadQuery
    };
    try {
        Failure failure = kOk;
        int solids = 0;
        int faceCount = 0;
        jint badFace = 0;
        double minExtent = 0.0;
        std::vector<jint> history;
        std::vector<jint> map;
        TopoDS_Shape result;
        {
            std::lock_guard<std::mutex> lock(g_mutex);
            TopoDS_Shape* shape = findShapeLocked(handle);
            if (shape == nullptr) {
                failure = kUnknownHandle;
            } else {
                solids = countSolids(*shape);
                TopTools_IndexedMapOfShape faces;
                TopExp::MapShapes(*shape, TopAbs_FACE, faces);
                faceCount = faces.Extent();
                if (solids != 1) {
                    failure = kNotSingleSolid;
                } else if (faceCount > kMaxShellInputFaces) {
                    failure = kTooManyFaces;
                } else if (queries != nullptr && firstBadDerivedQuery(*queries, {shape}) >= 0) {
                    failure = kBadQuery;
                } else {
                    std::vector<jint> sorted(open);
                    std::sort(sorted.begin(), sorted.end());
                    for (size_t i = 0; i < sorted.size() && failure == kOk; ++i) {
                        if (sorted[i] < 0 || sorted[i] >= faceCount || (i > 0 && sorted[i] == sorted[i - 1])) {
                            failure = kBadFace;
                            badFace = sorted[i];
                        }
                    }
                    // Opening every face leaves nothing to hollow: OCCT then silently returns the solid unchanged.
                    if (failure == kOk && static_cast<int>(sorted.size()) >= faceCount) {
                        failure = kBadFace;
                        badFace = -1;
                    }
                }
                Bnd_Box before;
                double bx0 = 0, by0 = 0, bz0 = 0, bx1 = 0, by1 = 0, bz1 = 0;
                if (failure == kOk) {
                    BRepBndLib::AddOptimal(*shape, before, Standard_False, Standard_False);
                    if (before.IsVoid()) {
                        failure = kBounds;
                    } else {
                        before.Get(bx0, by0, bz0, bx1, by1, bz1);
                        minExtent = std::min({bx1 - bx0, by1 - by0, bz1 - bz0});
                        if (!(thickness < minExtent / 2.0)) failure = kTooThick;
                    }
                }
                double volumeBefore = 0.0;
                if (failure == kOk) {
                    GProp_GProps props;
                    BRepGProp::VolumeProperties(*shape, props);
                    volumeBefore = props.Mass();
                    TopTools_ListOfShape closing;
                    for (jint idx : open) closing.Append(faces(static_cast<int>(idx + 1)));
                    BRepOffsetAPI_MakeThickSolid maker;
                    const double offset = (direction == kShellInward ? -1.0 : 1.0) * thickness;
                    maker.MakeThickSolidByJoin(
                        *shape, closing, offset, Precision::Confusion(), BRepOffset_Skin, Standard_True, Standard_False,
                        GeomAbs_Intersection, Standard_False);
                    maker.Build();
                    if (!maker.IsDone()) {
                        failure = kFailed;
                    } else {
                        TopoDS_Shape raw = maker.Shape();
                        if (countSolids(raw) != 1) {
                            failure = kNotOneSolid;
                        } else {
                            result = unwrapSingleSolid(raw);
                            const SolidCheckResult check = runSolidChecks(result);
                            if (!check.valid || !check.positiveVolume) {
                                failure = kInvalid;
                            } else {
                                Bnd_Box after;
                                BRepBndLib::AddOptimal(result, after, Standard_False, Standard_False);
                                if (after.IsVoid()) {
                                    failure = kBounds;
                                } else {
                                    double ax0, ay0, az0, ax1, ay1, az1;
                                    after.Get(ax0, ay0, az0, ax1, ay1, az1);
                                    for (double c : {ax0, ay0, az0, ax1, ay1, az1}) {
                                        if (!std::isfinite(c) || std::abs(c) > kMaxAbsCoordinate) failure = kBounds;
                                    }
                                    if (failure == kOk) {
                                        const double size = std::max({bx1 - bx0, by1 - by0, bz1 - bz0, 1.0});
                                        const double eps = 1e-6 * size;
                                        const bool inside =
                                            ax0 >= bx0 - eps && ay0 >= by0 - eps && az0 >= bz0 - eps &&
                                            ax1 <= bx1 + eps && ay1 <= by1 + eps && az1 <= bz1 + eps;
                                        const bool contains =
                                            ax0 <= bx0 + eps && ay0 <= by0 + eps && az0 <= bz0 + eps &&
                                            ax1 >= bx1 - eps && ay1 >= by1 - eps && az1 >= bz1 - eps;
                                        GProp_GProps after_props;
                                        BRepGProp::VolumeProperties(result, after_props);
                                        if (direction == kShellInward) {
                                            if (!inside || !(after_props.Mass() < volumeBefore)) failure = kOrientation;
                                        } else if (!contains) {
                                            failure = kOrientation;
                                        }
                                    }
                                    if (failure == kOk && outHistory != nullptr &&
                                        !encodeEdgeHistory(maker, {shape}, result, history)) {
                                        failure = kHistory;
                                    }
                                    // ADR-0041: Generated(edge/face) of the SAME maker, mapped into the unwrapped result.
                                    if (failure == kOk && queries != nullptr &&
                                        !encodeDerivedGeneration(maker, {shape}, result, *queries, map)) {
                                        failure = kHistory;
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }  // g_mutex released here
        switch (failure) {
            case kOk:
                break;
            case kUnknownHandle:
                throwUnknownHandle(env, handle);
                return 0;
            case kNotSingleSolid:
                throwJava(
                    env, "java/lang/IllegalArgumentException",
                    name + ": needs exactly one solid, got " + std::to_string(solids));
                return 0;
            case kTooManyFaces:
                throwJava(
                    env, "java/lang/IllegalArgumentException",
                    name + ": shape has " + std::to_string(faceCount) + " faces, more than " +
                        std::to_string(kMaxShellInputFaces));
                return 0;
            case kBadFace:
                if (badFace == -1) {
                    throwJava(
                        env, "java/lang/IllegalArgumentException",
                        name + ": at least one face must stay closed, but all " + std::to_string(faceCount) +
                            " faces were opened");
                } else {
                    throwJava(
                        env, "java/lang/IllegalArgumentException",
                        name + ": open face index " + std::to_string(badFace) + " is out of range 0.." +
                            std::to_string(faceCount - 1) + " or listed twice");
                }
                return 0;
            case kTooThick:
                throwJava(
                    env, "java/lang/IllegalArgumentException",
                    name + ": thickness " + std::to_string(thickness) + " must be less than half the smallest extent (" +
                        std::to_string(minExtent / 2.0) + ")");
                return 0;
            case kFailed:
                throwJava(env, "java/lang/IllegalStateException", name + ": OCCT could not build the shell (IsDone() is false)");
                return 0;
            case kNotOneSolid:
                throwJava(env, "java/lang/IllegalStateException", name + ": OCCT did not return exactly one solid");
                return 0;
            case kInvalid:
                throwJava(
                    env, "java/lang/IllegalStateException",
                    name + ": the shell failed OCCT's own validity check (the wall is probably too thick for the geometry)");
                return 0;
            case kOrientation:
                throwJava(
                    env, "java/lang/IllegalStateException",
                    name + ": OCCT offset the wrong way (result bounding box contradicts the requested direction)");
                return 0;
            case kBounds:
                throwJava(
                    env, "java/lang/IllegalArgumentException",
                    name + ": result must stay within +/-" + std::to_string(kMaxAbsCoordinate));
                return 0;
            case kHistory:
                throwJava(env, "java/lang/IllegalArgumentException", name + ": edge history exceeds the size limit");
                return 0;
            case kBadQuery:
                throwJava(env, "java/lang/IllegalArgumentException", name + ": a derived query lies outside the shape");
                return 0;
        }
        if (outHistory != nullptr && !publishHistory(env, outHistory, history)) {
            return 0;
        }
        if (outMap != nullptr && !publishHistory(env, outMap, map)) {
            return 0;
        }
        return registerShape(std::move(result));
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", name + ": OCCT error: " + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", name + ": native error: " + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", name + ": unknown native error");
    }
    return 0;
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeShellShape(
    JNIEnv* env, jobject /*self*/, jlong handle, jintArray openFaces, jdouble thickness, jint direction) {
    return shellShapeImpl(env, handle, openFaces, thickness, direction, "nativeShellShape", nullptr);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeShellShapeTracked(
    JNIEnv* env, jobject /*self*/, jlong handle, jintArray openFaces, jdouble thickness, jint direction,
    jobjectArray outHistory) {
    if (!checkHistoryHolder(env, outHistory, "nativeShellShapeTracked")) {
        return 0;
    }
    return shellShapeImpl(env, handle, openFaces, thickness, direction, "nativeShellShapeTracked", outHistory);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeShellShapeNamed(
    JNIEnv* env, jobject /*self*/, jlong handle, jintArray openFaces, jdouble thickness, jint direction,
    jintArray queries, jobjectArray outHistory, jobjectArray outMap) {
    if (!checkHistoryHolder(env, outHistory, "nativeShellShapeNamed") ||
        !checkHistoryHolder(env, outMap, "nativeShellShapeNamed")) {
        return 0;
    }
    std::vector<DerivedQuery> parsed;
    if (!readDerivedQueries(env, queries, 1, "nativeShellShapeNamed", parsed)) {
        return 0;
    }
    return shellShapeImpl(env, handle, openFaces, thickness, direction, "nativeShellShapeNamed", outHistory, &parsed, outMap);
}


// ------------------------------------------------------------------------------------------
// Welle Q2 (ADR-0040): pocket / hole from a face, draft, thicken.
// Measured on OCCT 7.9.3 (scripts/interop/spike_face_ops_history.cpp, numbers in ADR-0040). Hand-synchronized with the
// constants in dev.kstep.geometry.OcctKernel. No new toolkit: BRepOffsetAPI_DraftAngle and BRepOffset_MakeOffset are in
// TKOffset, the pocket is a prism cut (BRepPrimAPI_MakePrism / BRepAlgoAPI_Cut, TKPrim / TKBO), BRepClass_FaceClassifier is
// in TKTopAlgo -- all linked already. BRepFeat_MakePrism (TKFeat) is deliberately NOT used.
// Every function: argument checks before the lock; lookup, OCCT calls and checks inside ONE g_mutex critical section;
// throwJava()/registerShape() only after it.
// ------------------------------------------------------------------------------------------
constexpr int kMaxPocketInputFaces = 400;      // pocket of a 200-face prism: 35 ms, of a 400-face prism 73 ms
constexpr int kMaxPocketProfilePoints = 1024;
constexpr int kMaxDraftInputFaces = 200;       // draft of 48 faces: 33 ms; 64 faces of a 198-gon fail geometrically
constexpr int kMaxDraftFaces = 64;
constexpr int kMaxThickenInputFaces = 200;     // offset-on-face of a 200-face prism: 129 ms, of a 400-face prism 407 ms
constexpr int kMaxThickenFaces = 64;
// Welle G5b (ADR-0112): recess (inward offset) and draft of cylindrical faces.
constexpr int kMaxRecessInputFaces = 200;      // offset + checks of a 200-face prism: ~0.35 s, of a 400-face prism ~1.1 s
constexpr int kMaxRecessFaces = 64;
constexpr double kMinCylinderRadius = 1e-3;    // smallest radius a drafted cylinder may reach (conservative bound)
constexpr double kAxisParallelTolerance = 1e-9;
constexpr double kMinDraftAngleDeg = 1e-3;
constexpr double kMaxDraftAngleDeg = 45.0;     // exclusive
constexpr int kPocketBlind = 0;
constexpr int kPocketThrough = 1;
constexpr int kPocketCircleSamples = 32;
// Welle G5a (ADR-0111): open pockets. Bit 0 of the mode is "through", bit 1 "open".
constexpr int kPocketOpenFlag = 2;
constexpr double kMinOpenPocketFeature = 1e-3;
constexpr int kMaxOpenPocketProfilePoints = 64;
constexpr int kMaxOpenPocketBoundaryEdges = 2000;
constexpr int kMaxOpenPocketCrossings = 256;

struct OpFailure {
    const char* cls = nullptr;
    std::string msg;
};

static void failOp(OpFailure& f, const char* cls, const std::string& msg) {
    if (f.cls == nullptr) {
        f.cls = cls;
        f.msg = msg;
    }
}

struct Q2Frame {
    gp_Pnt o;
    gp_Dir n, u, v;
};

/** Outward normal and the face-local frame (ADR-0040: origin = centroid, U = +X (else +Y) projected, V = N x U). */
static bool q2PlanarFrame(const TopoDS_Face& face, Q2Frame& out) {
    BRepAdaptor_Surface surf(face);
    if (surf.GetType() != GeomAbs_Plane) return false;
    gp_Dir n = surf.Plane().Axis().Direction();
    if (face.Orientation() == TopAbs_REVERSED) n.Reverse();
    GProp_GProps props;
    BRepGProp::SurfaceProperties(face, props);
    gp_Vec x(1, 0, 0);
    if (std::abs(n.Dot(gp_Dir(1, 0, 0))) > 1.0 - 1e-9) x = gp_Vec(0, 1, 0);
    const gp_Vec u = x - gp_Vec(n) * x.Dot(gp_Vec(n));
    const gp_Dir ud(u);
    const gp_Dir vd(gp_Vec(n).Crossed(gp_Vec(ud)));
    out = {props.CentreOfMass(), n, ud, vd};
    return true;
}

// Welle L4b (ADR-0135): pockets on convex cylindrical / conical / spherical faces. Allow-list of surface kinds; every
// other kind is refused, never cut silently. Measured on OCCT 7.9.3 (scripts/interop/spike_curved_pocket.cpp).
constexpr int kQ2Plane = 0;
constexpr int kQ2Cylinder = 1;
constexpr int kQ2Cone = 2;
constexpr int kQ2Sphere = 3;
constexpr int kMaxCurvedPocketProfilePoints = 64;  // DoS bound, as for open pockets
constexpr double kMinCurvedFloorClearance = 1e-3;  // the depth must exceed the deepest sag by this much (mirrors the Kotlin constant)

struct Q2Surface {
    int kind = kQ2Plane;
    gp_Pnt axisLoc;  // cylinder: a point of the axis, cone: the apex, sphere: the centre
    gp_Dir axisDir{0, 0, 1};
    double radius = 0.0;
    double semiAngle = 0.0;
};

/**
 * The pocket frame of a planar face (q2PlanarFrame, unchanged) or of a convex cylindrical / conical / spherical face:
 * origin = the point of the face at the middle of its UV bounds (which lies opposite the seam of a closed face), n = the
 * outward normal there, U / V from the ADR-0040 rule in the tangent plane. False with a reason otherwise. The Kotlin side
 * reads this very frame through nativePocketFrame, so naming and cutting cannot disagree.
 */
static bool q2FaceFrame(const TopoDS_Face& face, Q2Frame& out, Q2Surface& surface, std::string& why) {
    BRepAdaptor_Surface surf(face);
    const GeomAbs_SurfaceType type = surf.GetType();
    if (type == GeomAbs_Plane) {
        surface = Q2Surface();
        if (!q2PlanarFrame(face, out)) {
            why = "must be planar";
            return false;
        }
        return true;
    }
    if (type != GeomAbs_Cylinder && type != GeomAbs_Cone && type != GeomAbs_Sphere) {
        const char* kind = type == GeomAbs_Torus ? "toroidal"
                           : (type == GeomAbs_BSplineSurface || type == GeomAbs_BezierSurface) ? "free-form"
                           : "non-elementary";
        why = std::string("a pocket on a ") + kind +
              " face is not supported; supported: planar, convex cylindrical/conical/spherical faces (ADR-0135)";
        return false;
    }
    double u0, u1, v0, v1;
    BRepTools::UVBounds(face, u0, u1, v0, v1);
    if (!std::isfinite(u0) || !std::isfinite(u1) || !std::isfinite(v0) || !std::isfinite(v1)) {
        why = "has unbounded parameter ranges (ADR-0135)";
        return false;
    }
    const double um = 0.5 * (u0 + u1), vm = 0.5 * (v0 + v1);
    const gp_Pnt p = surf.Value(um, vm);
    BRepClass_FaceClassifier inside(face, p, 1e-7);
    if (inside.State() != TopAbs_IN) {
        why = "has no reference point inside the face (ADR-0135)";
        return false;
    }
    BRepLProp_SLProps props(surf, um, vm, 1, 1e-9);
    if (!props.IsNormalDefined()) {
        why = "has no defined normal at its reference point (ADR-0135)";
        return false;
    }
    gp_Dir n = props.Normal();
    if (face.Orientation() == TopAbs_REVERSED) n.Reverse();
    Q2Surface s;
    if (type == GeomAbs_Cylinder) {
        const gp_Cylinder c = surf.Cylinder();
        s.kind = kQ2Cylinder; s.axisLoc = c.Location(); s.axisDir = c.Axis().Direction(); s.radius = c.Radius();
    } else if (type == GeomAbs_Cone) {
        const gp_Cone c = surf.Cone();
        s.kind = kQ2Cone; s.axisLoc = c.Apex(); s.axisDir = c.Axis().Direction(); s.semiAngle = c.SemiAngle(); s.radius = c.RefRadius();
    } else {
        const gp_Sphere sp = surf.Sphere();
        s.kind = kQ2Sphere; s.axisLoc = sp.Location(); s.radius = sp.Radius();
    }
    const gp_Vec r(s.axisLoc, p);
    const gp_Vec radial = s.kind == kQ2Sphere ? r : r - gp_Vec(s.axisDir) * r.Dot(gp_Vec(s.axisDir));
    if (!(radial.Dot(gp_Vec(n)) > 1e-9)) {
        why = "is concave (or has no outward curvature at its reference point); concave faces are not supported (ADR-0135)";
        return false;
    }
    if (s.kind == kQ2Cone && std::abs(r.Dot(gp_Vec(s.axisDir))) < 1e3 * kMinDimension) {
        why = "has its reference point at the cone apex (ADR-0135)";
        return false;
    }
    gp_Vec x(1, 0, 0);
    if (std::abs(n.Dot(gp_Dir(1, 0, 0))) > 1.0 - 1e-9) x = gp_Vec(0, 1, 0);
    const gp_Vec u = x - gp_Vec(n) * x.Dot(gp_Vec(n));
    const gp_Dir ud(u);
    const gp_Dir vd(gp_Vec(n).Crossed(gp_Vec(ud)));
    out = {p, n, ud, vd};
    surface = s;
    return true;
}

static gp_Pnt q2At(const Q2Frame& f, double u, double v, double w) {
    return gp_Pnt(f.o.XYZ() + f.u.XYZ() * u + f.v.XYZ() * v + f.n.XYZ() * w);
}

/**
 * The angle (in the face frame) in the middle of the longest arc of an open circular pocket that lies off the face
 * (ADR-0111). The circle's seam vertex is put there, so that it never splits the rim or floor arc left on the body.
 * False when no sample is off the face (the rim then stays one closed edge wherever the seam is).
 */
static bool q2OpenCircleSeamAngle(const TopoDS_Face& face, const Q2Frame& f, double u, double v, double r, double& angle) {
    constexpr int kSamples = 360;
    std::vector<bool> out(kSamples);
    for (int k = 0; k < kSamples; ++k) {
        const double a = 2.0 * M_PI * k / kSamples;
        BRepClass_FaceClassifier cls(face, q2At(f, u + r * std::cos(a), v + r * std::sin(a), 0.0), 1e-7);
        out[k] = cls.State() == TopAbs_OUT;
    }
    int bestStart = 0, bestLength = 0, length = 0;
    // Two turns, so that a run across angle 0 is counted as one.
    for (int k = 0; k < 2 * kSamples; ++k) {
        length = out[k % kSamples] ? std::min(length + 1, kSamples) : 0;
        if (length > bestLength) {
            bestLength = length;
            bestStart = k - length + 1;
        }
    }
    if (bestLength == 0) return false;
    angle = 2.0 * M_PI * (bestStart + (bestLength - 1) / 2.0) / kSamples;
    return true;
}

/** True when the closed polygon (u0,v0,u1,v1,...) has two non-adjacent edges that touch or cross. */
static bool q2SelfIntersects(const std::vector<double>& uv) {
    const size_t n = uv.size() / 2;
    auto orient = [&](size_t a, size_t b, double cx, double cy) {
        return (uv[2 * b] - uv[2 * a]) * (cy - uv[2 * a + 1]) - (uv[2 * b + 1] - uv[2 * a + 1]) * (cx - uv[2 * a]);
    };
    auto onSeg = [&](size_t a, size_t b, double cx, double cy) {
        return std::min(uv[2 * a], uv[2 * b]) <= cx && cx <= std::max(uv[2 * a], uv[2 * b]) &&
               std::min(uv[2 * a + 1], uv[2 * b + 1]) <= cy && cy <= std::max(uv[2 * a + 1], uv[2 * b + 1]);
    };
    for (size_t i = 0; i < n; ++i) {
        const size_t i2 = (i + 1) % n;
        for (size_t j = i + 1; j < n; ++j) {
            const size_t j2 = (j + 1) % n;
            if (j == i + 1 || (i == 0 && j == n - 1)) continue;  // adjacent edges share a vertex
            const double d1 = orient(i, i2, uv[2 * j], uv[2 * j + 1]);
            const double d2 = orient(i, i2, uv[2 * j2], uv[2 * j2 + 1]);
            const double d3 = orient(j, j2, uv[2 * i], uv[2 * i + 1]);
            const double d4 = orient(j, j2, uv[2 * i2], uv[2 * i2 + 1]);
            if (((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0)) && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0))) return true;
            if (d1 == 0 && onSeg(i, i2, uv[2 * j], uv[2 * j + 1])) return true;
            if (d2 == 0 && onSeg(i, i2, uv[2 * j2], uv[2 * j2 + 1])) return true;
            if (d3 == 0 && onSeg(j, j2, uv[2 * i], uv[2 * i + 1])) return true;
            if (d4 == 0 && onSeg(j, j2, uv[2 * i2], uv[2 * i2 + 1])) return true;
        }
    }
    return false;
}

static double q2Distance(const TopoDS_Shape& a, const TopoDS_Shape& b) {
    BRepExtrema_DistShapeShape dist(a, b);
    if (!dist.IsDone()) throw Standard_Failure("distance computation failed");
    return dist.Value();
}

/**
 * The boundary rules of an open pocket (ADR-0111): the profile (`probe`, on the face plane) overlaps `target` partly,
 * stays kMinOpenPocketFeature away from the face corners and keeps its own points that far from the boundary, never
 * runs along or touches the boundary, and every meeting point is a transversal crossing. Fills `commonArea`; on a
 * violation fills `fail`. MUST run while g_mutex is held; may throw Standard_Failure.
 */
static void q2CheckOpenProfile(
    const TopoDS_Face& probe, const TopoDS_Face& target, double profileArea, const std::string& name, int faceIndex,
    double& commonArea, OpFailure& fail) {
    const char* iae = "java/lang/IllegalArgumentException";
    const std::string face = "face " + std::to_string(faceIndex);
    const std::string tooSmall = name + ": feature smaller than " + std::to_string(kMinOpenPocketFeature) + " between the profile and the boundary of " + face;
    TopTools_IndexedMapOfShape rimEdges, rimVertices, profileEdges, profileVertices;
    TopExp::MapShapes(target, TopAbs_EDGE, rimEdges);
    TopExp::MapShapes(target, TopAbs_VERTEX, rimVertices);
    TopExp::MapShapes(probe, TopAbs_EDGE, profileEdges);
    TopExp::MapShapes(probe, TopAbs_VERTEX, profileVertices);
    if (rimEdges.Extent() > kMaxOpenPocketBoundaryEdges) {
        failOp(fail, iae, name + ": " + face + " has more than " + std::to_string(kMaxOpenPocketBoundaryEdges) + " boundary edges");
        return;
    }
    BRepAlgoAPI_Common common(probe, target);
    if (!common.IsDone()) {
        failOp(fail, "java/lang/IllegalStateException", name + ": could not intersect the profile with " + face);
        return;
    }
    GProp_GProps cp;
    BRepGProp::SurfaceProperties(common.Shape(), cp);
    commonArea = cp.Mass();
    if (!(commonArea >= kMinOpenPocketFeature * kMinOpenPocketFeature)) {
        failOp(fail, iae, name + ": the profile does not overlap " + face);
        return;
    }
    if (std::abs(commonArea - profileArea) <= 1e-9 * profileArea + 1e-9) {
        failOp(fail, iae, name + ": the profile lies inside " + face + "; use PocketBoundary.INSIDE");
        return;
    }
    TopoDS_Compound rim;
    BRep_Builder builder;
    builder.MakeCompound(rim);
    std::vector<Bnd_Box> rimBoxes(static_cast<size_t>(rimEdges.Extent()));
    for (int i = 1; i <= rimEdges.Extent(); ++i) {
        builder.Add(rim, rimEdges(i));
        BRepBndLib::Add(rimEdges(i), rimBoxes[i - 1]);
        rimBoxes[i - 1].Enlarge(kMinOpenPocketFeature);
    }
    std::vector<Bnd_Box> profileBoxes(static_cast<size_t>(profileEdges.Extent()));
    for (int i = 1; i <= profileEdges.Extent(); ++i) BRepBndLib::Add(profileEdges(i), profileBoxes[i - 1]);
    // A circle has one vertex (its seam), which is no feature of the contour.
    if (profileEdges.Extent() > 1) {
        for (int i = 1; i <= profileVertices.Extent(); ++i) {
            if (q2Distance(profileVertices(i), rim) < kMinOpenPocketFeature) {
                failOp(fail, iae, name + ": a profile point lies on the boundary of " + face + " (ambiguous) or too close to it");
                return;
            }
        }
    }
    const TopoDS_Shape wire = TopExp_Explorer(probe, TopAbs_WIRE).Current();
    for (int i = 1; i <= rimVertices.Extent(); ++i) {
        Bnd_Box point;
        point.Add(BRep_Tool::Pnt(TopoDS::Vertex(rimVertices(i))));
        point.Enlarge(kMinOpenPocketFeature);
        bool tooClose = false;
        for (const Bnd_Box& b : profileBoxes) tooClose = tooClose || !point.IsOut(b);
        if (tooClose && q2Distance(rimVertices(i), wire) < kMinOpenPocketFeature) {
            failOp(fail, iae, name + ": the profile runs through or too close to a corner of " + face);
            return;
        }
    }
    BRepAlgoAPI_Section section(wire, rim);
    if (!section.IsDone()) {
        failOp(fail, "java/lang/IllegalStateException", name + ": could not intersect the profile with the boundary of " + face);
        return;
    }
    if (TopExp_Explorer(section.Shape(), TopAbs_EDGE).More()) {
        failOp(fail, iae, name + ": the profile runs along the boundary of " + face);
        return;
    }
    TopTools_IndexedMapOfShape crossingShapes;
    TopExp::MapShapes(section.Shape(), TopAbs_VERTEX, crossingShapes);
    if (crossingShapes.Extent() == 0 || crossingShapes.Extent() > kMaxOpenPocketCrossings) {
        failOp(fail, iae, name + ": the profile must cross the boundary of " + face + " between 1 and " + std::to_string(kMaxOpenPocketCrossings) + " times");
        return;
    }
    std::vector<gp_Pnt> crossings;
    for (int i = 1; i <= crossingShapes.Extent(); ++i) crossings.push_back(BRep_Tool::Pnt(TopoDS::Vertex(crossingShapes(i))));
    for (size_t i = 0; i < crossings.size(); ++i) {
        for (size_t j = i + 1; j < crossings.size(); ++j) {
            if (crossings[i].Distance(crossings[j]) < kMinOpenPocketFeature) {
                failOp(fail, iae, tooSmall);
                return;
            }
        }
    }
    // Near misses and contacts the section did not report.
    for (int i = 1; i <= profileEdges.Extent(); ++i) {
        for (int j = 1; j <= rimEdges.Extent(); ++j) {
            if (profileBoxes[i - 1].IsOut(rimBoxes[j - 1])) continue;
            BRepExtrema_DistShapeShape dist(profileEdges(i), rimEdges(j));
            if (!dist.IsDone()) throw Standard_Failure("distance computation failed");
            if (dist.Value() >= kMinOpenPocketFeature) continue;
            if (dist.Value() > 1e-6) {
                failOp(fail, iae, tooSmall);
                return;
            }
            for (int s = 1; s <= dist.NbSolution(); ++s) {
                bool known = false;
                for (const gp_Pnt& c : crossings) known = known || c.Distance(dist.PointOnShape1(s)) < 1e-4;
                if (!known) {
                    failOp(fail, iae, name + ": the profile touches the boundary of " + face + " without crossing it");
                    return;
                }
            }
        }
    }
    for (const gp_Pnt& c : crossings) {
        bool transversal = false;
        for (int i = 1; i <= profileEdges.Extent() && !transversal; ++i) {
            double first = 0.0, last = 0.0;
            const Handle(Geom_Curve) curve = BRep_Tool::Curve(TopoDS::Edge(profileEdges(i)), first, last);
            if (curve.IsNull()) continue;
            GeomAPI_ProjectPointOnCurve projection(c, curve);
            if (projection.NbPoints() == 0 || projection.LowerDistance() > 1e-5) continue;
            const double t = projection.LowerDistanceParameter();
            if (!curve->IsPeriodic() && (t <= first || t >= last)) continue;
            gp_Pnt at;
            gp_Vec tangent;
            curve->D1(t, at, tangent);
            if (!(tangent.Magnitude() > 1e-12)) continue;
            const double step = kMinOpenPocketFeature / 2.0 / tangent.Magnitude();
            const TopAbs_State before = BRepClass_FaceClassifier(target, curve->Value(t - step), 1e-7).State();
            const TopAbs_State after = BRepClass_FaceClassifier(target, curve->Value(t + step), 1e-7).State();
            transversal = (before == TopAbs_IN && after == TopAbs_OUT) || (before == TopAbs_OUT && after == TopAbs_IN);
        }
        if (!transversal) {
            failOp(fail, iae, name + ": the profile touches the boundary of " + face + " without crossing it");
            return;
        }
    }
}

/**
 * The parts of the profile outside `target` may only cut air (ADR-0111): the prism of `probe - target`, placed like the
 * tool (start `margin` above the face, `length` deep), must not share volume with `shape`. MUST run while g_mutex is held.
 */
static void q2CheckOutsideCutsAir(
    const TopoDS_Face& probe, const TopoDS_Face& target, const TopoDS_Shape& shape, const gp_Dir& n, double margin,
    double length, const std::string& name, int faceIndex, OpFailure& fail) {
    BRepAlgoAPI_Cut outside(probe, target);
    if (!outside.IsDone()) {
        failOp(fail, "java/lang/IllegalStateException", name + ": could not compute the part of the profile outside the face");
        return;
    }
    if (!TopExp_Explorer(outside.Shape(), TopAbs_FACE).More()) return;
    gp_Trsf lift;
    lift.SetTranslation(gp_Vec(n) * margin);
    BRepBuilderAPI_Transform lifted(outside.Shape(), lift, Standard_True);
    BRepPrimAPI_MakePrism prism(lifted.Shape(), gp_Vec(n) * -length);
    BRepAlgoAPI_Common hit(prism.Shape(), shape);
    if (!hit.IsDone()) {
        failOp(fail, "java/lang/IllegalStateException", name + ": could not check the material outside the face");
        return;
    }
    GProp_GProps hp, sp;
    BRepGProp::VolumeProperties(hit.Shape(), hp);
    BRepGProp::VolumeProperties(shape, sp);
    if (std::abs(hp.Mass()) > 1e-9 + 1e-12 * sp.Mass()) {
        failOp(fail, "java/lang/IllegalArgumentException", name + ": the open pocket would cut material outside face " + std::to_string(faceIndex));
    }
}

/**
 * Welle L4b (ADR-0135), inside rule of a pocket on a curved face. Every start point (the profile samples at w = margin)
 * is shot along -n at the whole body: the FIRST hit must lie on the target face and be strictly inside it (state IN).
 * ON, another face, or no hit is "must lie completely inside". The deepest hit gives the sag (the depth of the face below
 * the tangent plane); the blind depth must exceed it everywhere under the profile.
 */
static void q2CheckCurvedInside(
    const TopoDS_Shape& body, const TopoDS_Face& target, const Q2Frame& f, const std::vector<gp_Pnt>& starts, double margin,
    double depth, const std::string& name, int faceIndex, OpFailure& fail) {
    const gp_Dir down(gp_Vec(f.n).Reversed());
    double maxSag = 0.0;
    for (const gp_Pnt& start : starts) {
        BRepIntCurveSurface_Inter inter;
        inter.Init(body, gp_Lin(start, down), 1e-9);
        double best = 1e300;
        TopoDS_Face hitFace;
        TopAbs_State hitState = TopAbs_UNKNOWN;
        for (; inter.More(); inter.Next()) {
            if (inter.W() > -1e-9 && inter.W() < best) {
                best = inter.W();
                hitFace = inter.Face();
                hitState = inter.State();
            }
        }
        if (best > 1e299 || !hitFace.IsSame(target) || hitState != TopAbs_IN) {
            failOp(fail, "java/lang/IllegalArgumentException", name + ": the profile must lie completely inside face " + std::to_string(faceIndex) + " (a point of the contour is on or beyond its boundary)");
            return;
        }
        maxSag = std::max(maxSag, best - margin);
    }
    if (!(depth - maxSag >= kMinCurvedFloorClearance)) {
        failOp(fail, "java/lang/IllegalArgumentException", name + ": depth " + std::to_string(depth) + " does not reach below the face everywhere under the profile (needs more than " + std::to_string(maxSag) + ")");
    }
}

/**
 * Welle 4a (ADR-0158): true when an edge of the target face (hole or boss rim, inner wire) lies inside the pocket tool.
 * Call only after the rim-distance rule: an edge that passes the box filter is then either completely inside or
 * completely outside the prism; start, middle and end are classified anyway (fail closed: IN or ON refuses). The box of
 * the side faces bounds the whole prism. MUST run while g_mutex is held.
 */
static bool q2RimEdgeInsideTool(
    const TopoDS_Shape& prismShape, const TopTools_IndexedMapOfShape& rimEdges, const Bnd_Box& toolBox) {
    BRepClass3d_SolidClassifier classifier(prismShape);
    for (int i = 1; i <= rimEdges.Extent(); ++i) {
        const TopoDS_Edge edge = TopoDS::Edge(rimEdges(i));
        if (BRep_Tool::Degenerated(edge)) continue;
        Bnd_Box eb;
        BRepBndLib::Add(edge, eb);
        if (eb.IsOut(toolBox)) continue;
        const BRepAdaptor_Curve curve(edge);
        const double first = curve.FirstParameter();
        const double last = curve.LastParameter();
        for (const double t : {first, (first + last) / 2.0, last}) {
            classifier.Perform(curve.Value(t), 1e-7);
            if (classifier.State() == TopAbs_IN || classifier.State() == TopAbs_ON) return true;
        }
    }
    return false;
}

/**
 * Welle L4b (ADR-0135), checks of the built tool against the curved face: the tool's side faces must keep clear of every
 * rim edge of the face (the inside rule only samples the contour), the profile start must be in air, no rim edge of the
 * face (hole, boss base, other inner wire) may lie inside the tool (Welle 4a, ADR-0158), and the flat floor must lie in
 * material over the whole profile. Edges are tested only when their bounding box meets the tool's. The order matters: the
 * island rule runs after the air rule (a boss above the tool start keeps its message) and before the floor rule.
 */
static bool q2CheckCurvedTool(
    const TopoDS_Shape& prismShape, const TopoDS_Shape& baseFace, const TopoDS_Shape& lastFace, const TopoDS_Face& toolFace,
    const TopoDS_Face& floorFace, const TopoDS_Face& target, const TopoDS_Shape& body, double margin, double depth,
    const std::string& name, int faceIndex, OpFailure& fail) {
    const char* iae = "java/lang/IllegalArgumentException";
    TopoDS_Compound sides;
    BRep_Builder builder;
    builder.MakeCompound(sides);
    for (TopExp_Explorer e(prismShape, TopAbs_FACE); e.More(); e.Next()) {
        if (!e.Current().IsSame(baseFace) && !e.Current().IsSame(lastFace)) builder.Add(sides, e.Current());
    }
    Bnd_Box toolBox;
    BRepBndLib::Add(sides, toolBox);
    toolBox.Enlarge(1e-6);
    TopTools_IndexedMapOfShape rimEdges;
    TopExp::MapShapes(target, TopAbs_EDGE, rimEdges);
    if (rimEdges.Extent() > kMaxOpenPocketBoundaryEdges) {
        failOp(fail, iae, name + ": face " + std::to_string(faceIndex) + " has more than " + std::to_string(kMaxOpenPocketBoundaryEdges) + " boundary edges");
        return false;
    }
    for (int i = 1; i <= rimEdges.Extent(); ++i) {
        const TopoDS_Edge edge = TopoDS::Edge(rimEdges(i));
        if (BRep_Tool::Degenerated(edge)) continue;
        Bnd_Box eb;
        BRepBndLib::Add(edge, eb);
        if (eb.IsOut(toolBox)) continue;
        BRepExtrema_DistShapeShape dist(sides, edge);
        if (!dist.IsDone() || dist.Value() < kMinDimension) {
            failOp(fail, iae, name + ": the profile must lie completely inside face " + std::to_string(faceIndex) + " (the pocket wall touches its boundary)");
            return false;
        }
    }
    BRepExtrema_DistShapeShape air(toolFace, body);
    if (!air.IsDone() || air.Value() < margin / 2.0) {
        failOp(fail, iae, name + ": there is material above face " + std::to_string(faceIndex) + " under the profile; the pocket must start on the face");
        return false;
    }
    if (q2RimEdgeInsideTool(prismShape, rimEdges, toolBox)) {
        failOp(fail, iae, name + ": the profile must lie completely inside face " + std::to_string(faceIndex) + " (a hole or boss of the face lies under the profile; ADR-0158)");
        return false;
    }
    BRepAlgoAPI_Common floor(floorFace, body);
    GProp_GProps floorProps, wholeProps;
    if (floor.IsDone()) BRepGProp::SurfaceProperties(floor.Shape(), floorProps);
    BRepGProp::SurfaceProperties(floorFace, wholeProps);
    if (!floor.IsDone() || std::abs(floorProps.Mass() - wholeProps.Mass()) > 1e-6 * wholeProps.Mass() + 1e-12) {
        failOp(fail, iae, name + ": blind depth " + std::to_string(depth) + " reaches through the material under the profile; use through = true");
        return false;
    }
    return true;
}

static jlong pocketShapeImpl(
    JNIEnv* env, jlong handle, jint faceIndex, jdoubleArray profileUv, jdouble circleDiameter, jdouble circleU,
    jdouble circleV, jdouble depth, jint mode, const char* fn, jobjectArray outHistory,
    const std::vector<DerivedQuery>* pocketQueries = nullptr, jobjectArray outMap = nullptr) {
    const std::string name(fn);
    if (mode < 0 || mode > (kPocketThrough | kPocketOpenFlag)) {
        throwJava(env, "java/lang/IllegalArgumentException", name + ": mode must be within 0..3 (bit 0 through, bit 1 open), got " + std::to_string(mode));
        return 0;
    }
    const bool through = (mode & kPocketThrough) != 0;
    const bool open = (mode & kPocketOpenFlag) != 0;
    std::vector<double> uv;
    const jsize uvLen = profileUv == nullptr ? 0 : env->GetArrayLength(profileUv);
    const bool circle = uvLen == 0;
    if (!circle) {
        if (uvLen % 2 != 0 || uvLen / 2 < kMinProfilePoints || uvLen / 2 > kMaxPocketProfilePoints) {
            throwJava(
                env, "java/lang/IllegalArgumentException",
                name + ": a polygon profile needs between " + std::to_string(kMinProfilePoints) + " and " +
                    std::to_string(kMaxPocketProfilePoints) + " points, got " + std::to_string(uvLen / 2.0) + " (value count " +
                    std::to_string(uvLen) + ")");
            return 0;
        }
        uv.resize(static_cast<size_t>(uvLen));
        env->GetDoubleArrayRegion(profileUv, 0, uvLen, uv.data());
        if (env->ExceptionCheck()) return 0;
        for (double c : uv) {
            if (!std::isfinite(c) || std::abs(c) > kMaxAbsCoordinate) {
                throwJava(env, "java/lang/IllegalArgumentException", name + ": profile coordinates must be finite and within +/-" + std::to_string(kMaxAbsCoordinate));
                return 0;
            }
        }
        const size_t pn = uv.size() / 2;
        double area2 = 0.0;
        for (size_t i = 0; i < pn; ++i) {
            const size_t j = (i + 1) % pn;
            if (std::hypot(uv[2 * j] - uv[2 * i], uv[2 * j + 1] - uv[2 * i + 1]) < kMinDimension) {
                throwJava(env, "java/lang/IllegalArgumentException", name + ": profile has two coincident consecutive points");
                return 0;
            }
            area2 += uv[2 * i] * uv[2 * j + 1] - uv[2 * j] * uv[2 * i + 1];
        }
        if (!(std::abs(area2) / 2.0 > 1e-12)) {
            throwJava(env, "java/lang/IllegalArgumentException", name + ": profile has no area");
            return 0;
        }
        if (q2SelfIntersects(uv)) {
            throwJava(env, "java/lang/IllegalArgumentException", name + ": profile intersects itself");
            return 0;
        }
    } else {
        if (!std::isfinite(circleDiameter) || circleDiameter < kMinDimension || circleDiameter > kMaxDimension ||
            !std::isfinite(circleU) || !std::isfinite(circleV) || std::abs(circleU) > kMaxAbsCoordinate ||
            std::abs(circleV) > kMaxAbsCoordinate) {
            throwJava(env, "java/lang/IllegalArgumentException", name + ": circle diameter must be finite within [" + std::to_string(kMinDimension) + ", " + std::to_string(kMaxDimension) + "] and its centre finite");
            return 0;
        }
    }
    if (open) {
        const size_t pn = uv.size() / 2;
        bool tooSmall = circle ? circleDiameter < kMinOpenPocketFeature : false;
        for (size_t i = 0; i < pn; ++i) {
            const size_t j = (i + 1) % pn;
            tooSmall = tooSmall || std::hypot(uv[2 * j] - uv[2 * i], uv[2 * j + 1] - uv[2 * i + 1]) < kMinOpenPocketFeature * (1.0 - 1e-9);
        }
        if (pn > kMaxOpenPocketProfilePoints || tooSmall || (!through && !(depth >= kMinOpenPocketFeature))) {
            throwJava(env, "java/lang/IllegalArgumentException", name + ": an open pocket needs at most " + std::to_string(kMaxOpenPocketProfilePoints) + " points and profile sizes and depth of at least " + std::to_string(kMinOpenPocketFeature));
            return 0;
        }
    }
    if (!through && (!std::isfinite(depth) || depth < kMinDimension || depth > kMaxDimension)) {
        throwJava(env, "java/lang/IllegalArgumentException", name + ": depth must be finite within [" + std::to_string(kMinDimension) + ", " + std::to_string(kMaxDimension) + "], got " + std::to_string(depth));
        return 0;
    }
    if (faceIndex < 0) {
        throwJava(env, "java/lang/IllegalArgumentException", name + ": face index must not be negative, got " + std::to_string(faceIndex));
        return 0;
    }
    // Welle G3: a query names a point (corner) or an edge (wall, floor) of the profile, whose count is known here.
    const size_t profileEdgeCount = circle ? 1 : uv.size() / 2;
    const size_t profileVertexCount = circle ? 0 : uv.size() / 2;
    if (pocketQueries != nullptr) {
        for (size_t q = 0; q < pocketQueries->size(); ++q) {
            const DerivedQuery& d = (*pocketQueries)[q];
            const size_t limit = d.kind == kPocketKindCorner ? profileVertexCount : profileEdgeCount;
            if (static_cast<size_t>(d.index) >= limit || (d.kind == kPocketKindFloor && through)) {
                throwJava(env, "java/lang/IllegalArgumentException", name + ": pocket query #" + std::to_string(q) + " does not fit the profile or depth");
                return 0;
            }
        }
    }
    try {
        OpFailure fail;
        bool unknownHandle = false;
        std::vector<jint> history;
        std::vector<jint> map;
        TopoDS_Shape result;
        {
            std::lock_guard<std::mutex> lock(g_mutex);
            TopoDS_Shape* shape = findShapeLocked(handle);
            if (shape == nullptr) {
                unknownHandle = true;
            } else {
                const int solids = countSolids(*shape);
                TopTools_IndexedMapOfShape faces;
                TopExp::MapShapes(*shape, TopAbs_FACE, faces);
                Q2Frame frame;
                Q2Surface surface;
                std::string why;
                if (solids != 1 || countShells(*shape) != 1) {
                    failOp(fail, "java/lang/IllegalArgumentException", name + ": needs exactly one solid with one shell");
                } else if (faces.Extent() > kMaxPocketInputFaces) {
                    failOp(fail, "java/lang/IllegalArgumentException", name + ": shape has " + std::to_string(faces.Extent()) + " faces, more than " + std::to_string(kMaxPocketInputFaces));
                } else if (faceIndex >= faces.Extent()) {
                    failOp(fail, "java/lang/IllegalArgumentException", name + ": face index " + std::to_string(faceIndex) + " is out of range 0.." + std::to_string(faces.Extent() - 1));
                } else if (!q2FaceFrame(TopoDS::Face(faces(static_cast<int>(faceIndex + 1))), frame, surface, why)) {
                    failOp(fail, "java/lang/IllegalArgumentException", name + ": face " + std::to_string(faceIndex) + " " + why);
                } else if (surface.kind != kQ2Plane && (through || open)) {
                    failOp(fail, "java/lang/IllegalArgumentException", name + ": a pocket on a curved face must be blind and inside the face (ADR-0135)");
                } else if (surface.kind != kQ2Plane && !circle && uv.size() / 2 > static_cast<size_t>(kMaxCurvedPocketProfilePoints)) {
                    failOp(fail, "java/lang/IllegalArgumentException", name + ": a pocket on a curved face takes at most " + std::to_string(kMaxCurvedPocketProfilePoints) + " profile points (ADR-0135)");
                }
                const bool curved = surface.kind != kQ2Plane;
                Bnd_Box box;
                double extent = 0.0, margin = 0.0;
                if (fail.cls == nullptr) {
                    BRepBndLib::AddOptimal(*shape, box, Standard_False, Standard_False);
                    if (box.IsVoid()) {
                        failOp(fail, "java/lang/IllegalArgumentException", name + ": shape has no bounding box");
                    } else {
                        double x0, y0, z0, x1, y1, z1;
                        box.Get(x0, y0, z0, x1, y1, z1);
                        double lo = 1e300, hi = -1e300;
                        for (double cx : {x0, x1}) for (double cy : {y0, y1}) for (double cz : {z0, z1}) {
                            const double pr = frame.n.X() * cx + frame.n.Y() * cy + frame.n.Z() * cz;
                            lo = std::min(lo, pr);
                            hi = std::max(hi, pr);
                        }
                        extent = hi - lo;
                        margin = std::max(1e-3, 1e-3 * std::sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0) + (z1 - z0) * (z1 - z0)));
                        if (!through && !(depth < extent)) {
                            failOp(fail, "java/lang/IllegalArgumentException", name + ": depth " + std::to_string(depth) + " is not less than the extent of the body along the face normal (" + std::to_string(extent) + "); use through = true");
                        } else if (extent + 2.0 * margin > kMaxDimension) {
                            failOp(fail, "java/lang/IllegalArgumentException", name + ": body is too large for a through pocket");
                        }
                    }
                }
                if (fail.cls == nullptr) {
                    const TopoDS_Face target = TopoDS::Face(faces(static_cast<int>(faceIndex + 1)));
                    // Sub-shapes of the TOOL profile in profile order (only filled for a named pocket); read-only
                    // bookkeeping, the build calls are the same with and without it.
                    std::vector<TopoDS_Shape> profileVertices, profileEdges;
                    double seamAngle = 0.0;
                    const bool placeSeam = circle && open &&
                        q2OpenCircleSeamAngle(target, frame, circleU, circleV, circleDiameter / 2.0, seamAngle);
                    auto buildProfileFace = [&](double w, TopoDS_Face& out, bool record = false) -> bool {
                        if (circle) {
                            gp_Ax2 axis(q2At(frame, circleU, circleV, w), frame.n);
                            if (placeSeam) {
                                axis.SetXDirection(gp_Dir(frame.u.XYZ() * std::cos(seamAngle) + frame.v.XYZ() * std::sin(seamAngle)));
                            }
                            gp_Circ c(axis, circleDiameter / 2.0);
                            BRepBuilderAPI_MakeEdge e(c);
                            if (!e.IsDone()) return false;
                            if (record) profileEdges.push_back(e.Edge());
                            BRepBuilderAPI_MakeWire wire(e.Edge());
                            if (!wire.IsDone()) return false;
                            BRepBuilderAPI_MakeFace f(wire.Wire(), Standard_True);
                            if (!f.IsDone()) return false;
                            out = f.Face();
                            return true;
                        }
                        BRepBuilderAPI_MakePolygon poly;
                        for (size_t i = 0; i < uv.size() / 2; ++i) {
                            poly.Add(q2At(frame, uv[2 * i], uv[2 * i + 1], w));
                            if (!record) continue;
                            if (i > 0) {
                                if (!poly.Added()) return false;  // MakePolygon skips coincident points silently
                                profileEdges.push_back(poly.Edge());
                            }
                            profileVertices.push_back(i == 0 ? poly.FirstVertex() : poly.LastVertex());
                        }
                        poly.Close();
                        if (!poly.IsDone()) return false;
                        if (record) profileEdges.push_back(poly.Edge());
                        BRepBuilderAPI_MakeFace f(poly.Wire(), Standard_True);
                        if (!f.IsDone()) return false;
                        out = f.Face();
                        return true;
                    };
                    TopoDS_Face probe;
                    if (!buildProfileFace(0.0, probe) || !BRepCheck_Analyzer(probe).IsValid()) {
                        failOp(fail, "java/lang/IllegalArgumentException", name + ": the profile does not form a valid face");
                    } else {
                        GProp_GProps profProps;
                        BRepGProp::SurfaceProperties(probe, profProps);
                        const double profileArea = profProps.Mass();
                        // The area the pocket removes per unit depth: the whole profile, or its part on the face.
                        double commonArea = profileArea;
                        if (curved) {
                            std::vector<gp_Pnt> starts;
                            if (circle) {
                                starts.push_back(q2At(frame, circleU, circleV, margin));
                                for (int k = 0; k < kPocketCircleSamples; ++k) {
                                    const double a = 2.0 * M_PI * k / kPocketCircleSamples;
                                    starts.push_back(q2At(frame, circleU + circleDiameter / 2.0 * std::cos(a), circleV + circleDiameter / 2.0 * std::sin(a), margin));
                                }
                            } else {
                                const size_t pn = uv.size() / 2;
                                for (size_t i = 0; i < pn; ++i) {
                                    const size_t j = (i + 1) % pn;
                                    starts.push_back(q2At(frame, uv[2 * i], uv[2 * i + 1], margin));
                                    starts.push_back(q2At(frame, (uv[2 * i] + uv[2 * j]) / 2.0, (uv[2 * i + 1] + uv[2 * j + 1]) / 2.0, margin));
                                }
                            }
                            q2CheckCurvedInside(*shape, target, frame, starts, margin, depth, name, faceIndex, fail);
                        } else if (open) {
                            q2CheckOpenProfile(probe, target, profileArea, name, faceIndex, commonArea, fail);
                            if (fail.cls == nullptr) {
                                q2CheckOutsideCutsAir(
                                    probe, target, *shape, frame.n, margin, through ? extent + 2.0 * margin : depth + margin,
                                    name, faceIndex, fail);
                            }
                        } else {
                            // Contour must lie strictly inside the face: ON (touching the rim) and OUT are errors (ADR-0040, P3).
                            std::vector<gp_Pnt> samples;
                            if (circle) {
                                samples.push_back(q2At(frame, circleU, circleV, 0.0));
                                for (int k = 0; k < kPocketCircleSamples; ++k) {
                                    const double a = 2.0 * M_PI * k / kPocketCircleSamples;
                                    samples.push_back(q2At(frame, circleU + circleDiameter / 2.0 * std::cos(a), circleV + circleDiameter / 2.0 * std::sin(a), 0.0));
                                }
                            } else {
                                const size_t pn = uv.size() / 2;
                                for (size_t i = 0; i < pn; ++i) {
                                    const size_t j = (i + 1) % pn;
                                    samples.push_back(q2At(frame, uv[2 * i], uv[2 * i + 1], 0.0));
                                    samples.push_back(q2At(frame, (uv[2 * i] + uv[2 * j]) / 2.0, (uv[2 * i + 1] + uv[2 * j + 1]) / 2.0, 0.0));
                                }
                            }
                            for (const gp_Pnt& sp : samples) {
                                BRepClass_FaceClassifier cls(target, sp, 1e-7);
                                if (cls.State() != TopAbs_IN) {
                                    failOp(fail, "java/lang/IllegalArgumentException", name + ": the profile must lie completely inside face " + std::to_string(faceIndex) + " (a point of the contour is on or beyond its boundary)");
                                    break;
                                }
                            }
                            if (fail.cls == nullptr) {
                                BRepAlgoAPI_Common common(probe, target);
                                GProp_GProps cp;
                                if (common.IsDone()) BRepGProp::SurfaceProperties(common.Shape(), cp);
                                if (!common.IsDone() || std::abs(cp.Mass() - profileArea) > 1e-6 * profileArea + 1e-12) {
                                    failOp(fail, "java/lang/IllegalArgumentException", name + ": the profile must lie completely inside face " + std::to_string(faceIndex));
                                }
                            }
                        }
                        TopoDS_Face toolFace;
                        if (fail.cls == nullptr && !buildProfileFace(margin, toolFace, pocketQueries != nullptr)) {
                            failOp(fail, "java/lang/IllegalStateException", name + ": could not build the tool profile");
                        }
                        if (fail.cls == nullptr && pocketQueries != nullptr &&
                            (profileEdges.size() != profileEdgeCount || profileVertices.size() != profileVertexCount)) {
                            failOp(fail, "java/lang/IllegalStateException", name + ": the tool profile lost a point or an edge");
                        }
                        if (fail.cls == nullptr) {
                            const double length = through ? extent + 2.0 * margin : depth + margin;
                            const double effDepth = through ? extent : depth;
                            GProp_GProps before;
                            BRepGProp::VolumeProperties(*shape, before);
                            const double v0 = before.Mass();
                            BRepPrimAPI_MakePrism prism(toolFace, gp_Vec(frame.n) * -length);
                            prism.Build();
                            if (!prism.IsDone()) {
                                failOp(fail, "java/lang/IllegalStateException", name + ": could not build the pocket tool");
                            } else if (curved && [&]() {
                                           TopoDS_Face floorFace;
                                           if (!buildProfileFace(-depth, floorFace)) {
                                               failOp(fail, "java/lang/IllegalStateException", name + ": could not build the pocket floor profile");
                                               return true;
                                           }
                                           return !q2CheckCurvedTool(prism.Shape(), prism.FirstShape(), prism.LastShape(), toolFace, floorFace, target, *shape, margin, depth, name, faceIndex, fail);
                                       }()) {
                                // the failure is recorded in `fail`
                            } else {
                                BRepAlgoAPI_Cut cut(*shape, prism.Shape());
                                if (!cut.IsDone()) {
                                    failOp(fail, "java/lang/IllegalStateException", name + ": OCCT could not cut the pocket (IsDone() is false)");
                                } else {
                                    TopoDS_Shape raw = cut.Shape();
                                    const int rs = countSolids(raw);
                                    if (rs == 0) {
                                        failOp(fail, "java/lang/IllegalStateException", name + ": the pocket left no solid");
                                    } else if (rs > 1) {
                                        failOp(fail, "java/lang/IllegalStateException", name + ": the pocket splits the body into " + std::to_string(rs) + " solids");
                                    } else if (countShells(raw) != 1) {
                                        failOp(fail, "java/lang/IllegalStateException", name + ": the pocket creates an internal void");
                                    } else {
                                        result = unwrapSingleSolid(raw);
                                        const SolidCheckResult chk = runSolidChecks(result);
                                        GProp_GProps after;
                                        BRepGProp::VolumeProperties(result, after);
                                        double removed = v0 - after.Mass();
                                        if (curved) {
                                            // The default integration is too coarse for a curved cut (0.25 % off); the exact volume of the
                                            // small intersection tool x body is cheap, that of the whole result is not (ADR-0135).
                                            BRepAlgoAPI_Common removedPart(*shape, prism.Shape());
                                            GProp_GProps rp;
                                            if (removedPart.IsDone()) BRepGProp::VolumeProperties(removedPart.Shape(), rp, 1e-8, false, false);
                                            removed = removedPart.IsDone() ? rp.Mass() : 0.0;
                                        }
                                        if (!chk.valid || !chk.positiveVolume) {
                                            failOp(fail, "java/lang/IllegalStateException", name + ": the result failed OCCT's own validity check");
                                        } else if (!through && !curved && removed < commonArea * depth * (1.0 - 1e-6) - 1e-6) {
                                            // Inside solid material the removed volume is exactly area * depth; less means the
                                            // prism left the body (the material under the profile is thinner than the depth).
                                            failOp(fail, "java/lang/IllegalArgumentException", name + ": blind depth " + std::to_string(depth) + " reaches through the material under the profile; use through = true");
                                            result = TopoDS_Shape();
                                        } else if (!(removed > 1e-9 * v0) || removed > commonArea * effDepth * (1.0 + 1e-6) + 1e-6) {
                                            failOp(fail, "java/lang/IllegalStateException", name + ": implausible removed volume " + std::to_string(removed));
                                        } else if (outHistory != nullptr && !encodeEdgeHistory(cut, {shape}, result, history)) {
                                            failOp(fail, "java/lang/IllegalArgumentException", name + ": edge history exceeds the size limit");
                                        } else if (pocketQueries != nullptr &&
                                                   !encodePocketGeneration(cut, prism, profileVertices, profileEdges, result, *pocketQueries, map)) {
                                            failOp(fail, "java/lang/IllegalArgumentException", name + ": generation map exceeds the size limit");
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }  // g_mutex released here
        if (unknownHandle) {
            throwUnknownHandle(env, handle);
            return 0;
        }
        if (fail.cls != nullptr) {
            throwJava(env, fail.cls, fail.msg);
            return 0;
        }
        if (outHistory != nullptr && !publishHistory(env, outHistory, history)) return 0;
        if (outMap != nullptr && !publishHistory(env, outMap, map)) return 0;
        return registerShape(std::move(result));
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", name + ": OCCT error: " + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", name + ": native error: " + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", name + ": unknown native error");
    }
    return 0;
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativePocketShape(
    JNIEnv* env, jobject /*self*/, jlong handle, jint faceIndex, jdoubleArray profileUv, jdouble circleDiameter,
    jdouble circleU, jdouble circleV, jdouble depth, jint mode) {
    return pocketShapeImpl(env, handle, faceIndex, profileUv, circleDiameter, circleU, circleV, depth, mode, "nativePocketShape", nullptr);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativePocketShapeTracked(
    JNIEnv* env, jobject /*self*/, jlong handle, jint faceIndex, jdoubleArray profileUv, jdouble circleDiameter,
    jdouble circleU, jdouble circleV, jdouble depth, jint mode, jobjectArray outHistory) {
    if (!checkHistoryHolder(env, outHistory, "nativePocketShapeTracked")) return 0;
    return pocketShapeImpl(env, handle, faceIndex, profileUv, circleDiameter, circleU, circleV, depth, mode, "nativePocketShapeTracked", outHistory);
}

/**
 * Welle L4b (ADR-0135): the pocket frame of a face, from the very function the pocket cut uses (q2FaceFrame). Returns the
 * surface kind (0 plane, 1 cylinder, 2 cone, 3 sphere); out[0..19] = origin, n, u, v, axis point, axis direction, radius,
 * semi-angle. Refused faces throw IllegalArgumentException with the reason.
 */
JNIEXPORT jint JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativePocketFrame(JNIEnv* env, jobject /*self*/, jlong handle, jint faceIndex, jdoubleArray out) {
    const std::string name = "nativePocketFrame";
    if (out == nullptr || env->GetArrayLength(out) != 20) {
        throwJava(env, "java/lang/IllegalArgumentException", name + ": the output array must have exactly 20 elements");
        return 0;
    }
    if (faceIndex < 0) {
        throwJava(env, "java/lang/IllegalArgumentException", name + ": face index must not be negative, got " + std::to_string(faceIndex));
        return 0;
    }
    try {
        OpFailure fail;
        bool unknownHandle = false;
        double data[20] = {0};
        int kind = 0;
        {
            std::lock_guard<std::mutex> lock(g_mutex);
            TopoDS_Shape* shape = findShapeLocked(handle);
            if (shape == nullptr) {
                unknownHandle = true;
            } else {
                TopTools_IndexedMapOfShape faces;
                TopExp::MapShapes(*shape, TopAbs_FACE, faces);
                Q2Frame frame;
                Q2Surface surface;
                std::string why;
                if (faceIndex >= faces.Extent()) {
                    failOp(fail, "java/lang/IllegalArgumentException", name + ": face index " + std::to_string(faceIndex) + " is out of range 0.." + std::to_string(faces.Extent() - 1));
                } else if (!q2FaceFrame(TopoDS::Face(faces(static_cast<int>(faceIndex + 1))), frame, surface, why)) {
                    failOp(fail, "java/lang/IllegalArgumentException", name + ": face " + std::to_string(faceIndex) + " " + why);
                } else {
                    kind = surface.kind;
                    const gp_XYZ vals[6] = {frame.o.XYZ(), frame.n.XYZ(), frame.u.XYZ(), frame.v.XYZ(), surface.axisLoc.XYZ(), surface.axisDir.XYZ()};
                    for (int i = 0; i < 6; ++i) {
                        data[3 * i] = vals[i].X();
                        data[3 * i + 1] = vals[i].Y();
                        data[3 * i + 2] = vals[i].Z();
                    }
                    data[18] = surface.radius;
                    data[19] = surface.semiAngle;
                }
            }
        }
        if (unknownHandle) {
            throwUnknownHandle(env, handle);
            return 0;
        }
        if (fail.cls != nullptr) {
            throwJava(env, fail.cls, fail.msg);
            return 0;
        }
        env->SetDoubleArrayRegion(out, 0, 20, data);
        return kind;
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", name + ": OCCT error: " + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", name + ": native error: " + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", name + ": unknown native error");
    }
    return 0;
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativePocketShapeNamed(
    JNIEnv* env, jobject /*self*/, jlong handle, jint faceIndex, jdoubleArray profileUv, jdouble circleDiameter,
    jdouble circleU, jdouble circleV, jdouble depth, jint mode, jintArray queries, jobjectArray outHistory,
    jobjectArray outMap) {
    const char* fn = "nativePocketShapeNamed";
    if (!checkHistoryHolder(env, outHistory, fn) || !checkHistoryHolder(env, outMap, fn)) return 0;
    std::vector<DerivedQuery> parsed;
    if (!readPocketQueries(env, queries, fn, parsed)) return 0;
    return pocketShapeImpl(env, handle, faceIndex, profileUv, circleDiameter, circleU, circleV, depth, mode, fn, outHistory, &parsed, outMap);
}

/** Reads and validates a list of 0-based face indices; returns false with a pending Java exception. */
static bool q2ReadFaces(JNIEnv* env, jintArray faces, int maxFaces, const std::string& name, std::vector<jint>& out) {
    if (faces == nullptr) {
        throwJava(env, "java/lang/NullPointerException", name + ": faces must not be null");
        return false;
    }
    const jsize n = env->GetArrayLength(faces);
    if (n < 1 || n > maxFaces) {
        throwJava(env, "java/lang/IllegalArgumentException", name + ": faces must have between 1 and " + std::to_string(maxFaces) + " entries, got " + std::to_string(n));
        return false;
    }
    out.resize(static_cast<size_t>(n));
    env->GetIntArrayRegion(faces, 0, n, out.data());
    return !env->ExceptionCheck();
}

static const char* q2DraftStatusName(Draft_ErrorStatus s) {
    switch (s) {
        case Draft_NoError: return "NoError";
        case Draft_FaceRecomputation: return "FaceRecomputation";
        case Draft_EdgeRecomputation: return "EdgeRecomputation";
        case Draft_VertexRecomputation: return "VertexRecomputation";
    }
    return "Unknown";
}

// ---- Welle G5b (ADR-0112) helpers. All run under g_mutex. ----
/** Outward unit normal of a planar face. */
static gp_Dir g5bOutwardNormal(const TopoDS_Face& face, const BRepAdaptor_Surface& surface) {
    gp_Dir n = surface.Plane().Axis().Direction();
    if (!surface.Plane().Direct()) n.Reverse();
    if (face.Orientation() == TopAbs_REVERSED) n.Reverse();
    return n;
}

/** Largest absolute signed distance, along `dir` from `origin`, of the corners of the bounding box of `shape`. */
static void g5bProjection(const TopoDS_Shape& shape, const gp_Pnt& origin, const gp_Dir& dir, double& lo, double& hi) {
    Bnd_Box b;
    BRepBndLib::AddOptimal(shape, b, Standard_False, Standard_False);
    lo = 0.0;
    hi = 0.0;
    if (b.IsVoid()) return;
    double x0, y0, z0, x1, y1, z1;
    b.Get(x0, y0, z0, x1, y1, z1);
    lo = 1e300;
    hi = -1e300;
    for (double cx : {x0, x1}) for (double cy : {y0, y1}) for (double cz : {z0, z1}) {
        const double pr = dir.X() * (cx - origin.X()) + dir.Y() * (cy - origin.Y()) + dir.Z() * (cz - origin.Z());
        lo = std::min(lo, pr);
        hi = std::max(hi, pr);
    }
}

static bool g5bShareVertex(const TopoDS_Shape& a, const TopoDS_Shape& b) {
    TopTools_IndexedMapOfShape va;
    TopExp::MapShapes(a, TopAbs_VERTEX, va);
    for (TopExp_Explorer ex(b, TopAbs_VERTEX); ex.More(); ex.Next()) {
        if (va.Contains(ex.Current())) return true;
    }
    return false;
}

/** Whether the boxes of `a` and `b` are further apart than `distance`. */
static bool g5bBoxesApart(const TopoDS_Shape& a, const TopoDS_Shape& b, double distance) {
    Bnd_Box ba, bb;
    BRepBndLib::Add(a, ba, Standard_False);
    BRepBndLib::Add(b, bb, Standard_False);
    if (ba.IsVoid() || bb.IsVoid()) return false;
    ba.Enlarge(distance);
    return ba.IsOut(bb);
}

/** Unit surface normal of `face` at the parameter `t` of `edge`; false if it cannot be evaluated. */
static bool g5bNormalOnEdge(const TopoDS_Edge& edge, const TopoDS_Face& face, double fraction, gp_Vec& normal) {
    double first = 0.0, last = 0.0;
    const Handle(Geom2d_Curve) curve = BRep_Tool::CurveOnSurface(edge, face, first, last);
    if (curve.IsNull()) return false;
    const gp_Pnt2d uv = curve->Value(first + (last - first) * fraction);
    BRepAdaptor_Surface surface(face);
    gp_Pnt point;
    gp_Vec du, dv;
    surface.D1(uv.X(), uv.Y(), point, du, dv);
    normal = du.Crossed(dv);
    if (!(normal.Magnitude() > 1e-12)) return false;
    normal.Normalize();
    return true;
}

/** Whether the two different faces on `edge` are tangent (G1) along it. An edge that cannot be evaluated counts as tangent. */
static bool g5bTangentAlong(const TopoDS_Edge& edge, const TopoDS_Face& a, const TopoDS_Face& b) {
    for (double fraction : {0.25, 0.5, 0.75}) {
        gp_Vec na, nb;
        if (!g5bNormalOnEdge(edge, a, fraction, na) || !g5bNormalOnEdge(edge, b, fraction, nb)) return true;
        if (na.Crossed(nb).Magnitude() > 1e-4) return false;
    }
    return true;
}

/**
 * OCCT drafts the whole tangent chain of a selected face, whatever was selected (spike DC5). Returns the 0-based
 * indices of the faces tangentially connected to the selection that are not part of it.
 */
static std::vector<int> g5bMissingTangentFaces(const TopoDS_Shape& shape, const TopTools_IndexedMapOfShape& faces, const std::vector<jint>& selected) {
    TopTools_IndexedDataMapOfShapeListOfShape edgeFaces;
    TopExp::MapShapesAndAncestors(shape, TopAbs_EDGE, TopAbs_FACE, edgeFaces);
    std::vector<char> inChain(faces.Extent(), 0), chosen(faces.Extent(), 0);
    std::vector<int> queue;
    for (jint i : selected) {
        inChain[i] = 1;
        chosen[i] = 1;
        queue.push_back(i);
    }
    for (size_t head = 0; head < queue.size(); ++head) {
        const TopoDS_Face face = TopoDS::Face(faces(queue[head] + 1));
        for (TopExp_Explorer ex(face, TopAbs_EDGE); ex.More(); ex.Next()) {
            const TopoDS_Edge edge = TopoDS::Edge(ex.Current());
            if (BRep_Tool::Degenerated(edge) || !edgeFaces.Contains(edge)) continue;
            for (TopTools_ListOfShape::Iterator it(edgeFaces.FindFromKey(edge)); it.More(); it.Next()) {
                const int other = faces.FindIndex(it.Value()) - 1;
                if (other < 0 || other == queue[head] || inChain[other]) continue;
                if (g5bTangentAlong(edge, face, TopoDS::Face(faces(other + 1)))) {
                    inChain[other] = 1;
                    queue.push_back(other);
                }
            }
        }
    }
    std::vector<int> missing;
    for (int i = 0; i < faces.Extent(); ++i) {
        if (inChain[i] && !chosen[i]) missing.push_back(i);
    }
    return missing;
}

/**
 * Draft of curved faces: a drafted face moves by at most `delta` = h * tan(angle). Two faces that share no vertex must
 * be further apart than they can move together, or the drafted body may intersect itself without any OCCT check
 * noticing (spikes dc4w, dc4two). Returns a message for the first violation.
 */
static std::string g5bDraftClearance(const TopTools_IndexedMapOfShape& faces, const std::vector<jint>& selected, const gp_Pnt& origin,
                                     const gp_Dir& pull, const std::vector<double>& tangents) {
    std::vector<double> delta(faces.Extent(), 0.0);
    for (jint i : selected) {
        double lo, hi;
        g5bProjection(faces(static_cast<int>(i + 1)), origin, pull, lo, hi);
        delta[i] = std::max(std::abs(lo), std::abs(hi)) * tangents[static_cast<size_t>(i)];
    }
    for (jint i : selected) {
        const TopoDS_Shape& face = faces(static_cast<int>(i + 1));
        for (int j = 0; j < faces.Extent(); ++j) {
            if (j == i) continue;
            const TopoDS_Shape& other = faces(j + 1);
            const double needed = delta[i] + delta[j] + kMinCylinderRadius;
            if (g5bBoxesApart(face, other, needed) || g5bShareVertex(face, other)) continue;
            BRepExtrema_DistShapeShape distance(face, other);
            if (!distance.IsDone() || !(distance.Value() > needed)) {
                return "draft would move face " + std::to_string(i) + " too close to face " + std::to_string(j) +
                       " (they need a clearance of more than " + std::to_string(needed) + ")";
            }
        }
    }
    return std::string();
}

/**
 * Recess: nothing but the faces around face i may lie within `depth` below it. A body thinner than `depth`, a hole,
 * cavity or step under the face is refused before OCCT sees it (spikes rc1, rc3big, rc6, rc11).
 */
static std::string g5bRecessReach(const TopTools_IndexedMapOfShape& faces, const std::vector<jint>& selected, const std::vector<TopoDS_Shape>& slabs) {
    for (size_t s = 0; s < selected.size(); ++s) {
        const TopoDS_Shape& face = faces(static_cast<int>(selected[s] + 1));
        for (int j = 0; j < faces.Extent(); ++j) {
            const TopoDS_Shape& other = faces(j + 1);
            if (j == selected[s] || g5bBoxesApart(slabs[s], other, 1e-6) || g5bShareVertex(face, other)) continue;
            BRepExtrema_DistShapeShape distance(slabs[s], other);
            if (!distance.IsDone() || !(distance.Value() > 1e-6)) {
                return "recess depth reaches through the body or into face " + std::to_string(j) + " below face " + std::to_string(selected[s]);
            }
        }
    }
    return std::string();
}

// ---------------------------------------------------------------------------------------------------------------
// Welle M8 (ADR-0148): recess that consumes blind pockets below a planar face.
// The recess is the Boolean cut of the body by the prism of the selected face with its consumed pocket openings
// filled. Only entered when g5bRecessReach reports a violation that is explained entirely by such pockets; every
// other input keeps the unchanged ADR-0112/0140 path and its messages.
// Welle M10 (ADR-0150): partly consumed components (a sub-pocket deeper than the depth) are cut down to the depth plane;
// the classification differs, the construction and its checks are unchanged.
// ---------------------------------------------------------------------------------------------------------------

enum class M8Kind { Consumed, Partial, Coincident, Boss, Other };

struct M8FacePlan {
    TopoDS_Face filled;
    std::vector<int> consumed;  // 0-based face indices of the consumed pocket components
    std::vector<int> partial;   // Welle M10: components that cross the depth plane (walls shortened, deeper faces kept)
};

/** Faces reachable from `wire` without crossing face `faceIndex` (the pocket or boss behind an inner wire). */
static std::vector<int> m8Component(
    const TopTools_IndexedDataMapOfShapeListOfShape& edgeFaces, const TopTools_IndexedMapOfShape& faces, int faceIndex,
    const TopoDS_Wire& wire) {
    std::vector<int> comp;
    std::vector<bool> seen(static_cast<size_t>(faces.Extent()), false);
    seen[static_cast<size_t>(faceIndex)] = true;
    auto visit = [&](const TopoDS_Shape& s) {
        TopTools_IndexedMapOfShape es;
        TopExp::MapShapes(s, TopAbs_EDGE, es);
        for (int e = 1; e <= es.Extent(); ++e) {
            const int at = edgeFaces.FindIndex(es(e));
            if (at <= 0) continue;
            for (TopTools_ListOfShape::Iterator it(edgeFaces.FindFromIndex(at)); it.More(); it.Next()) {
                const int f = faces.FindIndex(it.Value()) - 1;
                if (f >= 0 && !seen[static_cast<size_t>(f)]) {
                    seen[static_cast<size_t>(f)] = true;
                    comp.push_back(f);
                }
            }
        }
    };
    visit(wire);
    for (size_t q = 0; q < comp.size(); ++q) visit(faces(comp[q] + 1));
    return comp;
}

/** The face of `comp` that reaches deepest below the plane (origin, n); -1 for an empty component. */
static int m8DeepestFace(const TopTools_IndexedMapOfShape& faces, const std::vector<int>& comp, const gp_Pnt& origin, const gp_Dir& n) {
    // Walls and floor of a pocket share the same lowest point; the floor is the one that does not reach higher (smallest hi).
    const double tie = 1e-6;
    int best = -1;
    double bestLo = 1e300, bestHi = 1e300;
    for (int f : comp) {
        double lo, hi;
        g5bProjection(faces(f + 1), origin, n, lo, hi);
        if (lo < bestLo - tie || (lo <= bestLo + tie && hi < bestHi)) {
            bestLo = lo;
            bestHi = hi;
            best = f;
        }
    }
    return best;
}

static M8Kind m8Classify(
    const TopTools_IndexedMapOfShape& faces, const std::vector<int>& comp, const gp_Pnt& origin, const gp_Dir& n, double depth,
    double margin) {
    const double tol = 1e-6;
    double minLo = 1e300, maxHi = -1e300;
    for (int f : comp) {
        double lo, hi;
        g5bProjection(faces(f + 1), origin, n, lo, hi);
        minLo = std::min(minLo, lo);
        maxHi = std::max(maxHi, hi);
    }
    if (!(minLo < -tol)) return M8Kind::Boss;
    if (maxHi > tol) return M8Kind::Other;
    if (minLo < -(depth + margin)) return M8Kind::Other;
    if (minLo <= -(depth - margin)) return M8Kind::Coincident;
    return M8Kind::Consumed;
}

/** True if a face of `comp` shares an edge with the outer wire of face `faceIndex` (the component reaches the body's boundary). */
static bool m10TouchesOuterWire(
    const TopTools_IndexedMapOfShape& faces, const TopoDS_Wire& outer, const std::vector<int>& comp) {
    TopTools_IndexedMapOfShape outerEdges;
    TopExp::MapShapes(outer, TopAbs_EDGE, outerEdges);
    for (int f : comp) {
        TopTools_IndexedMapOfShape es;
        TopExp::MapShapes(faces(f + 1), TopAbs_EDGE, es);
        for (int e = 1; e <= es.Extent(); ++e) {
            if (outerEdges.Contains(es(e))) return true;
        }
    }
    return false;
}

/**
 * Welle M10 (ADR-0150): classifies a component that m8Classify left as Other because it reaches below the depth.
 * Partial if it crosses the depth plane only through side walls parallel to n (planes containing n, cylinders along n),
 * has faces above the plane (deleted) and faces below it (kept), and never touches the outer wire of the selected face
 * or another selected face. Coincident if a face lies within `margin` of the depth plane. Everything unsure stays Other
 * (the old message), fail closed.
 */
static M8Kind m10ClassifyPartial(
    const TopTools_IndexedMapOfShape& faces, const std::vector<jint>& idx, const TopoDS_Wire& outer, const std::vector<int>& comp,
    const gp_Pnt& origin, const gp_Dir& n, double depth, double margin) {
    const double tol = 1e-6;
    for (int f : comp) {
        if (std::find(idx.begin(), idx.end(), static_cast<jint>(f)) != idx.end()) return M8Kind::Other;
    }
    if (m10TouchesOuterWire(faces, outer, comp)) return M8Kind::Other;
    int above = 0, crossing = 0;
    std::vector<int> crossingFaces;
    for (int f : comp) {
        double lo, hi;
        g5bProjection(faces(f + 1), origin, n, lo, hi);
        if (hi > tol) return M8Kind::Other;
        if (lo >= -(depth - margin)) {
            ++above;
        } else if (hi <= -(depth + margin)) {
            continue;  // below: stays
        } else if (lo < -(depth + margin) && hi > -(depth - margin)) {
            ++crossing;
            crossingFaces.push_back(f);
        } else {
            return M8Kind::Coincident;
        }
    }
    for (int f : crossingFaces) {
        BRepAdaptor_Surface s(TopoDS::Face(faces(f + 1)));
        bool ok = false;
        if (s.GetType() == GeomAbs_Plane) ok = std::abs(s.Plane().Axis().Direction().Dot(n)) <= 1e-9;
        else if (s.GetType() == GeomAbs_Cylinder) ok = std::abs(s.Cylinder().Axis().Direction().Dot(n)) >= 1.0 - 1e-9;
        if (!ok) return M8Kind::Other;
    }
    if (above == 0 || crossing == 0) return M8Kind::Other;
    return M8Kind::Partial;
}

/** "" if every face next to a retained wire of the face is parallel to `n` (plane containing it, or cylinder along it). */
static std::string m8ParallelWalls(
    const TopTools_IndexedDataMapOfShapeListOfShape& edgeFaces, const TopTools_IndexedMapOfShape& faces, int faceIndex,
    const std::vector<TopoDS_Wire>& wires, const gp_Dir& n) {
    for (const TopoDS_Wire& w : wires) {
        TopTools_IndexedMapOfShape es;
        TopExp::MapShapes(w, TopAbs_EDGE, es);
        for (int e = 1; e <= es.Extent(); ++e) {
            const int at = edgeFaces.FindIndex(es(e));
            if (at <= 0) continue;
            for (TopTools_ListOfShape::Iterator it(edgeFaces.FindFromIndex(at)); it.More(); it.Next()) {
                if (faces.FindIndex(it.Value()) - 1 == faceIndex) continue;
                BRepAdaptor_Surface s(TopoDS::Face(it.Value()));
                bool ok = false;
                if (s.GetType() == GeomAbs_Plane) ok = std::abs(s.Plane().Axis().Direction().Dot(n)) <= 1e-9;
                else if (s.GetType() == GeomAbs_Cylinder) ok = std::abs(s.Cylinder().Axis().Direction().Dot(n)) >= 1.0 - 1e-9;
                if (!ok) {
                    return "recess with a topology change needs side walls parallel to the recess direction around face " +
                           std::to_string(faceIndex) + " (ADR-0148)";
                }
            }
        }
    }
    return std::string();
}

/**
 * Decides whether the reach violation of g5bRecessReach is a recess M8 can do. Returns 0 (not applicable: keep the
 * old message), 1 (refuse with `refusal`) or 2 (go, `plans` filled, one per selected face).
 */
static int m8Evaluate(
    const TopoDS_Shape& shape, const TopTools_IndexedMapOfShape& faces, const std::vector<jint>& idx,
    const std::vector<TopoDS_Shape>& slabs, double depth, double margin, std::vector<M8FacePlan>& plans, std::string& refusal) {
    TopTools_IndexedDataMapOfShapeListOfShape edgeFaces;
    TopExp::MapShapesAndAncestors(shape, TopAbs_EDGE, TopAbs_FACE, edgeFaces);
    plans.clear();
    bool anyConsumed = false;
    int bossOn = -1;
    std::vector<std::vector<TopoDS_Wire>> retainedWires;
    for (size_t s = 0; s < idx.size(); ++s) {
        const TopoDS_Face face = TopoDS::Face(faces(static_cast<int>(idx[s] + 1)));
        BRepAdaptor_Surface surface(face);
        const gp_Dir normal = g5bOutwardNormal(face, surface);
        const gp_Pnt origin = surface.Plane().Location();
        const TopoDS_Wire outer = BRepTools::OuterWire(face);
        M8FacePlan plan;
        std::vector<TopoDS_Wire> retained;
        retained.push_back(outer);
        std::vector<TopoDS_Wire> kept;
        for (TopoDS_Iterator it(face, Standard_False, Standard_False); it.More(); it.Next()) {
            if (it.Value().ShapeType() != TopAbs_WIRE || it.Value().IsSame(outer)) continue;
            const TopoDS_Wire w = TopoDS::Wire(it.Value());
            const std::vector<int> comp = m8Component(edgeFaces, faces, idx[s], w);
            M8Kind kind = m8Classify(faces, comp, origin, normal, depth, margin);
            if (kind == M8Kind::Other) kind = m10ClassifyPartial(faces, idx, outer, comp, origin, normal, depth, margin);
            if (kind == M8Kind::Consumed) {
                plan.consumed.insert(plan.consumed.end(), comp.begin(), comp.end());
            } else if (kind == M8Kind::Partial) {
                plan.partial.insert(plan.partial.end(), comp.begin(), comp.end());
            } else if (kind == M8Kind::Coincident) {
                refusal = "recess depth reaches through the body or into face " + std::to_string(m8DeepestFace(faces, comp, origin, normal)) +
                          " below face " + std::to_string(idx[s]) + ": the depth lies within the tolerance of a pocket floor, coincident faces would merge (ADR-0148)";
                return 1;
            } else {
                if (kind == M8Kind::Boss && bossOn < 0) bossOn = idx[s];
                retained.push_back(w);
                kept.push_back(w);
            }
        }
        if (!plan.consumed.empty() || !plan.partial.empty()) anyConsumed = true;
        BRep_Builder builder;
        TopoDS_Face filled = TopoDS::Face(face.EmptyCopied());
        builder.Add(filled, outer);
        for (const TopoDS_Wire& w : kept) builder.Add(filled, w);
        plan.filled = filled;
        plans.push_back(plan);
        retainedWires.push_back(retained);
    }
    if (!anyConsumed) return 0;
    if (bossOn >= 0) {
        // The cut leaves a column below a boss: its walls would be split in two coplanar faces, so it is refused.
        refusal = "recess with a topology change cannot take face " + std::to_string(bossOn) +
                  " that also carries a raised boss: the boss walls would be split (ADR-0148)";
        return 1;
    }
    // every face the old rule refuses must belong to a pocket the depth consumes
    for (size_t s = 0; s < idx.size(); ++s) {
        for (int j = 0; j < faces.Extent(); ++j) {
            const TopoDS_Shape& other = faces(j + 1);
            if (j == idx[s] || g5bBoxesApart(slabs[s], other, 1e-6) || g5bShareVertex(faces(static_cast<int>(idx[s] + 1)), other)) continue;
            BRepExtrema_DistShapeShape distance(slabs[s], other);
            if (distance.IsDone() && distance.Value() > 1e-6) continue;
            if (std::find(plans[s].consumed.begin(), plans[s].consumed.end(), j) == plans[s].consumed.end() &&
                std::find(plans[s].partial.begin(), plans[s].partial.end(), j) == plans[s].partial.end()) {
                return 0;
            }
        }
    }
    for (size_t a = 0; a < idx.size(); ++a) {
        for (size_t b = a + 1; b < idx.size(); ++b) {
            if (g5bShareVertex(faces(static_cast<int>(idx[a] + 1)), faces(static_cast<int>(idx[b] + 1)))) {
                refusal = "recess with a topology change cannot take faces " + std::to_string(idx[a]) + " and " + std::to_string(idx[b]) +
                          " that share a vertex (ADR-0148)";
                return 1;
            }
        }
    }
    for (size_t s = 0; s < idx.size(); ++s) {
        const TopoDS_Face face = TopoDS::Face(faces(static_cast<int>(idx[s] + 1)));
        BRepAdaptor_Surface surface(face);
        const std::string why = m8ParallelWalls(edgeFaces, faces, idx[s], retainedWires[s], g5bOutwardNormal(face, surface));
        if (!why.empty()) {
            refusal = why;
            return 1;
        }
    }
    return 2;
}

/** Volume of the symmetric difference of two solids, or a large value if a Boolean fails. */
static double m8SymmetricDifference(const TopoDS_Shape& a, const TopoDS_Shape& b) {
    double total = 0.0;
    for (int pass = 0; pass < 2; ++pass) {
        BRepAlgoAPI_Cut cut(pass == 0 ? a : b, pass == 0 ? b : a);
        if (!cut.IsDone()) return 1e300;
        GProp_GProps p;
        BRepGProp::VolumeProperties(cut.Shape(), p);
        total += std::abs(p.Mass());
    }
    return total;
}

static void m8RecessByCut(
    const std::string& name, const TopoDS_Shape& shape, const TopTools_IndexedMapOfShape& allFaces, const std::vector<jint>& idx,
    const std::vector<M8FacePlan>& plans, double depth, bool wantHistory, OpFailure& fail, TopoDS_Shape& result,
    std::vector<jint>& history) {
    GProp_GProps before;
    BRepGProp::VolumeProperties(shape, before);
    const double v0 = before.Mass();
    const double tolerance = 1e-9 * v0 + 1e-9;
    std::vector<std::shared_ptr<BRepPrimAPI_MakePrism>> prisms;
    TopTools_ListOfShape arguments, tools;
    arguments.Append(shape);
    double areaDepth = 0.0;
    for (size_t k = 0; k < idx.size(); ++k) {
        const TopoDS_Face face = TopoDS::Face(allFaces(static_cast<int>(idx[k] + 1)));
        BRepAdaptor_Surface surface(face);
        const gp_Dir normal = g5bOutwardNormal(face, surface);
        auto prism = std::make_shared<BRepPrimAPI_MakePrism>(plans[k].filled, gp_Vec(normal) * -depth);
        if (!prism->IsDone()) {
            failOp(fail, "java/lang/IllegalStateException", name + ": cannot build the recess volume below face " + std::to_string(idx[k]));
            return;
        }
        tools.Append(prism->Shape());
        GProp_GProps area;
        BRepGProp::SurfaceProperties(plans[k].filled, area);
        areaDepth += area.Mass() * depth;
        prisms.push_back(prism);
    }
    BRepAlgoAPI_Cut cut;
    cut.SetArguments(arguments);
    cut.SetTools(tools);
    cut.SetNonDestructive(Standard_True);
    cut.SetRunParallel(Standard_False);
    cut.SetFuzzyValue(0.0);
    cut.Build();
    if (!cut.IsDone() || cut.HasErrors()) {
        failOp(fail, "java/lang/IllegalStateException", name + ": the recess volume could not be cut from the body (ADR-0148)");
        return;
    }
    const TopoDS_Shape raw = cut.Shape();
    const int solids = countSolids(raw);
    if (solids > 1) {
        failOp(fail, "java/lang/IllegalArgumentException", name + ": the recess would split the body into " + std::to_string(solids) + " pieces (ADR-0148)");
        return;
    }
    if (solids != 1 || countShells(raw) != 1) {
        failOp(fail, "java/lang/IllegalStateException", name + ": the recess did not leave exactly one solid with one shell (ADR-0148)");
        return;
    }
    const TopoDS_Shape cutResult = unwrapSingleSolid(raw);
    const SolidCheckResult chk = runSolidChecks(cutResult);
    if (!chk.valid || !chk.positiveVolume) {
        failOp(fail, "java/lang/IllegalStateException", name + ": the result failed OCCT's own validity check");
        return;
    }
    Bnd_Box rb;
    BRepBndLib::AddOptimal(cutResult, rb, Standard_False, Standard_False);
    bool inBounds = !rb.IsVoid();
    if (inBounds) {
        double x0, y0, z0, x1, y1, z1;
        rb.Get(x0, y0, z0, x1, y1, z1);
        for (double c : {x0, y0, z0, x1, y1, z1}) inBounds = inBounds && std::isfinite(c) && std::abs(c) <= kMaxAbsCoordinate;
    }
    if (!inBounds) {
        failOp(fail, "java/lang/IllegalArgumentException", name + ": result must stay within +/-" + std::to_string(kMaxAbsCoordinate));
        return;
    }
    GProp_GProps after;
    BRepGProp::VolumeProperties(cutResult, after);
    const double removed = v0 - after.Mass();
    if (!(removed > 1e-12 * v0) || removed > areaDepth * (1.0 + 1e-3) + 1e-6) {
        failOp(fail, "java/lang/IllegalStateException", name + ": implausible volume change " + std::to_string(-removed) + " (inward offset expected, at most area * depth)");
        return;
    }
    if (!BRepAlgoAPI_Check(cutResult, Standard_True, Standard_True).IsValid()) {
        failOp(fail, "java/lang/IllegalStateException", name + ": recess result intersects itself");
        return;
    }
    {
        TopTools_ListOfShape resultList;
        resultList.Append(cutResult);
        BRepAlgoAPI_Common taken;
        TopTools_ListOfShape bodyList;
        bodyList.Append(shape);
        taken.SetArguments(bodyList);
        taken.SetTools(tools);
        taken.Build();
        GProp_GProps takenProps;
        if (taken.IsDone()) BRepGProp::VolumeProperties(taken.Shape(), takenProps);
        if (!taken.IsDone() || !(std::abs(takenProps.Mass() - removed) <= tolerance)) {
            failOp(fail, "java/lang/IllegalStateException", name + ": the removed volume differs from the recess volume (ADR-0148)");
            return;
        }
        BRepAlgoAPI_Cut added(cutResult, shape);
        GProp_GProps addedProps;
        if (added.IsDone()) BRepGProp::VolumeProperties(added.Shape(), addedProps);
        if (!added.IsDone() || !(std::abs(addedProps.Mass()) <= tolerance)) {
            failOp(fail, "java/lang/IllegalStateException", name + ": the recess would add material");
            return;
        }
        BRepAlgoAPI_Common left;
        left.SetArguments(resultList);
        left.SetTools(tools);
        left.Build();
        GProp_GProps leftProps;
        if (left.IsDone()) BRepGProp::VolumeProperties(left.Shape(), leftProps);
        if (!left.IsDone() || !(std::abs(leftProps.Mass()) <= tolerance)) {
            failOp(fail, "java/lang/IllegalStateException", name + ": material remains within the depth below a recessed face");
            return;
        }
    }
    // Cross-check against the offset (the ADR-0112 semantics). If the offset gives no solid, the invariants above stand alone.
    // Welle M10 (ADR-0150): not for partly consumed pockets. There the offset of OCCT 7.9.3 either gives no solid or drops
    // the sub-pocket (measured: the symmetric difference is exactly the volume of the sub-pockets, 1280 on the 16-pocket
    // plate, 32 on the step), while the hand-computed volumes confirm the Boolean. The invariants above (removed volume =
    // Common with the tools, nothing added, nothing left in the tools, one valid solid) decide alone.
    bool anyPartial = false;
    for (const M8FacePlan& plan : plans) anyPartial = anyPartial || !plan.partial.empty();
    if (!anyPartial) try {
        BRepOffset_MakeOffset offset;
        offset.Initialize(shape, 0.0, Precision::Confusion(), BRepOffset_Skin, Standard_True, Standard_False, GeomAbs_Intersection, Standard_False);
        for (jint i : idx) offset.SetOffsetOnFace(TopoDS::Face(allFaces(static_cast<int>(i + 1))), -depth);
        offset.MakeOffsetShape();
        if (offset.IsDone() && !offset.Shape().IsNull() && countSolids(offset.Shape()) == 1 && countShells(offset.Shape()) == 1) {
            const TopoDS_Shape viaOffset = unwrapSingleSolid(offset.Shape());
            const SolidCheckResult oc = runSolidChecks(viaOffset);
            if (oc.valid && oc.positiveVolume && !(m8SymmetricDifference(viaOffset, cutResult) <= 1e-7 * v0 + 1e-9)) {
                failOp(fail, "java/lang/IllegalStateException", name + ": offset and boolean results disagree (ADR-0148)");
                return;
            }
        }
    } catch (const Standard_Failure&) {
        // no usable offset: the invariants above decide
    }
    result = cutResult;
    if (!wantHistory) return;
    const bool encoded = encodeOneToOneHistory(
        shape, result,
        [&](const TopoDS_Shape& edge, const TopTools_IndexedMapOfShape& out, std::vector<jint>& images) {
            addResultEdge(out, edge, images);
            for (TopTools_ListOfShape::Iterator it(cut.Modified(edge)); it.More(); it.Next()) addResultEdge(out, it.Value(), images);
            for (const auto& prism : prisms) {
                TopoDS_Shape last;
                try {
                    last = prism->LastShape(edge);
                } catch (const Standard_Failure&) {
                    last.Nullify();
                }
                if (last.IsNull() || last.ShapeType() != TopAbs_EDGE) continue;
                addResultEdge(out, last, images);
                for (TopTools_ListOfShape::Iterator it(cut.Modified(last)); it.More(); it.Next()) addResultEdge(out, it.Value(), images);
            }
        },
        [&](const TopoDS_Shape& edge) { return static_cast<bool>(cut.IsDeleted(edge)); }, history);
    if (!encoded) {
        failOp(fail, "java/lang/IllegalArgumentException", name + ": edge history exceeds the size limit");
        return;
    }
    const size_t edgeEnd = history.size();
    bool faceOk = false;
    try {
        faceOk = appendOneToOneSection(
            TopAbs_FACE, shape, result,
            [&](const TopoDS_Shape& face, const TopTools_IndexedMapOfShape& out, std::vector<jint>& images) {
                addResultFace(out, face, images);
                for (TopTools_ListOfShape::Iterator it(cut.Modified(face)); it.More(); it.Next()) addResultFace(out, it.Value(), images);
                for (size_t k = 0; k < idx.size(); ++k) {
                    if (!face.IsSame(allFaces(static_cast<int>(idx[k] + 1)))) continue;
                    const TopoDS_Shape last = prisms[k]->LastShape();
                    addResultFace(out, last, images);
                    for (TopTools_ListOfShape::Iterator it(cut.Modified(last)); it.More(); it.Next()) addResultFace(out, it.Value(), images);
                }
            },
            [&](const TopoDS_Shape& face) { return static_cast<bool>(cut.IsDeleted(face)); }, kMaxHistoryInts, history);
    } catch (const Standard_Failure&) {
        faceOk = false;
    }
    if (!faceOk) history.resize(edgeEnd);
}

/** Name of a surface kind for the draft refusal message (ADR-0138). */
static const char* draftSurfaceKindName(GeomAbs_SurfaceType t) {
    switch (t) {
        case GeomAbs_Sphere: return "a sphere";
        case GeomAbs_Torus: return "a torus";
        case GeomAbs_BezierSurface:
        case GeomAbs_BSplineSurface: return "a free-form surface";
        case GeomAbs_SurfaceOfRevolution: return "a surface of revolution";
        case GeomAbs_SurfaceOfExtrusion: return "an extrusion surface";
        case GeomAbs_OffsetSurface: return "an offset surface";
        default: return "another surface";
    }
}

/**
 * ADR-0138 K-rules. OCCT sets a drafted cone to the ABSOLUTE angle (spike K1/K8): the new semi-angle along the pull
 * direction is -s*angle (s = +1 for an outer cone, -1 for a bore) and the radius at the neutral plane is kept, so
 * R'(h) = r_n - s*h*tan(angle). The original cone must not reach its apex inside the face (OCCT crashes there, spike K10)
 * and neither original nor drafted radius may fall below kMinCylinderRadius. Returns a message or "".
 * `s` and `rn` are reported to the caller. Every comparison is written `!(x > y)` so a NaN is a refusal.
 */
static std::string g5bConeDraftViolation(const TopoDS_Face& face, const gp_Cone& cone, const gp_Pnt& origin, const gp_Dir& pull,
                                         double angleDeg, double& sOut, double& rnOut, double& tanOriginalOut) {
    const double axisDot = cone.Axis().Direction().Dot(pull);
    const double semi = cone.SemiAngle();
    const bool outer = (face.Orientation() != TopAbs_REVERSED) == cone.Position().Direct();
    const double s = outer ? 1.0 : -1.0;
    const double hLoc = pull.X() * (cone.Location().X() - origin.X()) + pull.Y() * (cone.Location().Y() - origin.Y()) +
                        pull.Z() * (cone.Location().Z() - origin.Z());
    const double tanSemi = std::tan(semi);
    const double rn = cone.RefRadius() + tanSemi * (0.0 - hLoc) / axisDot;
    const double tanTheta = std::tan(std::abs(angleDeg) * M_PI / 180.0);
    const double signedTan = angleDeg > 0 ? tanTheta : -tanTheta;
    double lo, hi;
    g5bProjection(face, origin, pull, lo, hi);
    sOut = s;
    rnOut = rn;
    tanOriginalOut = std::abs(tanSemi);
    for (double h : {lo, hi}) {
        const double original = cone.RefRadius() + tanSemi * (h - hLoc) / axisDot;
        const double drafted = rn - s * h * signedTan;
        if (!std::isfinite(original) || !std::isfinite(drafted) || !(original > kMinCylinderRadius) || !(drafted > kMinCylinderRadius)) {
            return "draft would shrink cone face to a radius below 1e-3 or across its apex";
        }
    }
    return std::string();
}

static jlong draftShapeImpl(
    JNIEnv* env, jlong handle, jintArray faces, jdouble angleDeg, jdouble ox, jdouble oy, jdouble oz, jdouble nx,
    jdouble ny, jdouble nz, const char* fn, jobjectArray outHistory) {
    const std::string name(fn);
    std::vector<jint> idx;
    if (!q2ReadFaces(env, faces, kMaxDraftFaces, name, idx)) return 0;
    if (!std::isfinite(angleDeg) || std::abs(angleDeg) < kMinDraftAngleDeg || !(std::abs(angleDeg) < kMaxDraftAngleDeg)) {
        throwJava(env, "java/lang/IllegalArgumentException", name + ": angle must be finite with " + std::to_string(kMinDraftAngleDeg) + " <= |angle| < " + std::to_string(kMaxDraftAngleDeg) + " degrees, got " + std::to_string(angleDeg));
        return 0;
    }
    for (double c : {ox, oy, oz}) {
        if (!std::isfinite(c) || std::abs(c) > kMaxAbsCoordinate) {
            throwJava(env, "java/lang/IllegalArgumentException", name + ": neutral plane origin must be finite within +/-" + std::to_string(kMaxAbsCoordinate));
            return 0;
        }
    }
    const double len = std::sqrt(nx * nx + ny * ny + nz * nz);
    if (!std::isfinite(len) || len < kMinDirectionLength) {
        throwJava(env, "java/lang/IllegalArgumentException", name + ": pull direction must be finite and not zero");
        return 0;
    }
    {
        std::vector<jint> sorted(idx);
        std::sort(sorted.begin(), sorted.end());
        for (size_t i = 0; i < sorted.size(); ++i) {
            if (sorted[i] < 0 || (i > 0 && sorted[i] == sorted[i - 1])) {
                throwJava(env, "java/lang/IllegalArgumentException", name + ": face indices must be non-negative and unique");
                return 0;
            }
        }
    }
    try {
        OpFailure fail;
        bool unknownHandle = false;
        std::vector<jint> history;
        TopoDS_Shape result;
        {
            std::lock_guard<std::mutex> lock(g_mutex);
            TopoDS_Shape* shape = findShapeLocked(handle);
            if (shape == nullptr) {
                unknownHandle = true;
            } else {
                TopTools_IndexedMapOfShape allFaces;
                TopExp::MapShapes(*shape, TopAbs_FACE, allFaces);
                if (countSolids(*shape) != 1 || countShells(*shape) != 1) {
                    failOp(fail, "java/lang/IllegalArgumentException", name + ": needs exactly one solid with one shell");
                } else if (allFaces.Extent() > kMaxDraftInputFaces) {
                    failOp(fail, "java/lang/IllegalArgumentException", name + ": shape has " + std::to_string(allFaces.Extent()) + " faces, more than " + std::to_string(kMaxDraftInputFaces));
                }
                bool curved = false;
                bool anyCone = false;
                // Per selected face: tangent of the largest angle change (cone: |original semi-angle| + angle) for the clearance
                // and volume bound; expected semi-angle (along pull) of a drafted cone, NaN for other faces.
                std::vector<double> tangents(static_cast<size_t>(allFaces.Extent()), std::tan(std::abs(angleDeg) * M_PI / 180.0));
                std::vector<double> expectedSemi(static_cast<size_t>(allFaces.Extent()), std::nan(""));
                for (size_t i = 0; i < idx.size() && fail.cls == nullptr; ++i) {
                    if (idx[i] >= allFaces.Extent()) {
                        failOp(fail, "java/lang/IllegalArgumentException", name + ": face index " + std::to_string(idx[i]) + " is out of range 0.." + std::to_string(allFaces.Extent() - 1));
                        break;
                    }
                    const TopoDS_Face face = TopoDS::Face(allFaces(static_cast<int>(idx[i] + 1)));
                    BRepAdaptor_Surface surface(face);
                    if (surface.GetType() == GeomAbs_Plane) continue;
                    const gp_Dir pull(nx / len, ny / len, nz / len);
                    const gp_Pnt origin(ox, oy, oz);
                    const std::string faceNo = std::to_string(idx[i]);
                    if (surface.GetType() == GeomAbs_Cylinder) {
                        if (!(std::abs(surface.Cylinder().Axis().Direction().Dot(pull)) >= 1.0 - kAxisParallelTolerance)) {
                            failOp(fail, "java/lang/IllegalArgumentException", name + ": draft supports planar faces and cylindrical or conical faces whose axis is parallel to the pull direction (ADR-0112, ADR-0138); face " + faceNo + " is a cylinder with another axis");
                            break;
                        }
                        curved = true;
                        double lo, hi;
                        g5bProjection(face, origin, pull, lo, hi);
                        const double reach = std::max(std::abs(lo), std::abs(hi)) * std::tan(std::abs(angleDeg) * M_PI / 180.0);
                        if (!(reach < surface.Cylinder().Radius() - kMinCylinderRadius)) {
                            failOp(fail, "java/lang/IllegalArgumentException", name + ": draft would shrink cylinder face " + faceNo + " to a radius below 1e-3");
                        }
                    } else if (surface.GetType() == GeomAbs_Cone) {
                        const gp_Cone cone = surface.Cone();
                        if (!(std::abs(cone.Axis().Direction().Dot(pull)) >= 1.0 - kAxisParallelTolerance)) {
                            failOp(fail, "java/lang/IllegalArgumentException", name + ": draft supports planar faces and cylindrical or conical faces whose axis is parallel to the pull direction (ADR-0112, ADR-0138); face " + faceNo + " is a cone with another axis");
                            break;
                        }
                        double s = 1.0, rn = 0.0, tanOriginal = 0.0;
                        if (!g5bConeDraftViolation(face, cone, origin, pull, angleDeg, s, rn, tanOriginal).empty()) {
                            failOp(fail, "java/lang/IllegalArgumentException", name + ": draft would shrink cone face " + faceNo + " to a radius below 1e-3 or across its apex (ADR-0138)");
                            break;
                        }
                        curved = true;
                        anyCone = true;
                        tangents[static_cast<size_t>(idx[i])] = tanOriginal + std::tan(std::abs(angleDeg) * M_PI / 180.0);
                        expectedSemi[static_cast<size_t>(idx[i])] = -s * angleDeg * M_PI / 180.0;
                    } else {
                        failOp(fail, "java/lang/IllegalArgumentException", name + ": draft supports planar faces and cylindrical or conical faces whose axis is parallel to the pull direction (ADR-0112, ADR-0138); face " + faceNo + " is " + draftSurfaceKindName(surface.GetType()));
                        break;
                    }
                }
                if (fail.cls == nullptr && curved) {
                    const std::vector<int> missing = g5bMissingTangentFaces(*shape, allFaces, idx);
                    if (!missing.empty()) {
                        std::string list;
                        for (size_t k = 0; k < missing.size() && k < 16; ++k) list += (k ? ", " : "") + std::to_string(missing[k]);
                        failOp(fail, "java/lang/IllegalArgumentException", name + ": tangential neighbour faces must be drafted too: " + list);
                    } else {
                        const std::string violation = g5bDraftClearance(allFaces, idx, gp_Pnt(ox, oy, oz), gp_Dir(nx / len, ny / len, nz / len), tangents);
                        if (!violation.empty()) failOp(fail, "java/lang/IllegalArgumentException", name + ": " + violation);
                    }
                }
                if (fail.cls == nullptr) {
                    const gp_Dir pull(nx / len, ny / len, nz / len);
                    const gp_Pnt origin(ox, oy, oz);
                    const gp_Pln neutral(origin, pull);
                    const double radians = angleDeg * M_PI / 180.0;
                    GProp_GProps before;
                    BRepGProp::VolumeProperties(*shape, before);
                    const double v0 = before.Mass();
                    // Side of the neutral plane the drafted faces lie on, along the pull direction.
                    Bnd_Box fb;
                    for (jint i : idx) BRepBndLib::AddOptimal(allFaces(static_cast<int>(i + 1)), fb, Standard_False, Standard_False);
                    double lo = 1e300, hi = -1e300, scale = 1.0;
                    if (!fb.IsVoid()) {
                        double x0, y0, z0, x1, y1, z1;
                        fb.Get(x0, y0, z0, x1, y1, z1);
                        scale = std::max({x1 - x0, y1 - y0, z1 - z0, 1.0});
                        for (double cx : {x0, x1}) for (double cy : {y0, y1}) for (double cz : {z0, z1}) {
                            const double pr = pull.X() * (cx - ox) + pull.Y() * (cy - oy) + pull.Z() * (cz - oz);
                            lo = std::min(lo, pr);
                            hi = std::max(hi, pr);
                        }
                    }
                    BRepOffsetAPI_DraftAngle draft(*shape);
                    for (jint i : idx) {
                        draft.Add(TopoDS::Face(allFaces(static_cast<int>(i + 1))), pull, radians, neutral);
                        if (!draft.AddDone()) {
                            int bad = -1;
                            const TopoDS_Shape problem = draft.ProblematicShape();
                            if (!problem.IsNull()) bad = allFaces.FindIndex(problem) - 1;
                            failOp(fail, "java/lang/IllegalStateException", name + ": OCCT cannot draft face " + std::to_string(i) + " (Draft_ErrorStatus " + q2DraftStatusName(draft.Status()) + (bad >= 0 ? ", problematic face " + std::to_string(bad) : std::string()) + "); a face parallel to the neutral plane or an adjacent face that cannot be adapted");
                            break;
                        }
                    }
                    if (fail.cls == nullptr) {
                        draft.Build();
                        if (!draft.IsDone()) {
                            failOp(fail, "java/lang/IllegalStateException", name + ": OCCT could not build the draft (IsDone() is false; the angle is probably too large for the geometry)");
                        } else {
                            const TopoDS_Shape raw = draft.Shape();
                            if (countSolids(raw) != 1 || countShells(raw) != 1) {
                                failOp(fail, "java/lang/IllegalStateException", name + ": OCCT did not return exactly one solid with one shell");
                            } else {
                                result = unwrapSingleSolid(raw);
                                const SolidCheckResult chk = runSolidChecks(result);
                                GProp_GProps after;
                                BRepGProp::VolumeProperties(result, after);
                                const double v1 = after.Mass();
                                Bnd_Box rb;
                                BRepBndLib::AddOptimal(result, rb, Standard_False, Standard_False);
                                bool inBounds = !rb.IsVoid();
                                if (inBounds) {
                                    double bx0, by0, bz0, bx1, by1, bz1;
                                    rb.Get(bx0, by0, bz0, bx1, by1, bz1);
                                    for (double c : {bx0, by0, bz0, bx1, by1, bz1}) inBounds = inBounds && std::isfinite(c) && std::abs(c) <= kMaxAbsCoordinate;
                                }
                                if (!chk.valid || !chk.positiveVolume) {
                                    failOp(fail, "java/lang/IllegalStateException", name + ": the draft failed OCCT's own validity check");
                                } else if (!inBounds) {
                                    failOp(fail, "java/lang/IllegalArgumentException", name + ": result must stay within +/-" + std::to_string(kMaxAbsCoordinate));
                                } else if (!(std::abs(v1 - v0) > 1e-12 * v0)) {
                                    failOp(fail, "java/lang/IllegalStateException", name + ": the draft did not change the body");
                                } else if (curved && !BRepAlgoAPI_Check(result, Standard_True, Standard_True).IsValid()) {
                                    failOp(fail, "java/lang/IllegalStateException", name + ": draft result intersects itself");
                                } else if (curved && !(std::abs(v1 - v0) <= [&] {
                                               // ADR-0112: at most twice (drafted area * largest movement).
                                               double bound = 1e-6;
                                               for (jint i : idx) {
                                                   GProp_GProps area;
                                                   BRepGProp::SurfaceProperties(allFaces(static_cast<int>(i + 1)), area);
                                                   double flo, fhi;
                                                   g5bProjection(allFaces(static_cast<int>(i + 1)), origin, pull, flo, fhi);
                                                   bound += 2.0 * area.Mass() * std::max(std::abs(flo), std::abs(fhi)) * tangents[static_cast<size_t>(i)];
                                               }
                                               return bound;
                                           }())) {
                                    failOp(fail, "java/lang/IllegalStateException", name + ": implausible volume change of the draft");
                                } else {
                                    // Sign: a positive angle narrows the material along the pull direction (ADR-0040, D1).
                                    const double tol = 1e-9 * scale;
                                    int expectShrink = 0;  // 1 shrink, -1 grow, 0 mixed
                                    if (lo >= -tol) expectShrink = angleDeg > 0 ? 1 : -1;
                                    else if (hi <= tol) expectShrink = angleDeg > 0 ? -1 : 1;
                                    if (!anyCone && ((expectShrink == 1 && !(v1 < v0)) || (expectShrink == -1 && !(v1 > v0)))) {
                                        failOp(fail, "java/lang/IllegalStateException", name + ": OCCT drafted the wrong way (volume change contradicts the angle sign)");
                                    }
                                    // ADR-0138: OCCT sets a drafted cone to the absolute angle, so the volume sign says nothing about it;
                                    // check the semi-angle of the image of every drafted cone face instead (spike K1, K4, K8).
                                    for (jint i : idx) {
                                        if (fail.cls != nullptr || std::isnan(expectedSemi[static_cast<size_t>(i)])) continue;
                                        bool ok = false;
                                        try {
                                            const TopoDS_Shape image = draft.ModifiedShape(allFaces(static_cast<int>(i + 1)));
                                            if (!image.IsNull() && image.ShapeType() == TopAbs_FACE) {
                                                BRepAdaptor_Surface after(TopoDS::Face(image));
                                                if (after.GetType() == GeomAbs_Cone) {
                                                    const double dot = after.Cone().Axis().Direction().Dot(pull);
                                                    const double semiPull = after.Cone().SemiAngle() * (dot >= 0 ? 1.0 : -1.0);
                                                    ok = std::abs(dot) >= 1.0 - 1e-7 && std::abs(semiPull - expectedSemi[static_cast<size_t>(i)]) <= 1e-5;
                                                }
                                            }
                                        } catch (const Standard_Failure&) {
                                            ok = false;
                                        }
                                        if (!ok) failOp(fail, "java/lang/IllegalStateException", name + ": OCCT did not draft cone face " + std::to_string(i) + " to the requested angle (ADR-0138)");
                                    }
                                }
                                if (fail.cls == nullptr && outHistory != nullptr) {
                                    // ADR-0109 (spike DG1): Modified/Generated report nothing here, ModifiedShape does.
                                    const bool encoded = encodeOneToOneHistory(
                                        *shape, result,
                                        [&](const TopoDS_Shape& edge, const TopTools_IndexedMapOfShape& out, std::vector<jint>& images) {
                                            addResultEdge(out, draft.ModifiedShape(edge), images);
                                        },
                                        [](const TopoDS_Shape&) { return false; }, history);
                                    if (!encoded) {
                                        failOp(fail, "java/lang/IllegalArgumentException", name + ": edge history exceeds the size limit");
                                    } else {
                                        // ADR-0138 (spike H2-H4): ModifiedShape(face) is one-to-one too. The face section is optional:
                                        // if it does not fit, it is cut off and the edge history stands alone.
                                        const size_t edgeEnd = history.size();
                                        bool faceOk = false;
                                        try {
                                            faceOk = appendOneToOneSection(
                                                TopAbs_FACE, *shape, result,
                                                [&](const TopoDS_Shape& face, const TopTools_IndexedMapOfShape& out, std::vector<jint>& images) {
                                                    addResultFace(out, draft.ModifiedShape(face), images);
                                                },
                                                [](const TopoDS_Shape&) { return false; }, kMaxHistoryInts, history);
                                        } catch (const Standard_Failure&) {
                                            faceOk = false;
                                        }
                                        if (!faceOk) history.resize(edgeEnd);
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (unknownHandle) {
            throwUnknownHandle(env, handle);
            return 0;
        }
        if (fail.cls != nullptr) {
            throwJava(env, fail.cls, fail.msg);
            return 0;
        }
        if (outHistory != nullptr && !publishHistory(env, outHistory, history)) return 0;
        return registerShape(std::move(result));
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", name + ": OCCT error: " + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", name + ": native error: " + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", name + ": unknown native error");
    }
    return 0;
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeDraftShape(
    JNIEnv* env, jobject /*self*/, jlong handle, jintArray faces, jdouble angleDeg, jdouble ox, jdouble oy, jdouble oz,
    jdouble nx, jdouble ny, jdouble nz) {
    return draftShapeImpl(env, handle, faces, angleDeg, ox, oy, oz, nx, ny, nz, "nativeDraftShape", nullptr);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeDraftShapeTracked(
    JNIEnv* env, jobject /*self*/, jlong handle, jintArray faces, jdouble angleDeg, jdouble ox, jdouble oy, jdouble oz,
    jdouble nx, jdouble ny, jdouble nz, jobjectArray outHistory) {
    if (!checkHistoryHolder(env, outHistory, "nativeDraftShapeTracked")) return 0;
    return draftShapeImpl(env, handle, faces, angleDeg, ox, oy, oz, nx, ny, nz, "nativeDraftShapeTracked", outHistory);
}

// thicken (inward == false, ADR-0040) and recess (inward == true, ADR-0112). `distance` is the positive magnitude.
// ------------------------------------------------------------------------------------------
// Welle L9 (ADR-0140): recess of curved faces. Only `inward` offsetFacesImpl calls with at least one non-planar face use
// any of this; a planar-only selection takes the unchanged ADR-0112 path. All helpers run under g_mutex.
// ------------------------------------------------------------------------------------------
enum class RecessKind { Plane, Cylinder, Cone, Sphere, Torus };

struct RecessFaceRule {
    RecessKind kind = RecessKind::Plane;
    bool concave = false;
    double minCurvatureRadius = 0.0;  // smallest principal radius of curvature (only meaningful for a concave face)
};

/** Outward normal (away from the material) of `f` at (u, v): D1 cross product, flipped for a REVERSED face. */
static gp_Dir l9OutwardNormalAt(const TopoDS_Face& f, double u, double v) {
    BRepAdaptor_Surface surface(f);
    gp_Pnt point;
    gp_Vec du, dv;
    surface.D1(u, v, point, du, dv);
    gp_Vec n = du.Crossed(dv);
    if (!(n.Magnitude() > 1e-14)) return gp_Dir(0, 0, 1);
    if (f.Orientation() == TopAbs_REVERSED) n.Reverse();
    return gp_Dir(n);
}

/**
 * Classifies a face for recess (ADR-0140). Returns "" if `depth` suits the face, otherwise the refusal text. Every
 * comparison is written `!(x > y)` so a NaN is a refusal. The apex of a cone and a collapsing convex face never reach OCCT.
 */
static std::string l9ClassifyRecessFace(const TopoDS_Face& f, int index, double depth, RecessFaceRule& out) {
    BRepAdaptor_Surface surface(f);
    const GeomAbs_SurfaceType type = surface.GetType();
    const std::string no = "face " + std::to_string(index);
    if (type == GeomAbs_Plane) {
        out.kind = RecessKind::Plane;
        return std::string();
    }
    const double u = 0.5 * (surface.FirstUParameter() + surface.LastUParameter());
    const double v = 0.5 * (surface.FirstVParameter() + surface.LastVParameter());
    if (!std::isfinite(u) || !std::isfinite(v)) return no + " has an unbounded parameter range, recess cannot classify it (ADR-0140)";
    const gp_Dir normal = l9OutwardNormalAt(f, u, v);
    const gp_Pnt point = surface.Value(u, v);
    auto radial = [&](const gp_Pnt& origin, const gp_Dir& axis) {
        gp_Vec r(origin, point);
        r.Subtract(gp_Vec(axis) * r.Dot(gp_Vec(axis)));
        return r;
    };
    if (type == GeomAbs_Cylinder) {
        const gp_Cylinder cyl = surface.Cylinder();
        const double r = cyl.Radius();
        out.kind = RecessKind::Cylinder;
        out.concave = gp_Vec(normal).Dot(radial(cyl.Location(), cyl.Axis().Direction())) < 0.0;
        out.minCurvatureRadius = r;
        if (!out.concave && !(depth < r - kMinCylinderRadius)) {
            return no + " is a cylinder of radius " + std::to_string(r) + "; a recess of " + std::to_string(depth) + " would collapse it (depth must stay below radius - 1e-3, ADR-0140)";
        }
        return std::string();
    }
    if (type == GeomAbs_Cone) {
        const gp_Cone cone = surface.Cone();
        const double sinSemi = std::sin(cone.SemiAngle());
        const double r0 = cone.RefRadius() + surface.FirstVParameter() * sinSemi;
        const double r1 = cone.RefRadius() + surface.LastVParameter() * sinSemi;
        const double rMin = std::min(r0, r1);
        if (!std::isfinite(rMin) || !(rMin > 1e-6)) return no + " is a cone that reaches its apex; recess refuses it (ADR-0140)";
        const double cosSemi = std::cos(cone.SemiAngle());
        out.kind = RecessKind::Cone;
        out.concave = gp_Vec(normal).Dot(radial(cone.Location(), cone.Axis().Direction())) < 0.0;
        out.minCurvatureRadius = rMin / std::max(1e-12, cosSemi);
        if (!out.concave && !(depth < rMin * cosSemi - 1e-3)) {
            return no + " is a cone with smallest radius " + std::to_string(rMin) + "; a recess of " + std::to_string(depth) + " would collapse it (depth must stay below r_min * cos(semi-angle) - 1e-3, ADR-0140)";
        }
        return std::string();
    }
    if (type == GeomAbs_Sphere) {
        const gp_Sphere sph = surface.Sphere();
        const double r = sph.Radius();
        out.kind = RecessKind::Sphere;
        out.concave = gp_Vec(normal).Dot(gp_Vec(sph.Location(), point)) < 0.0;
        out.minCurvatureRadius = r;
        if (!out.concave && !(depth < r - 1e-3)) {
            return no + " is a sphere of radius " + std::to_string(r) + "; a recess of " + std::to_string(depth) + " would collapse it (depth must stay below radius - 1e-3, ADR-0140)";
        }
        return std::string();
    }
    if (type == GeomAbs_Torus) {
        const gp_Torus tor = surface.Torus();
        const double major = tor.MajorRadius(), minor = tor.MinorRadius();
        if (!(major > minor + 1e-3)) return no + " is a torus whose tube reaches the axis; recess supports ring tori only (ADR-0140)";
        gp_Vec radialVec = radial(tor.Location(), tor.Axis().Direction());
        if (!(radialVec.Magnitude() > 1e-12)) return no + " is a torus that cannot be classified at its evaluation point (ADR-0140)";
        radialVec.Normalize();
        const gp_Pnt tubeCentre = gp_Pnt(tor.Location().XYZ() + radialVec.XYZ() * major);
        out.kind = RecessKind::Torus;
        out.concave = gp_Vec(normal).Dot(gp_Vec(tubeCentre, point)) < 0.0;
        out.minCurvatureRadius = minor;
        if (!out.concave && !(depth < minor - 1e-3)) {
            return no + " is a torus with tube radius " + std::to_string(minor) + "; a recess of " + std::to_string(depth) + " would collapse it (depth must stay below tube radius - 1e-3, ADR-0140)";
        }
        if (out.concave && !(major - (minor + depth) > 1e-3)) {
            return no + " is a concave torus; a recess of " + std::to_string(depth) + " would swallow its axis (depth must stay below R - r - 1e-3, ADR-0140)";
        }
        return std::string();
    }
    return no + " is " + draftSurfaceKindName(type) + "; recess supports planar, cylindrical, conical, spherical and toroidal faces (ADR-0140)";
}

/**
 * The volume below a curved face: a thickening of the single face by -depth (spike RC-slabA: volumes agree with the
 * analytical shell volume for cylinders, bores, cones, spheres and tori). Returns false with `why` if it cannot be built
 * or is not a valid solid of positive volume.
 */
static bool l9CurvedSlab(const TopoDS_Face& f, double depth, TopoDS_Shape& slab) {
    try {
        BRepOffset_MakeOffset th;
        th.Initialize(f, -depth, Precision::Confusion(), BRepOffset_Skin, Standard_True, Standard_False, GeomAbs_Intersection, Standard_True);
        th.MakeThickSolid();
        if (!th.IsDone() || th.Shape().IsNull()) return false;
        TopoDS_Shape s = th.Shape();
        if (countSolids(s) != 1) return false;
        s = unwrapSingleSolid(s);
        if (!BRepCheck_Analyzer(s).IsValid()) return false;
        GProp_GProps p;
        BRepGProp::VolumeProperties(s, p);
        if (!(std::abs(p.Mass()) > 1e-12)) return false;
        slab = s;
        return true;
    } catch (const Standard_Failure&) {
        return false;
    }
}

/** A bare shell returned by the offset of a body with curved features, as a solid (spike RC: volume correct, orientation kept). */
static TopoDS_Shape l9ShellToSolid(const TopoDS_Shape& raw) {
    TopExp_Explorer ex(raw, TopAbs_SHELL);
    BRepBuilderAPI_MakeSolid maker(TopoDS::Shell(ex.Current()));
    TopoDS_Solid solid = maker.Solid();
    GProp_GProps p;
    BRepGProp::VolumeProperties(solid, p);
    if (p.Mass() < 0.0) solid.Reverse();
    return solid;
}

static jlong offsetFacesImpl(
    JNIEnv* env, jlong handle, jintArray faces, jdouble distance, bool inward, const char* fn, jobjectArray outHistory) {
    const std::string name(fn);
    std::vector<jint> idx;
    if (!q2ReadFaces(env, faces, inward ? kMaxRecessFaces : kMaxThickenFaces, name, idx)) return 0;
    const int maxInputFaces = inward ? kMaxRecessInputFaces : kMaxThickenInputFaces;
    if (!std::isfinite(distance) || distance < kMinDimension || distance > kMaxDimension) {
        throwJava(env, "java/lang/IllegalArgumentException", name + (inward ? ": depth" : ": distance") + " must be finite within [" + std::to_string(kMinDimension) + ", " + std::to_string(kMaxDimension) + "], got " + std::to_string(distance));
        return 0;
    }
    {
        std::vector<jint> sorted(idx);
        std::sort(sorted.begin(), sorted.end());
        for (size_t i = 0; i < sorted.size(); ++i) {
            if (sorted[i] < 0 || (i > 0 && sorted[i] == sorted[i - 1])) {
                throwJava(env, "java/lang/IllegalArgumentException", name + ": face indices must be non-negative and unique");
                return 0;
            }
        }
    }
    try {
        OpFailure fail;
        bool unknownHandle = false;
        std::vector<jint> history;
        TopoDS_Shape result;
        {
            std::lock_guard<std::mutex> lock(g_mutex);
            TopoDS_Shape* shape = findShapeLocked(handle);
            if (shape == nullptr) {
                unknownHandle = true;
            } else {
                TopTools_IndexedMapOfShape allFaces;
                TopExp::MapShapes(*shape, TopAbs_FACE, allFaces);
                if (countSolids(*shape) != 1 || countShells(*shape) != 1) {
                    failOp(fail, "java/lang/IllegalArgumentException", name + ": needs exactly one solid with one shell");
                } else if (allFaces.Extent() > maxInputFaces) {
                    failOp(fail, "java/lang/IllegalArgumentException", name + ": shape has " + std::to_string(allFaces.Extent()) + " faces, more than " + std::to_string(maxInputFaces));
                }
                // ADR-0140: recess takes planar, cylindrical, conical, spherical and toroidal faces; thicken stays planar only.
                std::vector<RecessFaceRule> rules;
                bool anyCurved = false;
                bool concaveCurved = false;
                double minConcaveRadius = std::numeric_limits<double>::infinity();
                for (size_t i = 0; i < idx.size() && fail.cls == nullptr; ++i) {
                    if (idx[i] >= allFaces.Extent()) {
                        failOp(fail, "java/lang/IllegalArgumentException", name + ": face index " + std::to_string(idx[i]) + " is out of range 0.." + std::to_string(allFaces.Extent() - 1));
                    } else if (inward) {
                        RecessFaceRule rule;
                        const std::string why = l9ClassifyRecessFace(TopoDS::Face(allFaces(static_cast<int>(idx[i] + 1))), idx[i], distance, rule);
                        if (!why.empty()) {
                            failOp(fail, "java/lang/IllegalArgumentException", name + ": " + why);
                        } else {
                            rules.push_back(rule);
                            if (rule.kind != RecessKind::Plane) anyCurved = true;
                            if (rule.concave) {
                                concaveCurved = true;
                                minConcaveRadius = std::min(minConcaveRadius, rule.minCurvatureRadius);
                            }
                        }
                    } else if (BRepAdaptor_Surface(TopoDS::Face(allFaces(static_cast<int>(idx[i] + 1)))).GetType() != GeomAbs_Plane) {
                        failOp(fail, "java/lang/IllegalArgumentException", name + ": face " + std::to_string(idx[i]) + " must be planar (thicken supports planar faces only, ADR-0040)");
                    }
                }
                if (fail.cls == nullptr && anyCurved) {
                    // ADR-0140: OCCT recesses the whole tangent chain of a curved face; kSTEP never widens the selection.
                    const std::vector<int> missing = g5bMissingTangentFaces(*shape, allFaces, idx);
                    if (!missing.empty()) {
                        std::string list;
                        for (int m : missing) list += (list.empty() ? "" : ", ") + std::to_string(m);
                        failOp(fail, "java/lang/IllegalArgumentException", name + ": recess of a curved face needs its whole tangent chain; missing faces " + list + " (ADR-0140)");
                    }
                }
                // Recess only: the volume below each selected face, and the check that nothing else lies in it.
                std::vector<TopoDS_Shape> slabs;
                bool m8 = false;
                std::vector<M8FacePlan> m8Plans;
                if (fail.cls == nullptr && inward) {
                    Bnd_Box all;
                    BRepBndLib::AddOptimal(*shape, all, Standard_False, Standard_False);
                    double x0, y0, z0, x1, y1, z1;
                    all.Get(x0, y0, z0, x1, y1, z1);
                    const double margin = std::max(1e-3, 1e-3 * std::sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0) + (z1 - z0) * (z1 - z0)));
                    for (size_t k = 0; k < idx.size(); ++k) {
                        const jint i = idx[k];
                        const TopoDS_Face face = TopoDS::Face(allFaces(static_cast<int>(i + 1)));
                        if (rules[k].kind != RecessKind::Plane) {
                            TopoDS_Shape curvedSlab;
                            if (!l9CurvedSlab(face, distance, curvedSlab)) {
                                failOp(fail, "java/lang/IllegalStateException", name + ": cannot build the recess volume below face " + std::to_string(i));
                                break;
                            }
                            slabs.push_back(curvedSlab);
                            continue;
                        }
                        BRepAdaptor_Surface surface(face);
                        const gp_Dir normal = g5bOutwardNormal(face, surface);
                        double lo, hi;
                        g5bProjection(*shape, surface.Plane().Location(), normal, lo, hi);
                        if (!(distance < -lo - margin)) {
                            failOp(fail, "java/lang/IllegalArgumentException", name + ": recess depth reaches through the body (face " + std::to_string(i) + ")");
                            break;
                        }
                        slabs.push_back(BRepPrimAPI_MakePrism(face, gp_Vec(normal) * -distance).Shape());
                    }
                    if (fail.cls == nullptr) {
                        const std::string violation = g5bRecessReach(allFaces, idx, slabs);
                        if (!violation.empty()) {
                            // ADR-0148: a violation explained entirely by blind pockets the depth consumes is done by a cut.
                            std::string m8Refusal;
                            const int verdict = anyCurved ? 0 : m8Evaluate(*shape, allFaces, idx, slabs, distance, margin, m8Plans, m8Refusal);
                            if (verdict == 2) {
                                m8 = true;
                            } else if (verdict == 1) {
                                failOp(fail, "java/lang/IllegalArgumentException", name + ": " + m8Refusal);
                            } else {
                                failOp(fail, "java/lang/IllegalArgumentException", name + ": " + violation);
                            }
                        }
                    }
                    if (fail.cls == nullptr && anyCurved) {
                        // ADR-0140: the volumes below two selected faces that share no vertex must not touch each other.
                        for (size_t a = 0; a < idx.size() && fail.cls == nullptr; ++a) {
                            for (size_t b = a + 1; b < idx.size(); ++b) {
                                if (g5bBoxesApart(slabs[a], slabs[b], 1e-6) || g5bShareVertex(allFaces(static_cast<int>(idx[a] + 1)), allFaces(static_cast<int>(idx[b] + 1)))) continue;
                                BRepExtrema_DistShapeShape between(slabs[a], slabs[b]);
                                if (!between.IsDone() || !(between.Value() > 1e-6)) {
                                    failOp(fail, "java/lang/IllegalArgumentException", name + ": recess volumes of faces " + std::to_string(idx[a]) + " and " + std::to_string(idx[b]) + " overlap");
                                    break;
                                }
                            }
                        }
                    }
                }
                if (fail.cls == nullptr && m8) {
                    m8RecessByCut(name, *shape, allFaces, idx, m8Plans, distance, outHistory != nullptr, fail, result, history);
                } else if (fail.cls == nullptr) {
                    GProp_GProps before, total;
                    BRepGProp::VolumeProperties(*shape, before);
                    BRepGProp::SurfaceProperties(*shape, total);
                    const double v0 = before.Mass();
                    BRepOffset_MakeOffset offset;
                    offset.Initialize(
                        *shape, 0.0, Precision::Confusion(), BRepOffset_Skin, Standard_True, Standard_False,
                        GeomAbs_Intersection, Standard_False);
                    for (jint i : idx) offset.SetOffsetOnFace(TopoDS::Face(allFaces(static_cast<int>(i + 1))), inward ? -distance : distance);
                    offset.MakeOffsetShape();
                    if (!offset.IsDone()) {
                        failOp(fail, "java/lang/IllegalStateException", name + ": OCCT could not offset the faces (IsDone() is false)");
                    } else {
                        TopoDS_Shape raw = offset.Shape();
                        if (anyCurved && raw.IsNull()) {
                            // spike RC: OCCT reports IsDone() with a null shape when the offset reaches a boundary or merges features.
                            failOp(fail, "java/lang/IllegalArgumentException", name + ": recess depth reaches through the body or merges neighbouring features (ADR-0140)");
                        } else if (anyCurved && countSolids(raw) == 0 && countShells(raw) == 1) {
                            raw = l9ShellToSolid(raw);
                        }
                        if (fail.cls != nullptr) {
                            // refused above
                        } else if (countSolids(raw) != 1 || countShells(raw) != 1) {
                            failOp(fail, "java/lang/IllegalStateException", name + ": OCCT did not return exactly one solid with one shell");
                        } else {
                            result = unwrapSingleSolid(raw);
                            const SolidCheckResult chk = runSolidChecks(result);
                            GProp_GProps after;
                            BRepGProp::VolumeProperties(result, after);
                            const double grown = after.Mass() - v0;
                            Bnd_Box rb;
                            BRepBndLib::AddOptimal(result, rb, Standard_False, Standard_False);
                            bool inBounds = !rb.IsVoid();
                            if (inBounds) {
                                double x0, y0, z0, x1, y1, z1;
                                rb.Get(x0, y0, z0, x1, y1, z1);
                                for (double c : {x0, y0, z0, x1, y1, z1}) inBounds = inBounds && std::isfinite(c) && std::abs(c) <= kMaxAbsCoordinate;
                            }
                            if (!chk.valid || !chk.positiveVolume) {
                                failOp(fail, "java/lang/IllegalStateException", name + ": the result failed OCCT's own validity check");
                            } else if (!inBounds) {
                                failOp(fail, "java/lang/IllegalArgumentException", name + ": result must stay within +/-" + std::to_string(kMaxAbsCoordinate));
                            } else if (!inward && (!(grown > 1e-12 * v0) || grown > total.Mass() * distance * (1.0 + 1e-3) + 1e-6)) {
                                failOp(fail, "java/lang/IllegalStateException", name + ": implausible volume change " + std::to_string(grown) + " (outward offset expected, at most area * distance)");
                            } else if (inward) {
                                // ADR-0112: recess only removes material, keeps the topology and clears the whole slab.
                                const double removed = -grown;
                                const double tolerance = (anyCurved ? 1e-7 : 1e-9) * v0 + 1e-9;
                                // ADR-0140: a concave face grows its area as it moves into the material, up to (1 + d / rho)^2.
                                const double growth = concaveCurved ? std::pow(1.0 + distance / std::max(1e-9, minConcaveRadius), 2.0) : 1.0;
                                bool sameTopology = true;
                                for (TopAbs_ShapeEnum kind : {TopAbs_FACE, TopAbs_EDGE, TopAbs_VERTEX}) {
                                    TopTools_IndexedMapOfShape in, out;
                                    TopExp::MapShapes(*shape, kind, in);
                                    TopExp::MapShapes(result, kind, out);
                                    sameTopology = sameTopology && in.Extent() == out.Extent();
                                }
                                if (!(after.Mass() > 0.0) || !(removed > 1e-12 * v0) || removed > total.Mass() * distance * growth * (1.0 + 1e-3) + 1e-6) {
                                    failOp(fail, "java/lang/IllegalStateException", name + ": implausible volume change " + std::to_string(grown) + " (inward offset expected, at most area * depth)");
                                } else if (!sameTopology) {
                                    failOp(fail, "java/lang/IllegalStateException", name + ": the recess would change the topology of the body (a face, edge or vertex appears or vanishes)");
                                } else if (!BRepAlgoAPI_Check(result, Standard_True, Standard_True).IsValid()) {
                                    failOp(fail, "java/lang/IllegalStateException", name + ": recess result intersects itself");
                                } else {
                                    BRepAlgoAPI_Cut added(result, *shape);
                                    GProp_GProps addedProps;
                                    if (added.IsDone()) BRepGProp::VolumeProperties(added.Shape(), addedProps);
                                    if (!added.IsDone() || !(std::abs(addedProps.Mass()) <= tolerance)) {
                                        failOp(fail, "java/lang/IllegalStateException", name + ": the recess would add material");
                                    } else {
                                        TopTools_ListOfShape arguments, tools;
                                        arguments.Append(result);
                                        for (const TopoDS_Shape& slab : slabs) tools.Append(slab);
                                        BRepAlgoAPI_Common left;
                                        left.SetArguments(arguments);
                                        left.SetTools(tools);
                                        left.Build();
                                        GProp_GProps leftProps;
                                        if (left.IsDone()) BRepGProp::VolumeProperties(left.Shape(), leftProps);
                                        if (!left.IsDone() || !(std::abs(leftProps.Mass()) <= tolerance)) {
                                            failOp(fail, "java/lang/IllegalStateException", name + ": material remains within the depth below a recessed face");
                                        }
                                    }
                                }
                            }
                            if (fail.cls == nullptr && outHistory != nullptr) {
                                // ADR-0109 (spike TG1): the offset reports edge images through Generated().
                                const bool encoded = encodeOneToOneHistory(
                                    *shape, result,
                                    [&](const TopoDS_Shape& edge, const TopTools_IndexedMapOfShape& out, std::vector<jint>& images) {
                                        addResultEdge(out, edge, images);
                                        // Each list is consumed before the next query: the maker may reuse it.
                                        for (TopTools_ListOfShape::Iterator it(offset.Modified(edge)); it.More(); it.Next()) addResultEdge(out, it.Value(), images);
                                        for (TopTools_ListOfShape::Iterator it(offset.Generated(edge)); it.More(); it.Next()) addResultEdge(out, it.Value(), images);
                                    },
                                    [&](const TopoDS_Shape& edge) { return static_cast<bool>(offset.IsDeleted(edge)); }, history);
                                if (!encoded) {
                                    failOp(fail, "java/lang/IllegalArgumentException", name + ": edge history exceeds the size limit");
                                } else {
                                    // ADR-0139: the face section, one fate per input face (identity, Modified, Generated, as for the
                                    // edges). A face without a unique image is LOST, two faces claiming one image are both LOST.
                                    // Optional: if it does not fit or a query fails, it is cut off and the edge history stands alone.
                                    const size_t edgeEnd = history.size();
                                    bool faceOk = false;
                                    try {
                                        faceOk = appendOneToOneSection(
                                            TopAbs_FACE, *shape, result,
                                            [&](const TopoDS_Shape& face, const TopTools_IndexedMapOfShape& out, std::vector<jint>& images) {
                                                addResultFace(out, face, images);
                                                for (TopTools_ListOfShape::Iterator it(offset.Modified(face)); it.More(); it.Next()) addResultFace(out, it.Value(), images);
                                                for (TopTools_ListOfShape::Iterator it(offset.Generated(face)); it.More(); it.Next()) addResultFace(out, it.Value(), images);
                                            },
                                            [&](const TopoDS_Shape& face) { return static_cast<bool>(offset.IsDeleted(face)); }, kMaxHistoryInts, history);
                                    } catch (const Standard_Failure&) {
                                        faceOk = false;
                                    }
                                    if (!faceOk) history.resize(edgeEnd);
                                }
                            }
                        }
                    }
                }
            }
        }
        if (unknownHandle) {
            throwUnknownHandle(env, handle);
            return 0;
        }
        if (fail.cls != nullptr) {
            throwJava(env, fail.cls, fail.msg);
            return 0;
        }
        if (outHistory != nullptr && !publishHistory(env, outHistory, history)) return 0;
        return registerShape(std::move(result));
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", name + ": OCCT error: " + e.GetMessageString());
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", name + ": native error: " + e.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", name + ": unknown native error");
    }
    return 0;
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeThickenShape(
    JNIEnv* env, jobject /*self*/, jlong handle, jintArray faces, jdouble distance) {
    return offsetFacesImpl(env, handle, faces, distance, false, "nativeThickenShape", nullptr);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeThickenShapeTracked(
    JNIEnv* env, jobject /*self*/, jlong handle, jintArray faces, jdouble distance, jobjectArray outHistory) {
    if (!checkHistoryHolder(env, outHistory, "nativeThickenShapeTracked")) return 0;
    return offsetFacesImpl(env, handle, faces, distance, false, "nativeThickenShapeTracked", outHistory);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeRecessShape(
    JNIEnv* env, jobject /*self*/, jlong handle, jintArray faces, jdouble depth) {
    return offsetFacesImpl(env, handle, faces, depth, true, "nativeRecessShape", nullptr);
}

JNIEXPORT jlong JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeRecessShapeTracked(
    JNIEnv* env, jobject /*self*/, jlong handle, jintArray faces, jdouble depth, jobjectArray outHistory) {
    if (!checkHistoryHolder(env, outHistory, "nativeRecessShapeTracked")) return 0;
    return offsetFacesImpl(env, handle, faces, depth, true, "nativeRecessShapeTracked", outHistory);
}

// ---- ADR-0216: relation of two bodies (interference and clearance check) ----
// Result codes of nativeBodyRelation, mirrored by dev.kstep.geometry.decodeBodyRelation.
constexpr int kRelationSeparate = 0;
constexpr int kRelationContact = 1;
constexpr int kRelationOverlap = 2;
constexpr int kRelationUndetermined = 3;

constexpr int kReasonNone = 0;
constexpr int kReasonIntersectionFailed = 1;
constexpr int kReasonDistanceFailed = 2;
constexpr int kReasonContradiction = 3;
constexpr int kReasonTooManyFaces = 4;
constexpr int kReasonTooManySolids = 5;
constexpr int kReasonNoSolid = 6;
constexpr int kReasonLooseGeometry = 7;
constexpr int kReasonGeometryError = 8;

constexpr int kRelationSampleGrid = 5;  // 5 x 5 x 5 sample points in the common part of both boxes

struct BodyRelationResult {
    int state = kRelationUndetermined;
    double volume = std::numeric_limits<double>::quiet_NaN();
    double distance = std::numeric_limits<double>::quiet_NaN();
    int reason = kReasonGeometryError;
};

static BodyRelationResult undeterminedRelation(int reason) {
    BodyRelationResult r;
    r.reason = reason;
    return r;
}

// Solids of one side with their volume; returns a reason code when the side cannot be judged.
static int relationSide(const TopoDS_Shape& s, jint maxFaces, std::vector<TopoDS_Shape>& solids) {
    TopTools_IndexedMapOfShape faces;
    TopExp::MapShapes(s, TopAbs_FACE, faces);
    if (faces.Extent() > maxFaces) return kReasonTooManyFaces;
    for (TopExp_Explorer ex(s, TopAbs_SOLID); ex.More(); ex.Next()) solids.push_back(ex.Current());
    if (solids.empty()) return kReasonNoSolid;
    if (TopExp_Explorer(s, TopAbs_FACE, TopAbs_SOLID).More() || TopExp_Explorer(s, TopAbs_EDGE, TopAbs_FACE).More()) {
        return kReasonLooseGeometry;
    }
    return kReasonNone;
}

static bool solidVolume(const TopoDS_Shape& solid, double& volume) {
    GProp_GProps props;
    BRepGProp::VolumeProperties(solid, props);
    volume = props.Mass();
    return std::isfinite(volume) && volume > 0.0;
}

// Lower bound of the distance of what two boxes contain; Get() includes the tolerance gap.
static double outerBoxGap(const Bnd_Box& a, const Bnd_Box& b) {
    double ax0, ay0, az0, ax1, ay1, az1, bx0, by0, bz0, bx1, by1, bz1;
    a.Get(ax0, ay0, az0, ax1, ay1, az1);
    b.Get(bx0, by0, bz0, bx1, by1, bz1);
    const double x = std::max({0.0, ax0 - bx1, bx0 - ax1});
    const double y = std::max({0.0, ay0 - by1, by0 - ay1});
    const double z = std::max({0.0, az0 - bz1, bz0 - az1});
    return std::sqrt(x * x + y * y + z * z);
}

// The relation of one pair of solids. MUST run while g_mutex is held; may throw Standard_Failure.
static BodyRelationResult relateSolids(
    const TopoDS_Shape& a, const TopoDS_Shape& b, const Bnd_Box& boxA, const Bnd_Box& boxB, double volumeA,
    double volumeB, double tol, double skipBeyond, bool& skipped) {
    skipped = false;
    double volume = 0.0;
    double area = 0.0;
    const bool boxesMeet = !boxA.IsOut(boxB);
    if (boxesMeet) {
        TopTools_ListOfShape arguments, tools;
        arguments.Append(a);
        tools.Append(b);
        BRepAlgoAPI_Common common;
        common.SetArguments(arguments);
        common.SetTools(tools);
        common.SetRunParallel(Standard_False);
        common.SetNonDestructive(Standard_True);  // the operands must not change: the order of pairs must not matter
        common.Build();
        if (!common.IsDone() || common.HasErrors()) return undeterminedRelation(kReasonIntersectionFailed);
        bool thick = false;
        for (TopExp_Explorer ex(common.Shape(), TopAbs_SOLID); ex.More(); ex.Next()) {
            GProp_GProps vp, sp;
            BRepGProp::VolumeProperties(ex.Current(), vp);
            BRepGProp::SurfaceProperties(ex.Current(), sp);
            const double v = vp.Mass();
            const double s = sp.Mass();
            if (!std::isfinite(v) || !std::isfinite(s) || v < 0.0 || (v > 0.0 && !(s > 0.0))) {
                return undeterminedRelation(kReasonIntersectionFailed);
            }
            volume += v;
            area += s;
            // Per result body, so that large thin slivers cannot dilute a thick part.
            if (v > 0.0 && 2.0 * v / s > tol) thick = true;
        }
        if (volume > std::min(volumeA, volumeB) * (1.0 + 1e-6)) return undeterminedRelation(kReasonContradiction);
        if (thick || (volume > 0.0 && 2.0 * volume / area > tol)) {
            if (!BRepCheck_Analyzer(common.Shape()).IsValid()) return undeterminedRelation(kReasonIntersectionFailed);
            BodyRelationResult r;
            r.state = kRelationOverlap;
            r.volume = volume;
            r.reason = kReasonNone;
            return r;
        }
    }
    if (!boxesMeet && skipBeyond < std::numeric_limits<double>::infinity()) {
        const double gap = outerBoxGap(boxA, boxB);
        if (gap > skipBeyond) {
            skipped = true;
            return BodyRelationResult{};
        }
    }
    BRepExtrema_DistShapeShape dist(a, b);
    if (!dist.IsDone()) return undeterminedRelation(kReasonDistanceFailed);
    const double d = dist.Value();
    if (!std::isfinite(d) || d < 0.0) return undeterminedRelation(kReasonDistanceFailed);
    BodyRelationResult r;
    r.distance = d;
    r.reason = kReasonNone;
    if (d > tol) {
        if (volume > 0.0) return undeterminedRelation(kReasonContradiction);
        r.state = kRelationSeparate;
        return r;
    }
    if (volume == 0.0) {
        // A distance of 0 does not tell touching from penetrating: an empty intersection must be confirmed.
        if (dist.InnerSolution()) return undeterminedRelation(kReasonContradiction);
        if (boxesMeet) {
            double ax0, ay0, az0, ax1, ay1, az1, bx0, by0, bz0, bx1, by1, bz1;
            boxA.Get(ax0, ay0, az0, ax1, ay1, az1);
            boxB.Get(bx0, by0, bz0, bx1, by1, bz1);
            const double lo[3] = {std::max(ax0, bx0), std::max(ay0, by0), std::max(az0, bz0)};
            const double hi[3] = {std::min(ax1, bx1), std::min(ay1, by1), std::min(az1, bz1)};
            const int n = kRelationSampleGrid;
            for (int i = 0; i < n; ++i) {
                for (int j = 0; j < n; ++j) {
                    for (int k = 0; k < n; ++k) {
                        const gp_Pnt p(
                            lo[0] + (hi[0] - lo[0]) * (i + 0.5) / n, lo[1] + (hi[1] - lo[1]) * (j + 0.5) / n,
                            lo[2] + (hi[2] - lo[2]) * (k + 0.5) / n);
                        if (classifyPointInShape(a, p) == TopAbs_IN && classifyPointInShape(b, p) == TopAbs_IN) {
                            return undeterminedRelation(kReasonContradiction);
                        }
                    }
                }
            }
        }
    }
    r.state = kRelationContact;
    return r;
}

// MUST run while g_mutex is held; may throw Standard_Failure.
static BodyRelationResult relateShapes(
    const TopoDS_Shape& left, const TopoDS_Shape& right, jint maxFaces, jint maxSolidPairs, double tol) {
    std::vector<TopoDS_Shape> as, bs;
    int reason = relationSide(left, maxFaces, as);
    if (reason == kReasonNone) reason = relationSide(right, maxFaces, bs);
    if (reason != kReasonNone) return undeterminedRelation(reason);
    if (static_cast<long long>(as.size()) * static_cast<long long>(bs.size()) > maxSolidPairs) {
        return undeterminedRelation(kReasonTooManySolids);
    }
    std::vector<Bnd_Box> boxA(as.size()), boxB(bs.size());
    std::vector<double> volumeA(as.size()), volumeB(bs.size());
    for (size_t i = 0; i < as.size(); ++i) {
        BRepBndLib::Add(as[i], boxA[i], Standard_False);
        if (boxA[i].IsVoid() || boxA[i].IsOpen() || !solidVolume(as[i], volumeA[i])) {
            return undeterminedRelation(kReasonGeometryError);
        }
    }
    for (size_t j = 0; j < bs.size(); ++j) {
        BRepBndLib::Add(bs[j], boxB[j], Standard_False);
        if (boxB[j].IsVoid() || boxB[j].IsOpen() || !solidVolume(bs[j], volumeB[j])) {
            return undeterminedRelation(kReasonGeometryError);
        }
    }
    bool overlap = false;
    bool volumeComplete = true;
    double volume = 0.0;
    int firstReason = kReasonNone;
    double best = std::numeric_limits<double>::infinity();
    for (size_t i = 0; i < as.size(); ++i) {
        for (size_t j = 0; j < bs.size(); ++j) {
            bool skipped = false;
            BodyRelationResult r;
            try {
                r = relateSolids(as[i], bs[j], boxA[i], boxB[j], volumeA[i], volumeB[j], tol, best, skipped);
            } catch (const Standard_Failure&) {
                r = undeterminedRelation(kReasonGeometryError);
            }
            if (skipped) continue;
            if (r.state == kRelationOverlap) {
                overlap = true;
                volume += r.volume;
            } else if (r.state == kRelationUndetermined) {
                volumeComplete = false;
                if (firstReason == kReasonNone) firstReason = r.reason;
            } else {
                best = std::min(best, r.distance);
            }
        }
    }
    BodyRelationResult result;
    result.reason = kReasonNone;
    if (overlap) {
        result.state = kRelationOverlap;
        if (volumeComplete) result.volume = volume;
    } else if (firstReason != kReasonNone) {
        return undeterminedRelation(firstReason);
    } else if (std::isfinite(best)) {
        result.state = best <= tol ? kRelationContact : kRelationSeparate;
        result.distance = best;
    } else {
        return undeterminedRelation(kReasonDistanceFailed);
    }
    return result;
}

JNIEXPORT jdoubleArray JNICALL
Java_dev_kstep_geometry_occt_OcctBridge_nativeBodyRelation(
    JNIEnv* env, jobject /*self*/, jlong left, jlong right, jint maxFaces, jint maxSolidPairs, jdouble contactTol) {
    bool foundLeft = false;
    bool foundRight = false;
    BodyRelationResult relation;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        TopoDS_Shape* a = findShapeLocked(left);
        TopoDS_Shape* b = findShapeLocked(right);
        foundLeft = a != nullptr;
        foundRight = b != nullptr;
        if (foundLeft && foundRight) relation = relateShapes(*a, *b, maxFaces, maxSolidPairs, contactTol);
    } catch (const Standard_Failure& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("OCCT error relating two bodies: ") + e.GetMessageString());
        return nullptr;
    } catch (const std::exception& e) {
        throwJava(env, "java/lang/IllegalStateException", std::string("Native error relating two bodies: ") + e.what());
        return nullptr;
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", "Unknown native error relating two bodies");
        return nullptr;
    }
    if (!foundLeft || !foundRight) {
        throwUnknownHandle(env, foundLeft ? right : left);
        return nullptr;
    }
    const jdouble values[4] = {
        static_cast<jdouble>(relation.state), relation.volume, relation.distance, static_cast<jdouble>(relation.reason)};
    jdoubleArray result = env->NewDoubleArray(4);
    if (result == nullptr) return nullptr;
    env->SetDoubleArrayRegion(result, 0, 4, values);
    return result;
}

}  // extern "C"
