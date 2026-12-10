// Spike for ADR-0138 (draft of conical faces, face history through draft, Welle L7). Measures on the installed OCCT what
// BRepOffsetAPI_DraftAngle does with cones (convex/concave, tilted, apex, angle that flattens the cone), spheres, tori,
// B-spline faces, tilted cylinders, and whether ModifiedShape(face) is one-to-one. Standalone, one process per case:
// `--case list`, `--case <id>`, `--all`. Build and run via scripts/interop/verify-draft-curved.sh --spike.
#include <BRepAdaptor_Surface.hxx>
#include <BRepAlgoAPI_Check.hxx>
#include <BRepAlgoAPI_Cut.hxx>
#include <BRepAlgoAPI_Fuse.hxx>
#include <BRepBuilderAPI_NurbsConvert.hxx>
#include <BRepBuilderAPI_Transform.hxx>
#include <BRepCheck_Analyzer.hxx>
#include <BRepGProp.hxx>
#include <BRepOffsetAPI_DraftAngle.hxx>
#include <BRepPrimAPI_MakeBox.hxx>
#include <BRepPrimAPI_MakeCone.hxx>
#include <BRepPrimAPI_MakeCylinder.hxx>
#include <BRepPrimAPI_MakeSphere.hxx>
#include <BRepPrimAPI_MakeTorus.hxx>
#include <GProp_GProps.hxx>
#include <Standard_Failure.hxx>
#include <Standard_Version.hxx>
#include <TopExp.hxx>
#include <TopTools_IndexedMapOfShape.hxx>
#include <TopTools_ListIteratorOfListOfShape.hxx>
#include <TopoDS.hxx>
#include <TopoDS_Face.hxx>
#include <gp_Ax2.hxx>
#include <gp_Cone.hxx>
#include <gp_Pln.hxx>
#include <gp_Trsf.hxx>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <functional>
#include <map>
#include <string>
#include <vector>

