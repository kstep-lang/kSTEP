// Spike for ADR-0140 (recess of curved faces, Welle L9). Measures on the installed OCCT what
// BRepOffset_MakeOffset with SetOffsetOnFace(-d) (the initialisation of offsetFacesImpl) does for cylinders, cones,
// spheres, tori, bores, fillet chains, B-spline faces, and what the slab / history / timing numbers are.
// Standalone, one process per case: `--case list`, `--case <id>`, `--all`.
// Build and run via scripts/interop/verify-recess-curved.sh --spike.
#include <BRepAdaptor_Surface.hxx>
#include <BRepAlgoAPI_Check.hxx>
#include <BRepAlgoAPI_Common.hxx>
#include <TopTools_ListOfShape.hxx>
#include <BRepAlgoAPI_Cut.hxx>
#include <BRepAlgoAPI_Fuse.hxx>
#include <BRepBuilderAPI_NurbsConvert.hxx>
#include <BRepBuilderAPI_MakeSolid.hxx>
#include <BRepCheck_Analyzer.hxx>
#include <BRepExtrema_DistShapeShape.hxx>
#include <BRepFilletAPI_MakeFillet.hxx>
#include <BRepAdaptor_Curve.hxx>
#include <BRepGProp.hxx>
#include <BRepOffset_MakeOffset.hxx>
#include <BRepPrimAPI_MakeBox.hxx>
#include <BRepPrimAPI_MakeCone.hxx>
#include <BRepPrimAPI_MakeCylinder.hxx>
#include <BRepPrimAPI_MakeSphere.hxx>
#include <BRepPrimAPI_MakeTorus.hxx>
#include <GProp_GProps.hxx>
#include <Precision.hxx>
#include <Standard_Failure.hxx>
#include <Standard_Version.hxx>
#include <TopExp.hxx>
#include <TopExp_Explorer.hxx>
#include <TopTools_IndexedMapOfShape.hxx>
#include <TopTools_ListIteratorOfListOfShape.hxx>
#include <TopoDS.hxx>
#include <TopoDS_Face.hxx>
#include <gp_Ax2.hxx>
#include <gp_Pnt.hxx>
#include <gp_Trsf.hxx>
#include <BRepBuilderAPI_Transform.hxx>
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
double vol(const TopoDS_Shape& s) { GProp_GProps p; BRepGProp::VolumeProperties(s, p, 1e-8, Standard_False); return p.Mass(); }
int cnt(const TopoDS_Shape& s, TopAbs_ShapeEnum t) { TopTools_IndexedMapOfShape m; TopExp::MapShapes(s, t, m); return m.Extent(); }
double ms(std::chrono::steady_clock::time_point a) { return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - a).count(); }
using Pick = std::function<bool(int, const TopoDS_Face&, GeomAbs_SurfaceType)>;