namespace {
const char* typeName(GeomAbs_SurfaceType t) {
    switch (t) {
        case GeomAbs_Plane: return "plane"; case GeomAbs_Cylinder: return "cylinder"; case GeomAbs_Cone: return "cone";
        case GeomAbs_Sphere: return "sphere"; case GeomAbs_Torus: return "torus"; case GeomAbs_BSplineSurface: return "bspline";
        case GeomAbs_SurfaceOfRevolution: return "revolution"; default: return "other";
    }
}
double exactVolume(const TopoDS_Shape& s) {
    GProp_GProps p;
    BRepGProp::VolumeProperties(s, p, 1e-8, Standard_False);
    return p.Mass();
}
int count(const TopoDS_Shape& s, TopAbs_ShapeEnum t) {
    TopTools_IndexedMapOfShape m;
    TopExp::MapShapes(s, t, m);
    return m.Extent();
}
struct Pick { GeomAbs_SurfaceType type; };

// Drafts every face whose surface type is `type` (all of them), pull +Z (or `pull`), neutral plane z = z0.
struct Result { bool ok = false; TopoDS_Shape shape; std::string note; };
Result draft(const TopoDS_Shape& body, GeomAbs_SurfaceType type, double deg, double z0, gp_Dir pull = gp_Dir(0, 0, 1),
             const std::vector<GeomAbs_SurfaceType>& extra = {}) {
    Result r;
    BRepOffsetAPI_DraftAngle d(body);
    TopTools_IndexedMapOfShape faces;
    TopExp::MapShapes(body, TopAbs_FACE, faces);
    const gp_Pln neutral(gp_Pnt(0, 0, z0), pull);
    int added = 0;
    for (int i = 1; i <= faces.Extent(); ++i) {
        const GeomAbs_SurfaceType t = BRepAdaptor_Surface(TopoDS::Face(faces(i))).GetType();
        bool want = t == type;
        for (auto e : extra) want = want || t == e;
        if (!want) continue;
        d.Add(TopoDS::Face(faces(i)), pull, deg * M_PI / 180.0, neutral);
        ++added;
        if (!d.AddDone()) { r.note = std::string("AddDone=false face ") + std::to_string(i - 1) + " status=" + std::to_string((int)d.Status()); return r; }
    }
    if (added == 0) { r.note = "no face of the type"; return r; }
    d.Build();
    if (!d.IsDone()) { r.note = "IsDone=false"; return r; }
    r.ok = true; r.shape = d.Shape();
    return r;
}
void report(const char* id, const TopoDS_Shape& body, const Result& r, double analytic = -1) {
    std::printf("%s: ", id);
    if (!r.ok) { std::printf("REFUSED (%s)\n", r.note.c_str()); return; }
    const double v0 = exactVolume(body), v1 = exactVolume(r.shape);
    const bool valid = BRepCheck_Analyzer(r.shape).IsValid();
    const bool chk = BRepAlgoAPI_Check(r.shape, Standard_True, Standard_True).IsValid();
    std::printf("solids=%d faces=%d edges=%d valid=%d check=%d V0=%.6f V1=%.6f", count(r.shape, TopAbs_SOLID), count(r.shape, TopAbs_FACE),
                count(r.shape, TopAbs_EDGE), valid, chk, v0, v1);
    if (analytic > 0) std::printf(" Vanalytic=%.6f rel=%.2e", analytic, std::abs(v1 - analytic) / analytic);
    TopTools_IndexedMapOfShape faces;
    TopExp::MapShapes(r.shape, TopAbs_FACE, faces);
    std::printf(" types=");
    for (int i = 1; i <= faces.Extent(); ++i) {
        BRepAdaptor_Surface s(TopoDS::Face(faces(i)));
        std::printf("%s", typeName(s.GetType()));
        if (s.GetType() == GeomAbs_Cone) std::printf("(semi=%.4f,ref=%.4f)", s.Cone().SemiAngle() * 180 / M_PI, s.Cone().RefRadius());
        std::printf(i < faces.Extent() ? "," : "");
    }
    std::printf("\n");
}
double frustum(double r1, double r2, double h) { return M_PI * h / 3.0 * (r1 * r1 + r1 * r2 + r2 * r2); }

// Face history: ModifiedShape per input face, one-to-one?
void history(const char* id, const TopoDS_Shape& body, GeomAbs_SurfaceType type, double deg, std::vector<GeomAbs_SurfaceType> extra = {}) {
    BRepOffsetAPI_DraftAngle d(body);
    TopTools_IndexedMapOfShape faces;
    TopExp::MapShapes(body, TopAbs_FACE, faces);
    const gp_Pln neutral(gp_Pnt(0, 0, 0), gp_Dir(0, 0, 1));
    for (int i = 1; i <= faces.Extent(); ++i) {
        const GeomAbs_SurfaceType t = BRepAdaptor_Surface(TopoDS::Face(faces(i))).GetType();
        bool want = t == type;
        for (auto e : extra) want = want || t == e;
        if (want) d.Add(TopoDS::Face(faces(i)), gp_Dir(0, 0, 1), deg * M_PI / 180.0, neutral);
    }
    d.Build();
    std::printf("%s: ", id);
    if (!d.IsDone()) { std::printf("REFUSED\n"); return; }
    TopTools_IndexedMapOfShape out;
    TopExp::MapShapes(d.Shape(), TopAbs_FACE, out);
    std::map<int, int> claimed;
    int multi = 0, none = 0, ident = 0, wrongType = 0;
    for (int i = 1; i <= faces.Extent(); ++i) {
        const TopoDS_Shape m = d.ModifiedShape(faces(i));
        const int idx = m.IsNull() ? 0 : out.FindIndex(m);
        if (m.IsNull() || idx == 0) { ++none; continue; }
        if (m.ShapeType() != TopAbs_FACE) ++wrongType;
        if (++claimed[idx] > 1) ++multi;
        if (m.IsSame(faces(i))) ++ident;
    }
    TopTools_ListIteratorOfListOfShape it(d.Modified(faces(1)));
    std::printf("inFaces=%d outFaces=%d lost/unfound=%d doubleClaimed=%d sameAsInput=%d notFace=%d Modified(face0).size=%d\n", faces.Extent(),
                out.Extent(), none, multi, ident, wrongType, d.Modified(faces(1)).Extent());
}

using Case = std::function<void()>;
std::map<std::string, Case> cases() {
    std::map<std::string, Case> c;
    for (double a : {2.0, 5.0, 10.0, 20.0}) {
        for (double sgn : {1.0, -1.0}) {
            const double th = sgn * a;
            std::string id = std::string("K1_") + (sgn > 0 ? "p" : "m") + std::to_string((int)a);
            c[id] = [=] {
                TopoDS_Shape b = BRepPrimAPI_MakeCone(10, 5, 20).Shape();
                const Result r = draft(b, GeomAbs_Cone, th, 0);
                const double t = std::tan(th * M_PI / 180.0);
                // OCCT sets the drafted face to the absolute angle: r(z) = 10 - z tan(theta), r(0) is kept
                report(id.c_str(), b, r, frustum(10, 10 - 20 * t, 20));
            };
        }
    }
        c["K2_p5_mid_calc"] = [] {
        TopoDS_Shape b = BRepPrimAPI_MakeCone(10, 5, 20).Shape();
        const double t = std::tan(5 * M_PI / 180.0);
        // neutral z=10: r(10)=7.5 fixed, r(z)=7.5-(z-10)(0.25+t)
        report("K2_p5_mid_calc", b, draft(b, GeomAbs_Cone, 5, 10), frustum(7.5 + 10 * t, 7.5 - 10 * t, 20));
    };
    c["K3_inverse_p5"] = [] {
        TopoDS_Shape b = BRepPrimAPI_MakeCone(5, 10, 20).Shape();
        const double t = std::tan(5 * M_PI / 180.0);
        report("K3_inverse_p5", b, draft(b, GeomAbs_Cone, 5, 0), frustum(5, 5 - 20 * t, 20));
    };
    c["K3_inverse_m5"] = [] {
        TopoDS_Shape b = BRepPrimAPI_MakeCone(5, 10, 20).Shape();
        const double t = std::tan(-5 * M_PI / 180.0);
        report("K3_inverse_m5", b, draft(b, GeomAbs_Cone, -5, 0), frustum(5, 5 - 20 * t, 20));
    };
    // concave: box 40x40x20 centred on the axis minus a cone hole (countersink-like), neutral plane z=0 (hole bottom side)
    for (double th : {5.0, -5.0}) {
        std::string id = std::string("K4_countersink_") + (th > 0 ? "p5" : "m5");
        c[id] = [=] {
            TopoDS_Shape box = BRepPrimAPI_MakeBox(gp_Pnt(-20, -20, 0), 40, 40, 20).Shape();
            TopoDS_Shape cone = BRepPrimAPI_MakeCone(gp_Ax2(gp_Pnt(0, 0, -1), gp_Dir(0, 0, 1)), 3, 8, 22).Shape();
            TopoDS_Shape b = BRepAlgoAPI_Cut(box, cone).Shape();
            const Result r = draft(b, GeomAbs_Cone, th, 0);
            report(id.c_str(), b, r);
        };
    }
    c["K5_chamfered_bore"] = [] {
        TopoDS_Shape box = BRepPrimAPI_MakeBox(gp_Pnt(-20, -20, 0), 40, 40, 20).Shape();
        TopoDS_Shape cyl = BRepPrimAPI_MakeCylinder(gp_Ax2(gp_Pnt(0, 0, -1), gp_Dir(0, 0, 1)), 4, 22).Shape();
        TopoDS_Shape cone = BRepPrimAPI_MakeCone(gp_Ax2(gp_Pnt(0, 0, 14), gp_Dir(0, 0, 1)), 4, 8, 6).Shape();
        TopoDS_Shape b = BRepAlgoAPI_Cut(BRepAlgoAPI_Cut(box, cyl).Shape(), cone).Shape();
        report("K5_chamfered_bore", b, draft(b, GeomAbs_Cone, 3, 0, gp_Dir(0, 0, 1), {GeomAbs_Cylinder}));
    };
    c["K6_cone_only_of_chain"] = [] {
        TopoDS_Shape box = BRepPrimAPI_MakeBox(gp_Pnt(-20, -20, 0), 40, 40, 20).Shape();
        TopoDS_Shape cyl = BRepPrimAPI_MakeCylinder(gp_Ax2(gp_Pnt(0, 0, -1), gp_Dir(0, 0, 1)), 4, 22).Shape();
        TopoDS_Shape cone = BRepPrimAPI_MakeCone(gp_Ax2(gp_Pnt(0, 0, 14), gp_Dir(0, 0, 1)), 4, 8, 6).Shape();
        TopoDS_Shape b = BRepAlgoAPI_Cut(BRepAlgoAPI_Cut(box, cyl).Shape(), cone).Shape();
        report("K6_cone_only_of_chain", b, draft(b, GeomAbs_Cone, 3, 0));
    };
    c["K7_tilted_cone"] = [] {
        TopoDS_Shape b = BRepPrimAPI_MakeCone(10, 5, 20).Shape();
        gp_Trsf t; t.SetRotation(gp_Ax1(gp_Pnt(0, 0, 0), gp_Dir(1, 0, 0)), 10 * M_PI / 180);
        b = BRepBuilderAPI_Transform(b, t, Standard_True).Shape();
        report("K7_tilted_cone", b, draft(b, GeomAbs_Cone, 3, 0));
    };
    for (double th : {10.0, 13.0, 14.0, 15.0, 20.0, -20.0, -40.0}) {
        std::string id = "K8_flatten_" + std::to_string((int)th);
        c[id] = [=] {
            TopoDS_Shape b = BRepPrimAPI_MakeCone(10, 5, 20).Shape();  // semi angle -14.04
            report(id.c_str(), b, draft(b, GeomAbs_Cone, th, 0));
        };
    }
    c["K9_wide_60_m40"] = [] {
        TopoDS_Shape b = BRepPrimAPI_MakeCone(2, 30, 10).Shape();
        report("K9_wide_60_m40", b, draft(b, GeomAbs_Cone, -40, 0));
    };
    c["K9_wide_60_p40"] = [] {
        TopoDS_Shape b = BRepPrimAPI_MakeCone(2, 30, 10).Shape();
        report("K9_wide_60_p40", b, draft(b, GeomAbs_Cone, 40, 0));
    };
    c["K10_apex_cone"] = [] {
        TopoDS_Shape b = BRepPrimAPI_MakeCone(10, 0, 20).Shape();
        report("K10_apex_cone", b, draft(b, GeomAbs_Cone, 3, 0));
    };
    c["K10_apex_cone_m3"] = [] {
        TopoDS_Shape b = BRepPrimAPI_MakeCone(10, 0, 20).Shape();
        report("K10_apex_cone_m3", b, draft(b, GeomAbs_Cone, -3, 0));
    };
    c["K10_small_top_p5"] = [] {
        TopoDS_Shape b = BRepPrimAPI_MakeCone(10, 1, 20).Shape();  // top radius 1: r(20)=1 - 20 tan(5) < 0
        report("K10_small_top_p5", b, draft(b, GeomAbs_Cone, 5, 0));
    };
    c["K11_two_countersinks"] = [] {
        TopoDS_Shape box = BRepPrimAPI_MakeBox(gp_Pnt(-20, -10, 0), 40, 20, 20).Shape();
        TopoDS_Shape b = box;
        for (double x : {-6.0, 6.0}) {
            TopoDS_Shape cone = BRepPrimAPI_MakeCone(gp_Ax2(gp_Pnt(x, 0, -1), gp_Dir(0, 0, 1)), 3, 5.5, 22).Shape();
            b = BRepAlgoAPI_Cut(b, cone).Shape();
        }
        report("K11_two_countersinks", b, draft(b, GeomAbs_Cone, -10, 0));
    };
    c["K12_revolved_cone"] = [] {
        // a cone built by revolving: report the surface type OCCT assigns (see ADR)
        TopoDS_Shape b = BRepPrimAPI_MakeCone(10, 5, 20).Shape();
        TopoDS_Shape n = BRepBuilderAPI_NurbsConvert(b).Shape();
        report("K12_nurbs_cone", n, draft(n, GeomAbs_BSplineSurface, 3, 0));
    };
    c["S1_sphere"] = [] { TopoDS_Shape b = BRepPrimAPI_MakeSphere(10).Shape(); report("S1_sphere", b, draft(b, GeomAbs_Sphere, 3, 0)); };
    c["S2_sphere_cap"] = [] {
        TopoDS_Shape s = BRepPrimAPI_MakeSphere(gp_Pnt(0, 0, 10), 10).Shape();
        TopoDS_Shape box = BRepPrimAPI_MakeBox(gp_Pnt(-12, -12, 0), 24, 24, 10).Shape();
        TopoDS_Shape b = BRepAlgoAPI_Fuse(box, s).Shape();
        report("S2_sphere_cap", b, draft(b, GeomAbs_Sphere, 3, 0));
    };
    c["T1_torus"] = [] { TopoDS_Shape b = BRepPrimAPI_MakeTorus(10, 3).Shape(); report("T1_torus", b, draft(b, GeomAbs_Torus, 3, 0)); };
    c["B1_nurbs_cylinder"] = [] {
        TopoDS_Shape b = BRepBuilderAPI_NurbsConvert(BRepPrimAPI_MakeCylinder(5, 20).Shape()).Shape();
        report("B1_nurbs_cylinder", b, draft(b, GeomAbs_BSplineSurface, 3, 0));
    };
    c["R1_tilted_cylinder"] = [] {
        TopoDS_Shape b = BRepPrimAPI_MakeCylinder(5, 20).Shape();
        gp_Trsf t; t.SetRotation(gp_Ax1(gp_Pnt(0, 0, 0), gp_Dir(1, 0, 0)), 10 * M_PI / 180);
        b = BRepBuilderAPI_Transform(b, t, Standard_True).Shape();
        report("R1_tilted_cylinder", b, draft(b, GeomAbs_Cylinder, 3, 0));
    };
    c["H2_cone"] = [] { history("H2_cone", BRepPrimAPI_MakeCone(10, 5, 20).Shape(), GeomAbs_Cone, 5); };
    c["H3_cylinder"] = [] { history("H3_cylinder", BRepPrimAPI_MakeCylinder(5, 20).Shape(), GeomAbs_Cylinder, 5); };
    c["H4_chamfered_bore"] = [] {
        TopoDS_Shape box = BRepPrimAPI_MakeBox(gp_Pnt(-20, -20, 0), 40, 40, 20).Shape();
        TopoDS_Shape cyl = BRepPrimAPI_MakeCylinder(gp_Ax2(gp_Pnt(0, 0, -1), gp_Dir(0, 0, 1)), 4, 22).Shape();
        TopoDS_Shape cone = BRepPrimAPI_MakeCone(gp_Ax2(gp_Pnt(0, 0, 14), gp_Dir(0, 0, 1)), 4, 8, 6).Shape();
        history("H4_chamfered_bore", BRepAlgoAPI_Cut(BRepAlgoAPI_Cut(box, cyl).Shape(), cone).Shape(), GeomAbs_Cone, 3, {GeomAbs_Cylinder});
    };
    c["P1_plate_100_cone_holes"] = [] {
        TopoDS_Shape b = BRepPrimAPI_MakeBox(gp_Pnt(0, 0, 0), 200, 200, 10).Shape();
        for (int i = 0; i < 10; ++i) for (int j = 0; j < 10; ++j) {
            TopoDS_Shape cone = BRepPrimAPI_MakeCone(gp_Ax2(gp_Pnt(10 + 20 * i, 10 + 20 * j, -1), gp_Dir(0, 0, 1)), 2, 3.5, 12).Shape();
            b = BRepAlgoAPI_Cut(b, cone).Shape();
        }
        const auto t0 = std::chrono::steady_clock::now();
        const Result r = draft(b, GeomAbs_Cone, 2, 0);
        const auto t1 = std::chrono::steady_clock::now();
        report("P1_plate_100_cone_holes", b, r);
        std::printf("P1 faces=%d draftMs=%lld\n", count(b, TopAbs_FACE), (long long)std::chrono::duration_cast<std::chrono::milliseconds>(t1 - t0).count());
    };
    return c;
}
}  // namespace

int main(int argc, char** argv) {
    auto all = cases();
    if (argc >= 2 && std::strcmp(argv[1], "--case") == 0 && argc >= 3) {
        if (std::strcmp(argv[2], "list") == 0) { for (auto& kv : all) std::printf("%s\n", kv.first.c_str()); return 0; }
        auto it = all.find(argv[2]);
        if (it == all.end()) { std::printf("unknown case\n"); return 2; }
        std::printf("[OCCT %s] ", OCC_VERSION_COMPLETE);
        try { it->second(); } catch (const Standard_Failure& e) { std::printf("%s: EXCEPTION %s\n", argv[2], e.GetMessageString()); }
        return 0;
    }
    if (argc >= 2 && std::strcmp(argv[1], "--all") == 0) {
        for (auto& kv : all) { std::printf("[OCCT %s] ", OCC_VERSION_COMPLETE); try { kv.second(); } catch (const Standard_Failure& e) { std::printf("%s: EXCEPTION\n", kv.first.c_str()); } }
        return 0;
    }
    std::printf("usage: --case list | --case <id> | --all\n");
    return 2;
}