// One recess measurement: faces chosen by `pick`, depth d, analytical reference volume `ref` (NaN: none).
void run(const char* id, const TopoDS_Shape& body, const Pick& pick, double d, double ref, bool slabTest = false) {
    TopTools_IndexedMapOfShape faces; TopExp::MapShapes(body, TopAbs_FACE, faces);
    BRepOffset_MakeOffset off;
    off.Initialize(body, 0.0, Precision::Confusion(), BRepOffset_Skin, Standard_True, Standard_False, GeomAbs_Intersection, Standard_False);
    std::vector<TopoDS_Face> chosen; std::string kinds;
    for (int i = 1; i <= faces.Extent(); ++i) {
        TopoDS_Face f = TopoDS::Face(faces(i));
        const GeomAbs_SurfaceType t = BRepAdaptor_Surface(f).GetType();
        if (pick(i - 1, f, t)) { off.SetOffsetOnFace(f, -d); chosen.push_back(f); kinds += std::string(typeName(t)) + " "; }
    }
    auto t0 = std::chrono::steady_clock::now();
    off.MakeOffsetShape();
    const double tOff = ms(t0);
    std::printf("%s d=%g sel=%zu[%s] done=%d", id, d, chosen.size(), kinds.c_str(), (int)off.IsDone());
    if (!off.IsDone()) { std::printf(" FAIL\n"); return; }
    TopoDS_Shape r = off.Shape();
    if (r.IsNull()) { std::printf(" NULLSHAPE\n"); return; }
    if (cnt(r, TopAbs_SOLID) == 0 && cnt(r, TopAbs_SHELL) == 1) { TopExp_Explorer se(r, TopAbs_SHELL); BRepBuilderAPI_MakeSolid ms(TopoDS::Shell(se.Current())); r = ms.Solid(); std::printf(" wrapped"); }
    const double v0 = vol(body), v1 = vol(r);
    t0 = std::chrono::steady_clock::now();
    const bool valid = BRepCheck_Analyzer(r).IsValid();
    const bool chk = BRepAlgoAPI_Check(r, Standard_True, Standard_True).IsValid();
    const double tChk = ms(t0);
    std::printf(" inSolids=%d rawType=%d solids=%d shells=%d valid=%d check=%d V0=%.6f V1=%.6f", cnt(body, TopAbs_SOLID), (int)r.ShapeType(), cnt(r, TopAbs_SOLID), cnt(r, TopAbs_SHELL), (int)valid, (int)chk, v0, v1);
    if (!std::isnan(ref)) std::printf(" ref=%.6f abs=%.2e rel=%.2e", ref, std::abs(v1 - ref), std::abs(v1 - ref) / std::max(1e-12, std::abs(ref)));
    std::printf(" topo F %d->%d E %d->%d V %d->%d", cnt(body, TopAbs_FACE), cnt(r, TopAbs_FACE), cnt(body, TopAbs_EDGE), cnt(r, TopAbs_EDGE), cnt(body, TopAbs_VERTEX), cnt(r, TopAbs_VERTEX));
    t0 = std::chrono::steady_clock::now();
    BRepAlgoAPI_Cut added(r, body);
    GProp_GProps ap; if (added.IsDone()) BRepGProp::VolumeProperties(added.Shape(), ap);
    std::printf(" added=%.3e cutdone=%d t[off=%.0f chk=%.0f cut=%.0f]ms", ap.Mass(), (int)added.IsDone(), tOff, tChk, ms(t0));
    // image of each chosen face
    for (auto& f : chosen) {
        int imgs = 0; GeomAbs_SurfaceType it = GeomAbs_OtherSurface; double rad = -1;
        auto take = [&](const TopoDS_Shape& s) { if (s.ShapeType() == TopAbs_FACE) { ++imgs; BRepAdaptor_Surface a(TopoDS::Face(s)); it = a.GetType(); if (it == GeomAbs_Cylinder) rad = a.Cylinder().Radius(); if (it == GeomAbs_Sphere) rad = a.Sphere().Radius(); if (it == GeomAbs_Cone) rad = a.Cone().RefRadius(); } };
        for (TopTools_ListIteratorOfListOfShape i(off.Modified(f)); i.More(); i.Next()) take(i.Value());
        for (TopTools_ListIteratorOfListOfShape i(off.Generated(f)); i.More(); i.Next()) take(i.Value());
        std::printf(" img[n=%d %s r=%.4f del=%d]", imgs, typeName(it), rad, (int)off.IsDeleted(f));
    }
    // slab: variant B = Common(result, slab) is only meaningful per case; variant A thickening of the first chosen face
    if (slabTest && !chosen.empty()) {
        try {
            BRepOffset_MakeOffset th;
            th.Initialize(chosen[0], -d, Precision::Confusion(), BRepOffset_Skin, Standard_True, Standard_False, GeomAbs_Intersection, Standard_True);
            th.MakeThickSolid();
            if (th.IsDone()) std::printf(" slabA[done valid=%d V=%.6f]", (int)BRepCheck_Analyzer(th.Shape()).IsValid(), vol(th.Shape()));
            else std::printf(" slabA[notdone]");
        } catch (const Standard_Failure& e) { std::printf(" slabA[EXC %s]", e.GetMessageString()); }
    }
    if (slabTest == false && chosen.size() > 8) {
        auto ts = std::chrono::steady_clock::now();
        TopTools_ListOfShape args, tools; args.Append(r);
        int built = 0;
        for (auto& f : chosen) { BRepOffset_MakeOffset th; th.Initialize(f, -d, Precision::Confusion(), BRepOffset_Skin, Standard_True, Standard_False, GeomAbs_Intersection, Standard_True); th.MakeThickSolid(); if (th.IsDone()) { tools.Append(th.Shape()); ++built; } }
        const double tb = ms(ts); ts = std::chrono::steady_clock::now();
        BRepAlgoAPI_Common cm; cm.SetArguments(args); cm.SetTools(tools); cm.Build();
        GProp_GProps cp; if (cm.IsDone()) BRepGProp::VolumeProperties(cm.Shape(), cp);
        std::printf(" slabs[built=%d build=%.0fms common=%.0fms rest=%.3e]", built, tb, ms(ts), cp.Mass());
    }
    std::printf("\n");
}
Pick curved() { return [](int, const TopoDS_Face&, GeomAbs_SurfaceType t) { return t != GeomAbs_Plane; }; }
Pick type(GeomAbs_SurfaceType w) { return [w](int, const TopoDS_Face&, GeomAbs_SurfaceType t) { return t == w; }; }
Pick topZ(double z) { return [z](int, const TopoDS_Face& f, GeomAbs_SurfaceType t) { if (t != GeomAbs_Plane) return false; BRepAdaptor_Surface a(f); gp_Pnt p = a.Value(0.5 * (a.FirstUParameter() + a.LastUParameter()), 0.5 * (a.FirstVParameter() + a.LastVParameter())); return std::abs(p.Z() - z) < 1e-6; }; }
Pick either(Pick a, Pick b) { return [a, b](int i, const TopoDS_Face& f, GeomAbs_SurfaceType t) { return a(i, f, t) || b(i, f, t); }; }
TopoDS_Shape cyl(double R, double h) { return BRepPrimAPI_MakeCylinder(R, h).Shape(); }
TopoDS_Shape boxWithBore(double rb, bool through) {
    TopoDS_Shape b = BRepPrimAPI_MakeBox(gp_Pnt(-20, -20, 0), 40, 40, 20).Shape();
    TopoDS_Shape c = BRepPrimAPI_MakeCylinder(rb, through ? 30 : 12).Shape();
    gp_Trsf t; t.SetTranslation(gp_Vec(0, 0, through ? -5 : 8)); // sink bore from the top for blind
    if (!through) t.SetTranslation(gp_Vec(0, 0, 8));
    c = BRepBuilderAPI_Transform(c, t).Shape();
    return BRepAlgoAPI_Cut(b, c).Shape();
}
TopoDS_Shape roundedBox(double r) {
    TopoDS_Shape b = BRepPrimAPI_MakeBox(gp_Pnt(-20, -15, 0), 40, 30, 20).Shape();
    BRepFilletAPI_MakeFillet f(b);
    for (TopExp_Explorer ex(b, TopAbs_EDGE); ex.More(); ex.Next()) {
        TopoDS_Edge e = TopoDS::Edge(ex.Current());
        gp_Pnt a = BRep_Tool::Pnt(TopExp::FirstVertex(e)), c = BRep_Tool::Pnt(TopExp::LastVertex(e));
        if (std::abs(a.X() - c.X()) < 1e-9 && std::abs(a.Y() - c.Y()) < 1e-9) f.Add(r, e);
    }
    f.Build();
    return f.Shape();
}
const double PI = M_PI;
const double NaN = std::nan("");

std::map<std::string, std::function<void()>> cases() {
    std::map<std::string, std::function<void()>> m;
    for (double d : {1e-3, 2.0, 5.0, 9.99, 9.999, 10.0, 11.0})
        m[std::string("RCC1_d") + std::to_string((int)(d * 1000))] = [d] { run("RCC1", cyl(10, 20), type(GeomAbs_Cylinder), d, d < 10 ? PI * (10 - d) * (10 - d) * 20 : NaN, true); };
    m["RCC2"] = [] { run("RCC2", cyl(10, 20), either(type(GeomAbs_Cylinder), topZ(20)), 2, PI * 64 * 18); };
    for (double d : {2.0, 14.9, 15.0, 16.0})
        m[std::string("RCC3_d") + std::to_string((int)(d * 10))] = [d] { run("RCC3", boxWithBore(5, true), type(GeomAbs_Cylinder), d, 40 * 40 * 20 - PI * (5 + d) * (5 + d) * 20, true); };
    m["RCC4_side"] = [] { run("RCC4side", boxWithBore(5, false), type(GeomAbs_Cylinder), 2, NaN); };
    m["RCC5_one"] = [] { auto b = roundedBox(5); run("RCC5one", b, [first = true](int, const TopoDS_Face&, GeomAbs_SurfaceType t) mutable { if (t == GeomAbs_Cylinder && first) { first = false; return true; } return false; }, 2, NaN); };
    m["RCC5_chain"] = [] { run("RCC5chain", roundedBox(5), [](int, const TopoDS_Face& f, GeomAbs_SurfaceType t) { return t == GeomAbs_Cylinder || t == GeomAbs_Plane; }, 2, NaN); };
    for (double d : {4.999, 5.0})
        m[std::string("RCC5_d") + std::to_string((int)(d * 1000))] = [d] { run("RCC5c", roundedBox(5), type(GeomAbs_Cylinder), d, NaN); };
    m["RCN1"] = [] { TopoDS_Shape c = BRepPrimAPI_MakeCone(10, 5, 20).Shape(); run("RCN1", c, type(GeomAbs_Cone), 1, NaN, true); };
    m["RCN2"] = [] { TopoDS_Shape c = BRepPrimAPI_MakeCone(10, 0, 20).Shape(); run("RCN2", c, type(GeomAbs_Cone), 1, NaN); };
    m["RCN4"] = [] { TopoDS_Shape c = BRepPrimAPI_MakeCone(10, 5, 20).Shape(); run("RCN4", c, type(GeomAbs_Cone), 4.9, NaN); };
    for (double d : {2.0, 9.999, 10.0})
        m[std::string("RCS1_d") + std::to_string((int)(d * 1000))] = [d] { run("RCS1", BRepPrimAPI_MakeSphere(10).Shape(), type(GeomAbs_Sphere), d, d < 10 ? 4.0 / 3 * PI * std::pow(10 - d, 3) : NaN, true); };
    for (double d : {2.0, 4.999, 5.0})
        m[std::string("RCT1_d") + std::to_string((int)(d * 1000))] = [d] { run("RCT1", BRepPrimAPI_MakeTorus(20, 5).Shape(), type(GeomAbs_Torus), d, d < 5 ? 2 * PI * PI * 20 * (5 - d) * (5 - d) : NaN, true); };
    m["RCB1"] = [] { run("RCB1", BRepBuilderAPI_NurbsConvert(cyl(10, 20)).Shape(), type(GeomAbs_BSplineSurface), 2, NaN); };
    m["RCP_prism"] = [] {
        // 200-ish face prism: box with many small bores, one chosen
        TopoDS_Shape b = BRepPrimAPI_MakeBox(gp_Pnt(0, 0, 0), 200, 200, 20).Shape();
        for (int i = 0; i < 10; ++i) for (int j = 0; j < 10; ++j) { gp_Trsf t; t.SetTranslation(gp_Vec(10 + i * 18, 10 + j * 18, -1)); b = BRepAlgoAPI_Cut(b, BRepBuilderAPI_Transform(BRepPrimAPI_MakeCylinder(3, 22).Shape(), t).Shape()).Shape(); }
        int firstCyl = -1;
        run("RCP200", b, [&firstCyl](int i, const TopoDS_Face&, GeomAbs_SurfaceType t) { if (t == GeomAbs_Cylinder && firstCyl < 0) { firstCyl = i; return true; } return false; }, 1, NaN);
    };
    m["RCP_64"] = [] {
        TopoDS_Shape b = BRepPrimAPI_MakeBox(gp_Pnt(0, 0, 0), 100, 100, 10).Shape();
        for (int i = 0; i < 8; ++i) for (int j = 0; j < 8; ++j) { gp_Trsf t; t.SetTranslation(gp_Vec(8 + i * 12, 8 + j * 12, -1)); b = BRepAlgoAPI_Cut(b, BRepBuilderAPI_Transform(BRepPrimAPI_MakeCylinder(3, 12).Shape(), t).Shape()).Shape(); }
        run("RCP64", b, type(GeomAbs_Cylinder), 1, 100 * 100 * 10 - 64 * PI * 16 * 10);
    };
    m["RCN3"] = [] { TopoDS_Shape b = BRepPrimAPI_MakeBox(gp_Pnt(-20, -20, 0), 40, 40, 20).Shape();
        gp_Ax2 ax(gp_Pnt(0, 0, 20), gp_Dir(0, 0, -1)); TopoDS_Shape c = BRepPrimAPI_MakeCone(ax, 8, 2, 6).Shape();
        run("RCN3", BRepAlgoAPI_Cut(b, c).Shape(), type(GeomAbs_Cone), 1, NaN, true); };
    m["RCS3"] = [] { TopoDS_Shape b = BRepPrimAPI_MakeBox(gp_Pnt(-20, -20, 0), 40, 40, 20).Shape();
        TopoDS_Shape sp = BRepPrimAPI_MakeSphere(gp_Pnt(0, 0, 20), 8).Shape();
        run("RCS3", BRepAlgoAPI_Cut(b, sp).Shape(), type(GeomAbs_Sphere), 1, NaN, true); };
    m["RCC6"] = [] { TopoDS_Shape b = BRepPrimAPI_MakeBox(gp_Pnt(-20, -20, 0), 40, 40, 20).Shape();
        for (double x : {-6.0, 6.0}) { gp_Trsf t; t.SetTranslation(gp_Vec(x, 0, -5)); b = BRepAlgoAPI_Cut(b, BRepBuilderAPI_Transform(BRepPrimAPI_MakeCylinder(5, 30).Shape(), t).Shape()).Shape(); }
        run("RCC6", b, type(GeomAbs_Cylinder), 1.5, NaN); };
    m["RCC6b"] = [] { TopoDS_Shape b = BRepPrimAPI_MakeBox(gp_Pnt(-20, -20, 0), 40, 40, 20).Shape();
        for (double x : {-6.0, 6.0}) { gp_Trsf t; t.SetTranslation(gp_Vec(x, 0, -5)); b = BRepAlgoAPI_Cut(b, BRepBuilderAPI_Transform(BRepPrimAPI_MakeCylinder(2, 30).Shape(), t).Shape()).Shape(); }
        run("RCC6b", b, type(GeomAbs_Cylinder), 1.0, NaN); };
    m["RCS2_sphere"] = [] { TopoDS_Shape c = BRepAlgoAPI_Fuse(BRepPrimAPI_MakeCylinder(5, 20).Shape(), BRepPrimAPI_MakeSphere(gp_Pnt(0, 0, 20), 5).Shape()).Shape();
        run("RCS2sph", c, type(GeomAbs_Sphere), 1, NaN); };
    m["RCS2_chain"] = [] { TopoDS_Shape c = BRepAlgoAPI_Fuse(BRepPrimAPI_MakeCylinder(5, 20).Shape(), BRepPrimAPI_MakeSphere(gp_Pnt(0, 0, 20), 5).Shape()).Shape();
        run("RCS2chain", c, either(type(GeomAbs_Sphere), type(GeomAbs_Cylinder)), 1, NaN); };
    m["RCT2"] = [] { TopoDS_Shape pl = BRepPrimAPI_MakeBox(gp_Pnt(-30, -30, -5), 60, 60, 5).Shape();
        TopoDS_Shape u = BRepAlgoAPI_Fuse(pl, BRepPrimAPI_MakeCylinder(8, 25).Shape()).Shape();
        BRepFilletAPI_MakeFillet f(u);
        for (TopExp_Explorer ex(u, TopAbs_EDGE); ex.More(); ex.Next()) { TopoDS_Edge e = TopoDS::Edge(ex.Current()); BRepAdaptor_Curve c(e); if (c.GetType() == GeomAbs_Circle && std::abs(c.Circle().Radius() - 8) < 1e-6 && std::abs(c.Circle().Location().Z()) < 1e-6) f.Add(3, e); }
        f.Build(); run("RCT2", f.Shape(), curved(), 1, NaN); };
    m["RCT2_torus"] = [] { TopoDS_Shape pl = BRepPrimAPI_MakeBox(gp_Pnt(-30, -30, -5), 60, 60, 5).Shape();
        TopoDS_Shape u = BRepAlgoAPI_Fuse(pl, BRepPrimAPI_MakeCylinder(8, 25).Shape()).Shape();
        BRepFilletAPI_MakeFillet f(u);
        for (TopExp_Explorer ex(u, TopAbs_EDGE); ex.More(); ex.Next()) { TopoDS_Edge e = TopoDS::Edge(ex.Current()); BRepAdaptor_Curve c(e); if (c.GetType() == GeomAbs_Circle && std::abs(c.Circle().Radius() - 8) < 1e-6 && std::abs(c.Circle().Location().Z()) < 1e-6) f.Add(3, e); }
        f.Build(); run("RCT2tor", f.Shape(), type(GeomAbs_Torus), 1, NaN); };
    m["RCP_64b"] = [] {
        TopoDS_Shape b = BRepPrimAPI_MakeBox(gp_Pnt(0, 0, 0), 100, 100, 10).Shape();
        for (int i = 0; i < 8; ++i) for (int j = 0; j < 8; ++j) { gp_Trsf t; t.SetTranslation(gp_Vec(8 + i * 12, 8 + j * 12, -1)); b = BRepAlgoAPI_Cut(b, BRepBuilderAPI_Transform(BRepPrimAPI_MakeCylinder(3, 12).Shape(), t).Shape()).Shape(); }
        auto t0 = std::chrono::steady_clock::now();
        TopTools_IndexedMapOfShape faces; TopExp::MapShapes(b, TopAbs_FACE, faces);
        // slab reach cost: BRepExtrema between slab-ish cylinder and every face
        double worst = 0; int n = 0;
        for (int i = 1; i <= faces.Extent(); ++i) { TopoDS_Face f = TopoDS::Face(faces(i)); if (BRepAdaptor_Surface(f).GetType() != GeomAbs_Cylinder) continue; if (++n > 64) break;
            for (int j = 1; j <= faces.Extent(); ++j) { if (i == j) continue; BRepExtrema_DistShapeShape d(f, faces(j)); worst = std::max(worst, d.IsDone() ? d.Value() : 0.0); } }
        std::printf("RCP64b extrema all-pairs cyl x faces: %.0f ms (n=%d)\n", ms(t0), n); };
    return m;
}
}  // namespace

int main(int argc, char** argv) {
    auto all = cases();
    if (argc >= 3 && std::strcmp(argv[1], "--case") == 0) {
        if (std::strcmp(argv[2], "list") == 0) { for (auto& kv : all) std::printf("%s\n", kv.first.c_str()); return 0; }
        auto it = all.find(argv[2]);
        if (it == all.end()) { std::printf("unknown case\n"); return 2; }
        std::printf("[OCCT %s] ", OCC_VERSION_COMPLETE);
        try { it->second(); } catch (const Standard_Failure& e) { std::printf("%s: EXCEPTION %s\n", argv[2], e.GetMessageString()); }
        return 0;
    }
    if (argc >= 2 && std::strcmp(argv[1], "--all") == 0) {
        for (auto& kv : all) { std::printf("[OCCT %s] ", OCC_VERSION_COMPLETE); try { kv.second(); } catch (const Standard_Failure&) { std::printf("%s: EXCEPTION\n", kv.first.c_str()); } }
        return 0;
    }
    std::printf("usage: --case list | --case <id> | --all\n");
    return 2;
}
