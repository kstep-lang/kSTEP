// Spike for ADR-0040 (pocket / hole from a face, draft, thicken): measures on the installed OCCT what a
// prism-cut pocket, BRepOffsetAPI_DraftAngle and BRepOffset_MakeOffset do for a 40x30x20 box. Standalone; build and run
// via scripts/interop/verify-face-ops-2.sh --spike. All numbers in ADR-0040 come from this program.
#include <BRepAlgoAPI_Cut.hxx>
#include <BRepAlgoAPI_Common.hxx>
#include <BRepAlgoAPI_Fuse.hxx>
#include <BRepAlgoAPI_Section.hxx>
#include <BRepBuilderAPI_Transform.hxx>
#include <BRep_Builder.hxx>
#include <TopoDS_Compound.hxx>
#include <BRepBndLib.hxx>
#include <BRepBuilderAPI_MakeFace.hxx>
#include <BRepBuilderAPI_MakePolygon.hxx>
#include <BRepBuilderAPI_MakeEdge.hxx>
#include <BRepBuilderAPI_MakeWire.hxx>
#include <BRepAdaptor_Curve.hxx>
#include <BRepCheck_Analyzer.hxx>
#include <BRep_Tool.hxx>
#include <BRepClass_FaceClassifier.hxx>
#include <BRepGProp.hxx>
#include <BRepOffsetAPI_DraftAngle.hxx>
#include <BRepOffsetAPI_MakeThickSolid.hxx>
#include <BRepOffsetAPI_MakeOffsetShape.hxx>
#include <BRepOffset_MakeOffset.hxx>
#include <BRepPrimAPI_MakeBox.hxx>
#include <BRepPrimAPI_MakeCylinder.hxx>
#include <BRepPrimAPI_MakePrism.hxx>
#include <BRepAdaptor_Surface.hxx>
#include <Bnd_Box.hxx>
#include <GC_MakeCircle.hxx>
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
#include <gp_Circ.hxx>
#include <gp_Dir.hxx>
#include <gp_Pln.hxx>
#include <gp_Pnt.hxx>
#include <gp_Vec.hxx>
#include <TopTools_ListOfShape.hxx>
#include <BRepAlgoAPI_Check.hxx>
#include <BRepFilletAPI_MakeFillet.hxx>
#include <BRepPrimAPI_MakeCone.hxx>
#include <BRepPrimAPI_MakeSphere.hxx>
#include <BRepBuilderAPI_Copy.hxx>
#include <array>

#include <BRepMesh_IncrementalMesh.hxx>
#include <BOPAlgo_ArgumentAnalyzer.hxx>
#include <BOPAlgo_CheckResult.hxx>
#include <Poly_Triangulation.hxx>
#include <Poly_Triangle.hxx>
#include <TopLoc_Location.hxx>
#include <algorithm>
#include <functional>
#include <limits>
#include <map>
#include <tuple>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <string>
#include <vector>

static double volume(const TopoDS_Shape& s) {
    GProp_GProps p;
    BRepGProp::VolumeProperties(s, p);
    return p.Mass();
}
static int count(const TopoDS_Shape& s, TopAbs_ShapeEnum t) {
    TopTools_IndexedMapOfShape m;
    TopExp::MapShapes(s, t, m);
    return m.Extent();
}
static int explore(const TopoDS_Shape& s, TopAbs_ShapeEnum t) {
    int n = 0;
    for (TopExp_Explorer ex(s, t); ex.More(); ex.Next()) ++n;
    return n;
}
static double ms(std::chrono::steady_clock::time_point t0) {
    return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
}
static void describe(const char* label, const TopoDS_Shape& r, double t) {
    BRepCheck_Analyzer a(r);
    Bnd_Box b;
    BRepBndLib::AddOptimal(r, b, Standard_False, Standard_False);
    double x0, y0, z0, x1, y1, z1;
    b.Get(x0, y0, z0, x1, y1, z1);
    std::printf("[%s] solids=%d shells=%d faces=%d edges=%d valid=%d V=%.6f bbox x[%.5g,%.5g] y[%.5g,%.5g] z[%.5g,%.5g] (%.1f ms)\n",
                label, explore(r, TopAbs_SOLID), explore(r, TopAbs_SHELL), count(r, TopAbs_FACE), count(r, TopAbs_EDGE),
                a.IsValid() ? 1 : 0, volume(r), x0, x1, y0, y1, z0, z1, t);
}
static void edgeHistory(const char* label, BRepBuilderAPI_MakeShape& mk, const TopoDS_Shape& in, const TopoDS_Shape& out) {
    TopTools_IndexedMapOfShape ie, oe;
    TopExp::MapShapes(in, TopAbs_EDGE, ie);
    TopExp::MapShapes(out, TopAbs_EDGE, oe);
    int kept = 0, mod1 = 0, modN = 0, del = 0, lost = 0, gen = 0;
    for (int i = 1; i <= ie.Extent(); ++i) {
        const TopoDS_Shape& e = ie(i);
        int mapped = 0;
        for (TopTools_ListIteratorOfListOfShape it(mk.Modified(e)); it.More(); it.Next())
            if (it.Value().ShapeType() == TopAbs_EDGE && oe.FindIndex(it.Value()) > 0) ++mapped;
        const bool survives = oe.FindIndex(e) > 0;
        for (TopTools_ListIteratorOfListOfShape it(mk.Generated(e)); it.More(); it.Next()) ++gen;
        if (mapped == 1) ++mod1;
        else if (mapped > 1) ++modN;
        else if (mk.Modified(e).IsEmpty() && survives) ++kept;
        else if (mk.IsDeleted(e)) ++del;
        else ++lost;
    }
    std::printf("   [%s] edges in=%d: kept=%d modified1=%d modifiedN=%d deleted=%d lost=%d generated=%d\n", label, ie.Extent(), kept,
                mod1, modN, del, lost, gen);
}

// Tool prism for a polygon / circle given in the local face frame (origin o, normal n, U, V).
struct Frame {
    gp_Pnt o;
    gp_Dir n, u, v;
};
static Frame frameOf(const gp_Pnt& centroid, const gp_Dir& n) {
    gp_Vec x(1, 0, 0);
    if (std::abs(n.Dot(gp_Dir(1, 0, 0))) > 1 - 1e-9) x = gp_Vec(0, 1, 0);
    gp_Vec u = x - gp_Vec(n) * x.Dot(gp_Vec(n));
    gp_Dir ud(u);
    gp_Dir vd(gp_Vec(n).Crossed(gp_Vec(ud)));
    return {centroid, n, ud, vd};
}
static gp_Pnt at(const Frame& f, double u, double v, double w = 0) {
    return gp_Pnt(f.o.XYZ() + f.u.XYZ() * u + f.v.XYZ() * v + f.n.XYZ() * w);
}
static TopoDS_Shape polyTool(const Frame& f, const std::vector<std::pair<double, double>>& pts, double startOut, double length) {
    BRepBuilderAPI_MakePolygon poly;
    for (auto& p : pts) poly.Add(at(f, p.first, p.second, startOut));
    poly.Close();
    BRepBuilderAPI_MakeFace face(poly.Wire(), Standard_True);
    return BRepPrimAPI_MakePrism(face.Face(), gp_Vec(f.n) * -length).Shape();
}
static TopoDS_Shape circTool(const Frame& f, double u, double v, double d, double startOut, double length) {
    gp_Circ c(gp_Ax2(at(f, u, v, startOut), f.n), d / 2.0);
    BRepBuilderAPI_MakeEdge e(c);
    BRepBuilderAPI_MakeWire w(e.Edge());
    BRepBuilderAPI_MakeFace face(w.Wire(), Standard_True);
    return BRepPrimAPI_MakePrism(face.Face(), gp_Vec(f.n) * -length).Shape();
}
static TopoDS_Face faceAt(const TopoDS_Shape& s, int idx) {
    TopTools_IndexedMapOfShape m;
    TopExp::MapShapes(s, TopAbs_FACE, m);
    return TopoDS::Face(m(idx));
}
static int faceWhere(const TopoDS_Shape& s, double nx, double ny, double nz) {
    TopTools_IndexedMapOfShape m;
    TopExp::MapShapes(s, TopAbs_FACE, m);
    for (int i = 1; i <= m.Extent(); ++i) {
        BRepAdaptor_Surface sa(TopoDS::Face(m(i)));
        if (sa.GetType() != GeomAbs_Plane) continue;
        gp_Dir d = sa.Plane().Axis().Direction();
        if (m(i).Orientation() == TopAbs_REVERSED) d.Reverse();
        if (d.Dot(gp_Dir(nx, ny, nz)) > 1 - 1e-9) return i;
    }
    return 0;
}
static Frame frameForFace(const TopoDS_Shape& s, int idx) {
    TopoDS_Face f = faceAt(s, idx);
    GProp_GProps p;
    BRepGProp::SurfaceProperties(f, p);
    BRepAdaptor_Surface sa(f);
    gp_Dir d = sa.Plane().Axis().Direction();
    if (f.Orientation() == TopAbs_REVERSED) d.Reverse();
    return frameOf(p.CentreOfMass(), d);
}

static TopoDS_Shape cut(const char* label, const TopoDS_Shape& body, const TopoDS_Shape& tool) {
    auto t0 = std::chrono::steady_clock::now();
    try {
        BRepAlgoAPI_Cut c(body, tool);
        if (!c.IsDone()) { std::printf("[%s] IsDone()==false\n", label); return TopoDS_Shape(); }
        describe(label, c.Shape(), ms(t0));
        edgeHistory(label, c, body, c.Shape());
        return c.Shape();
    } catch (const Standard_Failure& e) {
        std::printf("[%s] THREW %s\n", label, e.GetMessageString());
        return TopoDS_Shape();
    }
}

static const char* cls(TopAbs_State s) { return s == TopAbs_IN ? "IN" : s == TopAbs_ON ? "ON" : s == TopAbs_OUT ? "OUT" : "UNKNOWN"; }
static void classify(const char* label, const TopoDS_Face& face, const Frame& f, double u, double v) {
    BRepClass_FaceClassifier c(face, at(f, u, v), 1e-7);
    std::printf("   classify %s (%.3g,%.3g): %s\n", label, u, v, cls(c.State()));
}

static void s1() {
    std::printf("== S1 pocket (OCCT %s)\n", OCC_VERSION_COMPLETE);
    TopoDS_Shape box = BRepPrimAPI_MakeBox(40, 30, 20).Shape();
    const int top = faceWhere(box, 0, 0, 1);
    Frame f = frameForFace(box, top);
    std::printf("top face idx=%d centroid=(%.3g,%.3g,%.3g) n=(%.3g,%.3g,%.3g) U=(%.3g,%.3g,%.3g) V=(%.3g,%.3g,%.3g)\n", top, f.o.X(),
                f.o.Y(), f.o.Z(), f.n.X(), f.n.Y(), f.n.Z(), f.u.X(), f.u.Y(), f.u.Z(), f.v.X(), f.v.Y(), f.v.Z());
    std::vector<std::pair<double, double>> sq = {{-5, -5}, {5, -5}, {5, 5}, {-5, 5}};
    cut("rect flush depth5", box, polyTool(f, sq, 0, 5));
    const double eps = 1e-3;
    cut("rect eps-overshoot depth5", box, polyTool(f, sq, eps, 5 + eps));
    cut("circle d8 blind6 flush", box, circTool(f, 0, 0, 8, 0, 6));
    cut("circle d8 blind6 eps", box, circTool(f, 0, 0, 8, eps, 6 + eps));
    // through: extent along -n = 20, plus 2*margin
    const double margin = 1e-3 * std::sqrt(40 * 40 + 30 * 30 + 20 * 20);
    cut("circle d8 through flush", box, circTool(f, 0, 0, 8, 0, 20));
    cut("circle d8 through margin", box, circTool(f, 0, 0, 8, margin, 20 + 2 * margin));
    cut("rect touching +X edge", box, polyTool(f, {{15, -5}, {20, -5}, {20, 5}, {15, 5}}, eps, 5 + eps));
    // face-local frame on a +X side face
    const int side = faceWhere(box, 1, 0, 0);
    Frame fs = frameForFace(box, side);
    std::printf("+X face: centroid=(%.3g,%.3g,%.3g) U=(%.3g,%.3g,%.3g) V=(%.3g,%.3g,%.3g)\n", fs.o.X(), fs.o.Y(), fs.o.Z(), fs.u.X(),
                fs.u.Y(), fs.u.Z(), fs.v.X(), fs.v.Y(), fs.v.Z());
    // classification of contours against the top face
    TopoDS_Face tf = faceAt(box, top);
    classify("inside", tf, f, 0, 0);
    classify("beyond edge", tf, f, 25, 0);
    classify("on edge", tf, f, 20, 0);
    classify("on edge (offset 1e-9)", tf, f, 20 - 1e-9, 0);
    // what OCCT gives for a tool that crosses the rim
    cut("rect crossing rim (50x10)", box, polyTool(f, {{-25, -5}, {25, -5}, {25, 5}, {-25, 5}}, eps, 5 + eps));
    // repeated for determinism
    for (int i = 0; i < 3; ++i) cut("determinism rect", box, polyTool(f, sq, eps, 5 + eps));
}

static void s2() {
    std::printf("== S2 draft\n");
    TopoDS_Shape box = BRepPrimAPI_MakeBox(40, 30, 20).Shape();
    for (double deg : {5.0, -5.0, 44.0, 60.0}) {
        auto t0 = std::chrono::steady_clock::now();
        try {
            BRepOffsetAPI_DraftAngle da(box);
            gp_Dir pull(0, 0, 1);
            gp_Pln neutral(gp_Pnt(0, 0, 0), pull);
            bool allOk = true;
            TopTools_IndexedMapOfShape faces;
            TopExp::MapShapes(box, TopAbs_FACE, faces);
            for (int i = 1; i <= faces.Extent(); ++i) {
                BRepAdaptor_Surface sa(TopoDS::Face(faces(i)));
                gp_Dir n = sa.Plane().Axis().Direction();
                if (std::abs(n.Dot(pull)) > 0.5) continue;
                da.Add(TopoDS::Face(faces(i)), pull, deg * M_PI / 180.0, neutral);
                if (!da.AddDone()) {
                    std::printf("   Add failed face %d status=%d\n", i, static_cast<int>(da.Status()));
                    allOk = false;
                    break;
                }
            }
            if (!allOk) continue;
            da.Build();
            if (!da.IsDone()) { std::printf("[draft %g] IsDone()==false\n", deg); continue; }
            char lab[64];
            std::snprintf(lab, sizeof lab, "draft %+g deg", deg);
            describe(lab, da.Shape(), ms(t0));
            edgeHistory(lab, da, box, da.Shape());
        } catch (const Standard_Failure& e) {
            std::printf("[draft %g] THREW %s\n", deg, e.GetMessageString());
        }
    }
    const double a = 5 * M_PI / 180, t = 20 * std::tan(a);
    std::printf("hand: exact prismatoid inward = %.6f, outward = %.6f\n",
                24000 - 28000 * std::tan(a) + 32000.0 / 3 * std::tan(a) * std::tan(a),
                24000 + 28000 * std::tan(a) + 32000.0 / 3 * std::tan(a) * std::tan(a));
    const double a1 = 1200, a2 = (40 - 2 * t) * (30 - 2 * t);
    std::printf("hand: frustum formula (not exact) = %.6f, t=%.6f\n", 20.0 / 3 * (a1 + a2 + std::sqrt(a1 * a2)), t);
    // failure cases
    {
        BRepOffsetAPI_DraftAngle da(box);
        gp_Dir pull(0, 0, 1);
        gp_Pln neutral(gp_Pnt(0, 0, 0), pull);
        const int top = faceWhere(box, 0, 0, 1);
        da.Add(faceAt(box, top), pull, 5 * M_PI / 180, neutral);
        std::printf("draft on top face (parallel to neutral plane): AddDone=%d status=%d\n", da.AddDone() ? 1 : 0, static_cast<int>(da.Status()));
    }
    {
        // cylinder side
        TopoDS_Shape cyl = BRepPrimAPI_MakeCylinder(10, 20).Shape();
        TopTools_IndexedMapOfShape fs;
        TopExp::MapShapes(cyl, TopAbs_FACE, fs);
        for (int i = 1; i <= fs.Extent(); ++i) {
            BRepAdaptor_Surface sa(TopoDS::Face(fs(i)));
            if (sa.GetType() != GeomAbs_Cylinder) continue;
            try {
                BRepOffsetAPI_DraftAngle da(cyl);
                gp_Dir pull(0, 0, 1);
                da.Add(TopoDS::Face(fs(i)), pull, 5 * M_PI / 180, gp_Pln(gp_Pnt(0, 0, 0), pull));
                std::printf("draft on cylinder: AddDone=%d status=%d\n", da.AddDone() ? 1 : 0, static_cast<int>(da.Status()));
                if (da.AddDone()) { da.Build(); if (da.IsDone()) describe("draft cylinder", da.Shape(), 0); }
            } catch (const Standard_Failure& e) { std::printf("draft on cylinder THREW %s\n", e.GetMessageString()); }
        }
    }
    {
        // small height, big angle: top degenerates
        TopoDS_Shape flat = BRepPrimAPI_MakeBox(10, 10, 20).Shape();
        for (double deg : {30.0, 44.0}) {
            try {
                BRepOffsetAPI_DraftAngle da(flat);
                gp_Dir pull(0, 0, 1);
                TopTools_IndexedMapOfShape fs;
                TopExp::MapShapes(flat, TopAbs_FACE, fs);
                bool ok = true;
                for (int i = 1; i <= fs.Extent() && ok; ++i) {
                    BRepAdaptor_Surface sa(TopoDS::Face(fs(i)));
                    if (std::abs(sa.Plane().Axis().Direction().Dot(pull)) > 0.5) continue;
                    da.Add(TopoDS::Face(fs(i)), pull, deg * M_PI / 180, gp_Pln(gp_Pnt(0, 0, 0), pull));
                    ok = da.AddDone();
                }
                if (!ok) { std::printf("draft 10x10x20 %g: AddDone false status=%d\n", deg, static_cast<int>(da.Status())); continue; }
                da.Build();
                if (!da.IsDone()) { std::printf("draft 10x10x20 %g: IsDone false\n", deg); continue; }
                char lab[64];
                std::snprintf(lab, sizeof lab, "draft 10x10x20 %g", deg);
                describe(lab, da.Shape(), 0);
            } catch (const Standard_Failure& e) { std::printf("draft 10x10x20 %g THREW %s\n", deg, e.GetMessageString()); }
        }
    }
}

static void s3() {
    std::printf("== S3 thicken / offset\n");
    TopoDS_Shape box = BRepPrimAPI_MakeBox(40, 30, 20).Shape();
    const int top = faceWhere(box, 0, 0, 1);
    // C1a: MakeThickSolidByJoin with no closing faces (whole-solid offset): not per-face.
    // C1b: BRepOffset_MakeOffset::SetOffsetOnFace
    for (double d : {2.0, -2.0}) {
        try {
            auto t0 = std::chrono::steady_clock::now();
            BRepOffset_MakeOffset mo;
            mo.Initialize(box, 0.0, Precision::Confusion(), BRepOffset_Skin, Standard_True, Standard_False, GeomAbs_Intersection,
                          Standard_False);
            mo.SetOffsetOnFace(faceAt(box, top), d);
            mo.MakeOffsetShape();
            std::printf("C1 per-face offset d=%g: IsDone=%d error=%d\n", d, mo.IsDone() ? 1 : 0, static_cast<int>(mo.Error()));
            if (mo.IsDone()) {
                char lab[64];
                std::snprintf(lab, sizeof lab, "C1 top d=%g", d);
                describe(lab, mo.Shape(), ms(t0));
            }
        } catch (const Standard_Failure& e) { std::printf("C1 THREW %s\n", e.GetMessageString()); }
    }
    // C2: sheet face thickening
    for (double d : {2.0, -2.0}) {
        try {
            auto t0 = std::chrono::steady_clock::now();
            BRepOffset_MakeOffset mo;
            mo.Initialize(faceAt(box, top), d, Precision::Confusion(), BRepOffset_Skin, Standard_True, Standard_False,
                          GeomAbs_Intersection, Standard_True);
            mo.MakeOffsetShape();
            std::printf("C2 sheet thicken d=%g: IsDone=%d error=%d\n", d, mo.IsDone() ? 1 : 0, static_cast<int>(mo.Error()));
            if (mo.IsDone()) {
                char lab[64];
                std::snprintf(lab, sizeof lab, "C2 sheet d=%g", d);
                describe(lab, mo.Shape(), ms(t0));
            }
        } catch (const Standard_Failure& e) { std::printf("C2 THREW %s\n", e.GetMessageString()); }
    }
    // C3: pad (prism + fuse)
    {
        Frame f = frameForFace(box, top);
        TopoDS_Shape pad = BRepPrimAPI_MakePrism(faceAt(box, top), gp_Vec(f.n) * 2.0).Shape();
        BRepAlgoAPI_Fuse fu(box, pad);
        if (fu.IsDone()) describe("C3 pad d=2", fu.Shape(), 0);
    }
}

static TopoDS_Shape prism(int sides, double r, double h) {
    BRepBuilderAPI_MakePolygon poly;
    for (int i = 0; i < sides; ++i) poly.Add(gp_Pnt(r * std::cos(2 * M_PI * i / sides), r * std::sin(2 * M_PI * i / sides), 0));
    poly.Close();
    BRepBuilderAPI_MakeFace f(poly.Wire(), Standard_True);
    return BRepPrimAPI_MakePrism(f.Face(), gp_Vec(0, 0, h)).Shape();
}

static void s4() {
    std::printf("== S4 timing\n");
    for (int sides : {198, 398}) {
        TopoDS_Shape p = prism(sides, 100, 20);
        std::printf("prism with %d faces:\n", count(p, TopAbs_FACE));
        const int top = faceWhere(p, 0, 0, 1);
        Frame f = frameForFace(p, top);
        auto t0 = std::chrono::steady_clock::now();
        cut("pocket 10x10 d5", p, polyTool(f, {{-5, -5}, {5, -5}, {5, 5}, {-5, 5}}, 1e-3, 5 + 1e-3));
        std::printf("   pocket total %.1f ms\n", ms(t0));
        t0 = std::chrono::steady_clock::now();
        try {
            BRepOffsetAPI_DraftAngle da(p);
            gp_Dir pull(0, 0, 1);
            gp_Pln neutral(gp_Pnt(0, 0, 0), pull);
            TopTools_IndexedMapOfShape fs;
            TopExp::MapShapes(p, TopAbs_FACE, fs);
            int added = 0;
            for (int i = 1; i <= fs.Extent() && added < 64; ++i) {
                BRepAdaptor_Surface sa(TopoDS::Face(fs(i)));
                if (std::abs(sa.Plane().Axis().Direction().Dot(pull)) > 0.5) continue;
                da.Add(TopoDS::Face(fs(i)), pull, 3 * M_PI / 180, neutral);
                if (!da.AddDone()) break;
                ++added;
            }
            da.Build();
            std::printf("   draft %d faces: IsDone=%d %.1f ms\n", added, da.IsDone() ? 1 : 0, ms(t0));
            if (da.IsDone()) describe("draft big", da.Shape(), ms(t0));
        } catch (const Standard_Failure& e) { std::printf("   draft THREW %s\n", e.GetMessageString()); }
        t0 = std::chrono::steady_clock::now();
        try {
            BRepOffset_MakeOffset mo;
            mo.Initialize(p, 0.0, Precision::Confusion(), BRepOffset_Skin, Standard_True, Standard_False, GeomAbs_Intersection, Standard_False);
            mo.SetOffsetOnFace(faceAt(p, top), 2.0);
            mo.MakeOffsetShape();
            std::printf("   offset-on-face IsDone=%d %.1f ms\n", mo.IsDone() ? 1 : 0, ms(t0));
            if (mo.IsDone()) describe("offset big", mo.Shape(), ms(t0));
        } catch (const Standard_Failure& e) { std::printf("   offset THREW %s\n", e.GetMessageString()); }
    }
}


static void s5() {
    std::printf("== S5 supplementary\n");
    TopoDS_Shape box = BRepPrimAPI_MakeBox(40, 30, 20).Shape();
    // draft: face-level history and status on many faces
    {
        BRepOffsetAPI_DraftAngle da(box);
        gp_Dir pull(0, 0, 1);
        gp_Pln neutral(gp_Pnt(0, 0, 0), pull);
        TopTools_IndexedMapOfShape fs;
        TopExp::MapShapes(box, TopAbs_FACE, fs);
        for (int i = 1; i <= fs.Extent(); ++i) {
            BRepAdaptor_Surface sa(TopoDS::Face(fs(i)));
            if (std::abs(sa.Plane().Axis().Direction().Dot(pull)) > 0.5) continue;
            da.Add(TopoDS::Face(fs(i)), pull, 5 * M_PI / 180, neutral);
        }
        da.Build();
        TopTools_IndexedMapOfShape of;
        TopExp::MapShapes(da.Shape(), TopAbs_FACE, of);
        int modified = 0, identical = 0;
        for (int i = 1; i <= fs.Extent(); ++i) {
            if (of.FindIndex(fs(i)) > 0) ++identical;
            else if (!da.Modified(fs(i)).IsEmpty()) ++modified;
        }
        std::printf("draft face history: faces=%d identical=%d modified=%d\n", fs.Extent(), identical, modified);
        // reversed pull direction: sign flips?
        BRepOffsetAPI_DraftAngle db(box);
        gp_Dir pull2(0, 0, -1);
        gp_Pln neutral2(gp_Pnt(0, 0, 20), pull2);
        for (int i = 1; i <= fs.Extent(); ++i) {
            BRepAdaptor_Surface sa(TopoDS::Face(fs(i)));
            if (std::abs(sa.Plane().Axis().Direction().Dot(pull2)) > 0.5) continue;
            db.Add(TopoDS::Face(fs(i)), pull2, 5 * M_PI / 180, neutral2);
        }
        db.Build();
        if (db.IsDone()) describe("draft pull=-Z neutral z=20 +5", db.Shape(), 0);
        // neutral plane through middle
        BRepOffsetAPI_DraftAngle dc(box);
        gp_Pln neutral3(gp_Pnt(0, 0, 10), pull);
        for (int i = 1; i <= fs.Extent(); ++i) {
            BRepAdaptor_Surface sa(TopoDS::Face(fs(i)));
            if (std::abs(sa.Plane().Axis().Direction().Dot(pull)) > 0.5) continue;
            dc.Add(TopoDS::Face(fs(i)), pull, 5 * M_PI / 180, neutral3);
        }
        dc.Build();
        if (dc.IsDone()) describe("draft neutral z=10 +5", dc.Shape(), 0);
        // single face
        BRepOffsetAPI_DraftAngle dd(box);
        dd.Add(faceAt(box, faceWhere(box, 1, 0, 0)), pull, 5 * M_PI / 180, neutral);
        std::printf("single face +X: AddDone=%d status=%d\n", dd.AddDone() ? 1 : 0, static_cast<int>(dd.Status()));
        dd.Build();
        if (dd.IsDone()) describe("draft single +X face", dd.Shape(), 0);
    }
    // draft on a 12/24-gon prism with all sides
    for (int sides : {12, 24, 48, 198}) {
        TopoDS_Shape p = prism(sides, 100, 20);
        BRepOffsetAPI_DraftAngle da(p);
        gp_Dir pull(0, 0, 1);
        gp_Pln neutral(gp_Pnt(0, 0, 0), pull);
        TopTools_IndexedMapOfShape fs;
        TopExp::MapShapes(p, TopAbs_FACE, fs);
        int added = 0;
        bool ok = true;
        auto t0 = std::chrono::steady_clock::now();
        for (int i = 1; i <= fs.Extent() && added < 64; ++i) {
            BRepAdaptor_Surface sa(TopoDS::Face(fs(i)));
            if (std::abs(sa.Plane().Axis().Direction().Dot(pull)) > 0.5) continue;
            da.Add(TopoDS::Face(fs(i)), pull, 3 * M_PI / 180, neutral);
            if (!da.AddDone()) { ok = false; std::printf("   %d-gon: AddDone false after %d faces status=%d\n", sides, added, static_cast<int>(da.Status())); break; }
            ++added;
        }
        if (ok) { da.Build(); std::printf("   %d-gon: %d faces drafted IsDone=%d %.1f ms\n", sides, added, da.IsDone() ? 1 : 0, ms(t0)); }
    }
    // C1: two faces, determinism, big distance
    {
        const int top = faceWhere(box, 0, 0, 1), px = faceWhere(box, 1, 0, 0);
        for (int rep = 0; rep < 3; ++rep) {
            BRepOffset_MakeOffset mo;
            mo.Initialize(box, 0.0, Precision::Confusion(), BRepOffset_Skin, Standard_True, Standard_False, GeomAbs_Intersection, Standard_False);
            mo.SetOffsetOnFace(faceAt(box, top), 2.0);
            mo.SetOffsetOnFace(faceAt(box, px), 3.0);
            mo.MakeOffsetShape();
            if (mo.IsDone()) describe("C1 top+2 and +X+3", mo.Shape(), 0);
            // history through the offset algorithm
            if (rep == 0 && mo.IsDone()) {
                TopTools_IndexedMapOfShape fs, oe;
                TopExp::MapShapes(box, TopAbs_FACE, fs);
                TopExp::MapShapes(mo.Shape(), TopAbs_FACE, oe);
                int ident = 0;
                for (int i = 1; i <= fs.Extent(); ++i) if (oe.FindIndex(fs(i)) > 0) ++ident;
                std::printf("   offset: faces identical by identity=%d of %d (identity only; Modified/Generated/IsDeleted are measured by --g3-naming)\n", ident, fs.Extent());
            }
        }
        BRepOffset_MakeOffset mo;
        mo.Initialize(box, 0.0, Precision::Confusion(), BRepOffset_Skin, Standard_True, Standard_False, GeomAbs_Intersection, Standard_False);
        mo.SetOffsetOnFace(faceAt(box, top), 1000.0);
        try {
            mo.MakeOffsetShape();
            std::printf("C1 d=1000: IsDone=%d\n", mo.IsDone() ? 1 : 0);
            if (mo.IsDone()) describe("C1 d=1000", mo.Shape(), 0);
        } catch (const Standard_Failure& e) { std::printf("C1 d=1000 THREW %s\n", e.GetMessageString()); }
        // cylinder side offset
        TopoDS_Shape cyl = BRepPrimAPI_MakeCylinder(10, 20).Shape();
        TopTools_IndexedMapOfShape cf;
        TopExp::MapShapes(cyl, TopAbs_FACE, cf);
        for (int i = 1; i <= cf.Extent(); ++i) {
            BRepAdaptor_Surface sa(TopoDS::Face(cf(i)));
            if (sa.GetType() != GeomAbs_Plane) continue;
            BRepOffset_MakeOffset m2;
            m2.Initialize(cyl, 0.0, Precision::Confusion(), BRepOffset_Skin, Standard_True, Standard_False, GeomAbs_Intersection, Standard_False);
            m2.SetOffsetOnFace(TopoDS::Face(cf(i)), 2.0);
            m2.MakeOffsetShape();
            if (m2.IsDone()) describe("C1 cylinder plane face +2", m2.Shape(), 0); else std::printf("C1 cylinder face %d not done\n", i);
        }
    }
}


// ------------------------------------------------------------------------------------------
// --g3-naming (ADR-0109): pocket wall/corner/floor provenance, DraftAngle::ModifiedShape and BRepOffset_MakeOffset history.
// ------------------------------------------------------------------------------------------
static std::string pt(const gp_Pnt& p) {
    char b[96];
    auto z = [](double v) { return std::abs(v) < 5e-7 ? 0.0 : v; };
    std::snprintf(b, sizeof b, "(%.6g,%.6g,%.6g)", z(p.X()), z(p.Y()), z(p.Z()));
    return b;
}
static std::string edgeText(const TopoDS_Shape& s) {
    const TopoDS_Edge e = TopoDS::Edge(s);
    BRepAdaptor_Curve c(e);
    const double a = c.FirstParameter(), z = c.LastParameter();
    return pt(c.Value(a)) + "-" + pt(c.Value((a + z) / 2)) + "-" + pt(c.Value(z));
}
static TopTools_IndexedMapOfShape mapOf(const TopoDS_Shape& s, TopAbs_ShapeEnum t) {
    TopTools_IndexedMapOfShape m;
    TopExp::MapShapes(s, t, m);
    return m;
}
static TopoDS_Shape firstSolid(const TopoDS_Shape& s) {
    TopExp_Explorer ex(s, TopAbs_SOLID);
    return ex.More() ? ex.Current() : s;
}
static void addUnique(std::vector<int>& v, int i) {
    for (int k : v) if (k == i) return;
    v.push_back(i);
}
/** Images of `edge` in the result edge map: itself by identity plus maker.Modified. */
static std::vector<int> imagesOf(BRepBuilderAPI_MakeShape& mk, const TopoDS_Shape& edge, const TopTools_IndexedMapOfShape& res) {
    std::vector<int> out;
    if (res.FindIndex(edge) > 0) addUnique(out, res.FindIndex(edge));
    for (TopTools_ListIteratorOfListOfShape it(mk.Modified(edge)); it.More(); it.Next())
        if (it.Value().ShapeType() == TopAbs_EDGE && res.FindIndex(it.Value()) > 0) addUnique(out, res.FindIndex(it.Value()));
    return out;
}
static void printImages(const char* label, size_t i, const std::vector<int>& idx, const TopTools_IndexedMapOfShape& res) {
    std::printf("   %s[%zu]: %zu edge(s)", label, i, idx.size());
    for (int k : idx) std::printf(" %s", edgeText(res(k)).c_str());
    std::printf("\n");
}

static void pocketCase(const char* label, const TopoDS_Shape& body, const std::vector<std::pair<double, double>>& pts, double circleD,
                       double centreU, double centreV, double depth, bool through, bool print) {
    const Frame f = frameForFace(body, faceWhere(body, 0, 0, 1));
    const double margin = 0.06, length = through ? 20 + 2 * margin : depth + margin;
    std::vector<TopoDS_Shape> vs, es;
    TopoDS_Face face;
    bool added = true;
    TopoDS_Wire wire;
    if (circleD > 0) {
        gp_Circ c(gp_Ax2(at(f, centreU, centreV, margin), f.n), circleD / 2.0);
        BRepBuilderAPI_MakeEdge e(c);
        es.push_back(e.Edge());
        wire = BRepBuilderAPI_MakeWire(e.Edge()).Wire();
    } else {
        BRepBuilderAPI_MakePolygon poly;
        for (size_t i = 0; i < pts.size(); ++i) {
            poly.Add(at(f, pts[i].first, pts[i].second, margin));
            if (i > 0) { added = added && poly.Added(); es.push_back(poly.Edge()); }
            vs.push_back(i == 0 ? poly.FirstVertex() : poly.LastVertex());
        }
        poly.Close();
        es.push_back(poly.Edge());
        wire = poly.Wire();
    }
    face = BRepBuilderAPI_MakeFace(wire, Standard_True).Face();
    const TopTools_IndexedMapOfShape faceEdges = mapOf(face, TopAbs_EDGE), faceVerts = mapOf(face, TopAbs_VERTEX);
    int sharedE = 0, sharedV = 0;
    for (auto& e : es) sharedE += faceEdges.Contains(e) ? 1 : 0;
    for (auto& v : vs) sharedV += faceVerts.Contains(v) ? 1 : 0;
    BRepPrimAPI_MakePrism prism(face, gp_Vec(f.n) * -length);
    prism.Build();
    BRepAlgoAPI_Cut c(body, prism.Shape());
    const TopoDS_Shape res = firstSolid(c.Shape());
    const TopTools_IndexedMapOfShape re = mapOf(res, TopAbs_EDGE);
    // unnamed rebuild of the same tool (PG6)
    TopoDS_Face face2;
    if (circleD > 0) {
        face2 = BRepBuilderAPI_MakeFace(BRepBuilderAPI_MakeWire(BRepBuilderAPI_MakeEdge(gp_Circ(gp_Ax2(at(f, centreU, centreV, margin), f.n), circleD / 2.0)).Edge()).Wire(), Standard_True).Face();
    } else {
        BRepBuilderAPI_MakePolygon poly;
        for (auto& p : pts) poly.Add(at(f, p.first, p.second, margin));
        poly.Close();
        face2 = BRepBuilderAPI_MakeFace(poly.Wire(), Standard_True).Face();
    }
    BRepAlgoAPI_Cut c2(body, BRepPrimAPI_MakePrism(face2, gp_Vec(f.n) * -length).Shape());
    const TopoDS_Shape res2 = firstSolid(c2.Shape());
    std::printf("[%s] added=%d edgesRecorded=%zu sharedEdges=%d sharedVerts=%d/%zu V=%.6f F=%d E=%d valid=%d\n", label, added ? 1 : 0,
                es.size(), sharedE, sharedV, vs.size(), volume(res), count(res, TopAbs_FACE), re.Extent(), BRepCheck_Analyzer(res).IsValid() ? 1 : 0);
    const TopTools_IndexedMapOfShape re2 = mapOf(res2, TopAbs_EDGE);
    bool same = re2.Extent() == re.Extent() && volume(res2) == volume(res) && count(res2, TopAbs_FACE) == count(res, TopAbs_FACE);
    for (int i = 1; same && i <= re.Extent(); ++i) same = edgeText(re(i)) == edgeText(re2(i));
    std::printf("   PG6 recorded == unrecorded: %d\n", same ? 1 : 0);

    // prism provenance counts and the images in the cut result
    auto genOne = [&](const TopoDS_Shape& s, TopAbs_ShapeEnum t, TopoDS_Shape& out) {
        int n = 0;
        for (TopTools_ListIteratorOfListOfShape it(prism.Generated(s)); it.More(); it.Next())
            if (it.Value().ShapeType() == t) { out = it.Value(); ++n; }
        return n;
    };
    int badV = 0, badE = 0, badL = 0;
    for (size_t i = 0; i < vs.size(); ++i) {
        TopoDS_Shape lateral;
        if (genOne(vs[i], TopAbs_EDGE, lateral) != 1) { ++badV; continue; }
        if (print) printImages("PG2 corner", i, imagesOf(c, lateral, re), re);
    }
    for (size_t i = 0; i < es.size(); ++i) {
        TopoDS_Shape lateral;
        if (genOne(es[i], TopAbs_FACE, lateral) != 1) { ++badE; continue; }
        std::vector<int> section;
        for (TopTools_ListIteratorOfListOfShape it(c.Generated(lateral)); it.More(); it.Next())
            if (it.Value().ShapeType() == TopAbs_EDGE && re.FindIndex(it.Value()) > 0) addUnique(section, re.FindIndex(it.Value()));
        if (print) printImages("PG3 section", i, section, re);
        const TopoDS_Shape last = prism.LastShape(es[i]);
        if (last.IsNull() || last.ShapeType() != TopAbs_EDGE) { ++badL; continue; }
        if (print) printImages("PG4 floor", i, imagesOf(c, last, re), re);
    }
    std::printf("   PG1 corners=%zu badGeneratedVertex=%d profileEdges=%zu badGeneratedEdge=%d badLastShape=%d\n", vs.size(), badV, es.size(), badE, badL);
}

/** Verdict over all input edges: images must be edges of the result, injective; prints positions when `print`. */
static void verdict(const char* label, const TopoDS_Shape& in, const std::vector<std::vector<int>>& images,
                    const TopTools_IndexedMapOfShape& res, bool print) {
    const TopTools_IndexedMapOfShape ie = mapOf(in, TopAbs_EDGE);
    std::vector<int> uses(res.Extent() + 1, 0);
    int one = 0, none = 0, many = 0, dup = 0;
    for (int i = 0; i < ie.Extent(); ++i) {
        if (images[i].size() == 1) { ++one; ++uses[images[i][0]]; }
        else if (images[i].empty()) ++none;
        else ++many;
    }
    for (int u : uses) if (u > 1) ++dup;
    std::printf("   %s: in=%d out=%d one=%d none=%d many=%d nonInjectiveImages=%d\n", label, ie.Extent(), res.Extent(), one, none, many, dup);
    if (!print) return;
    for (int i = 0; i < ie.Extent(); ++i) {
        std::printf("      e%-2d %s ->", i, edgeText(ie(i + 1)).c_str());
        for (int k : images[i]) std::printf(" %s%s", edgeText(res(k)).c_str(), BRep_Tool::IsClosed(TopoDS::Edge(res(k))) ? " closed" : "");
        std::printf("\n");
    }
}

static void draftCase(const char* label, const TopoDS_Shape& in, const std::vector<int>& faces, double neutralZ, bool print) {
    BRepOffsetAPI_DraftAngle da(in);
    const gp_Dir pull(0, 0, 1);
    const gp_Pln neutral(gp_Pnt(0, 0, neutralZ), pull);
    for (int i : faces) {
        da.Add(faceAt(in, i), pull, 5 * M_PI / 180, neutral);
        if (!da.AddDone()) { std::printf("[%s] AddDone false\n", label); return; }
    }
    da.Build();
    if (!da.IsDone()) { std::printf("[%s] not done\n", label); return; }
    const TopoDS_Shape res = firstSolid(da.Shape());
    const TopTools_IndexedMapOfShape re = mapOf(res, TopAbs_EDGE), ie = mapOf(in, TopAbs_EDGE);
    std::vector<std::vector<int>> images(ie.Extent());
    int threw = 0, notEdge = 0, notInResult = 0, mod = 0, gen = 0;
    auto t0 = std::chrono::steady_clock::now();
    for (int i = 1; i <= ie.Extent(); ++i) {
        try {
            const TopoDS_Shape m = da.ModifiedShape(ie(i));
            if (m.IsNull() || m.ShapeType() != TopAbs_EDGE) ++notEdge;
            else if (re.FindIndex(m) <= 0) ++notInResult;
            else images[i - 1].push_back(re.FindIndex(m));
        } catch (const Standard_Failure&) { ++threw; }
    }
    const double elapsed = ms(t0);
    for (int i = 1; i <= ie.Extent(); ++i) {
        mod += da.Modified(ie(i)).Extent();
        gen += da.Generated(ie(i)).Extent();
    }
    std::printf("[%s] V=%.6f F=%d valid=%d ModifiedShape threw=%d notEdge=%d notInResult=%d | Modified=%d Generated=%d (%.2f ms)\n", label,
                volume(res), count(res, TopAbs_FACE), BRepCheck_Analyzer(res).IsValid() ? 1 : 0, threw, notEdge, notInResult, mod, gen, elapsed);
    verdict("DG1 ModifiedShape", in, images, re, print);
}

static void offsetCase(const char* label, const TopoDS_Shape& in, const std::vector<std::pair<int, double>>& faces, bool print) {
    BRepOffset_MakeOffset mo;
    mo.Initialize(in, 0.0, Precision::Confusion(), BRepOffset_Skin, Standard_True, Standard_False, GeomAbs_Intersection, Standard_False);
    for (auto& f : faces) mo.SetOffsetOnFace(faceAt(in, f.first), f.second);
    mo.MakeOffsetShape();
    if (!mo.IsDone()) { std::printf("[%s] not done\n", label); return; }
    const TopoDS_Shape res = firstSolid(mo.Shape());
    const TopTools_IndexedMapOfShape re = mapOf(res, TopAbs_EDGE), ie = mapOf(in, TopAbs_EDGE);
    std::vector<std::vector<int>> images(ie.Extent());
    int identity = 0, mod = 0, gen = 0, del = 0, threw = 0;
    auto t0 = std::chrono::steady_clock::now();
    for (int i = 1; i <= ie.Extent(); ++i) {
        try {
            const TopoDS_Shape& e = ie(i);
            if (re.FindIndex(e) > 0) { ++identity; addUnique(images[i - 1], re.FindIndex(e)); }
            for (TopTools_ListIteratorOfListOfShape it(mo.Modified(e)); it.More(); it.Next()) {
                ++mod;
                if (it.Value().ShapeType() == TopAbs_EDGE && re.FindIndex(it.Value()) > 0) addUnique(images[i - 1], re.FindIndex(it.Value()));
            }
            for (TopTools_ListIteratorOfListOfShape it(mo.Generated(e)); it.More(); it.Next()) {
                ++gen;
                if (it.Value().ShapeType() == TopAbs_EDGE && re.FindIndex(it.Value()) > 0) addUnique(images[i - 1], re.FindIndex(it.Value()));
            }
            if (mo.IsDeleted(e)) ++del;
        } catch (const Standard_Failure&) { ++threw; }
    }
    std::printf("[%s] V=%.6f F=%d valid=%d identity=%d Modified=%d Generated=%d IsDeleted=%d threw=%d (%.2f ms)\n", label, volume(res),
                count(res, TopAbs_FACE), BRepCheck_Analyzer(res).IsValid() ? 1 : 0, identity, mod, gen, del, threw, ms(t0));
    verdict("TG1 Modified+Generated+identity", in, images, re, print);
}

static std::vector<int> sideFaces(const TopoDS_Shape& s) {
    std::vector<int> out;
    const TopTools_IndexedMapOfShape fs = mapOf(s, TopAbs_FACE);
    for (int i = 1; i <= fs.Extent(); ++i) {
        BRepAdaptor_Surface sa(TopoDS::Face(fs(i)));
        if (sa.GetType() == GeomAbs_Plane && std::abs(sa.Plane().Axis().Direction().Z()) < 0.5) out.push_back(i);
    }
    return out;
}
static TopoDS_Shape ngon(int sides, double r, double h) {
    BRepBuilderAPI_MakePolygon p;
    for (int i = 0; i < sides; ++i) p.Add(gp_Pnt(r * std::cos(2 * M_PI * i / sides), r * std::sin(2 * M_PI * i / sides), 0));
    p.Close();
    return BRepPrimAPI_MakePrism(BRepBuilderAPI_MakeFace(p.Wire(), Standard_True).Face(), gp_Vec(0, 0, h)).Shape();
}

static void g3() {
    std::printf("== G3 naming (OCCT %s)\n", OCC_VERSION_COMPLETE);
    const TopoDS_Shape box = BRepPrimAPI_MakeBox(40, 30, 20).Shape();
    const std::vector<std::pair<double, double>> sq = {{-5, -5}, {5, -5}, {5, 5}, {-5, 5}};
    const std::vector<std::pair<double, double>> hexCcw = {{-8, -4}, {0, -8}, {8, -4}, {8, 4}, {0, 8}, {-8, 4}};
    const std::vector<std::pair<double, double>> ell = {{-8, -8}, {8, -8}, {8, 0}, {0, 0}, {0, 8}, {-8, 8}};
    std::vector<std::pair<double, double>> cw(ell.rbegin(), ell.rend());
    for (bool through : {false, true}) {
        const char* m = through ? "through" : "blind";
        pocketCase((std::string("rect ") + m).c_str(), box, sq, 0, 0, 0, 5, through, true);
        pocketCase((std::string("hexagon ccw ") + m).c_str(), box, hexCcw, 0, 0, 0, 5, through, false);
        pocketCase((std::string("L ccw ") + m).c_str(), box, ell, 0, 0, 0, 5, through, true);
        pocketCase((std::string("L cw ") + m).c_str(), box, cw, 0, 0, 0, 5, through, true);
        pocketCase((std::string("circle d8 ") + m).c_str(), box, {}, 8, 0, 0, 5, through, true);
    }
    const TopoDS_Shape stepped = firstSolid(BRepAlgoAPI_Cut(box, BRepPrimAPI_MakeBox(gp_Pnt(20, 0, 0), gp_Pnt(40, 30, 5)).Shape()).Shape());
    {
        // PG5: the top face centroid of the stepped body is still (20,15,20)
        pocketCase("PG5 stepped through", stepped, sq, 0, 0, 0, 5, true, true);
    }
    const std::vector<int> sides = sideFaces(box);
    draftCase("draft 4 sides +5 neutral z=0", box, sides, 0, true);
    draftCase("draft single +X +5 neutral z=0", box, {faceWhere(box, 1, 0, 0)}, 0, true);
    draftCase("draft 4 sides +5 neutral z=10", box, sides, 10, true);
    for (int n : {12, 48, 198}) {
        const TopoDS_Shape p = ngon(n, 100, 20);
        std::vector<int> s = sideFaces(p);
        if (s.size() > 64) s.resize(64);
        if (n == 198) s.resize(1);
        draftCase(("draft " + std::to_string(n) + "-gon").c_str(), p, s, 0, false);
    }
    const int top = faceWhere(box, 0, 0, 1), px = faceWhere(box, 1, 0, 0);
    offsetCase("offset top +2", box, {{top, 2}}, true);
    offsetCase("offset top +2 and +X +3", box, {{top, 2}, {px, 3}}, true);
    const TopoDS_Shape cyl = BRepPrimAPI_MakeCylinder(10, 20).Shape();
    offsetCase("offset cylinder end +2", cyl, {{faceWhere(cyl, 0, 0, 1), 2}}, true);
    offsetCase("offset stepped step-face +2", stepped, {{faceWhere(stepped, 0, 0, 1), 2}}, false);
    for (int n : {198, 398}) {
        const TopoDS_Shape p = ngon(n, 100, 20);
        offsetCase(("offset " + std::to_string(n) + "-gon top +2").c_str(), p, {{faceWhere(p, 0, 0, 1), 2}}, false);
    }
}


// ---------------- Welle G5a (ADR-0111): rotated and open pockets ----------------
static std::vector<std::pair<double, double>> rotSquare(double side, double deg, double u = 0, double v = 0) {
    const double h = side / 2, c = std::cos(deg * M_PI / 180), s = std::sin(deg * M_PI / 180);
    std::vector<std::pair<double, double>> out;
    for (auto& p : std::vector<std::pair<double, double>>{{-h, -h}, {h, -h}, {h, h}, {-h, h}})
        out.push_back({u + c * p.first - s * p.second, v + s * p.first + c * p.second});
    return out;
}
static std::vector<std::pair<double, double>> rectAt(double u, double v, double w, double l) {
    return {{u - w / 2, v - l / 2}, {u + w / 2, v - l / 2}, {u + w / 2, v + l / 2}, {u - w / 2, v + l / 2}};
}
// An open (or inside) pocket on face `fi`: pts empty means a circle of diameter d at (cu, cv). Prints everything.
static void openCase(const char* label, const TopoDS_Shape& body, int fi, const std::vector<std::pair<double, double>>& pts, double d,
                     double cu, double cv, double depth, bool through, bool names) {
    try {
        const Frame f = frameForFace(body, fi);
        const TopoDS_Face target = faceAt(body, fi);
        const double margin = 0.05;
        std::vector<TopoDS_Shape> vs, es;
        auto profile = [&](double w, bool record) -> TopoDS_Face {
            if (pts.empty()) {
                BRepBuilderAPI_MakeEdge e(gp_Circ(gp_Ax2(at(f, cu, cv, w), f.n), d / 2));
                if (record) es.push_back(e.Edge());
                return BRepBuilderAPI_MakeFace(BRepBuilderAPI_MakeWire(e.Edge()).Wire(), Standard_True).Face();
            }
            BRepBuilderAPI_MakePolygon poly;
            for (size_t i = 0; i < pts.size(); ++i) {
                poly.Add(at(f, pts[i].first, pts[i].second, w));
                if (!record) continue;
                if (i > 0) es.push_back(poly.Edge());
                vs.push_back(i == 0 ? poly.FirstVertex() : poly.LastVertex());
            }
            poly.Close();
            if (record) es.push_back(poly.Edge());
            return BRepBuilderAPI_MakeFace(poly.Wire(), Standard_True).Face();
        };
        auto t0 = std::chrono::steady_clock::now();
        const TopoDS_Face probe = profile(0, false);
        GProp_GProps pa, ca;
        BRepGProp::SurfaceProperties(probe, pa);
        BRepAlgoAPI_Common common(probe, target);
        BRepGProp::SurfaceProperties(common.Shape(), ca);
        TopoDS_Compound rim;
        BRep_Builder bb;
        bb.MakeCompound(rim);
        for (TopExp_Explorer ex(target, TopAbs_WIRE); ex.More(); ex.Next()) bb.Add(rim, ex.Current());
        TopExp_Explorer pw(probe, TopAbs_WIRE);
        BRepAlgoAPI_Section sec(pw.Current(), rim);
        std::printf("[%s] profileArea=%.9g commonArea=%.9g sectionDone=%d sectionEdges=%d sectionVerts=%d:", label, pa.Mass(), ca.Mass(),
                    sec.IsDone() ? 1 : 0, count(sec.Shape(), TopAbs_EDGE), count(sec.Shape(), TopAbs_VERTEX));
        const TopTools_IndexedMapOfShape sv = mapOf(sec.Shape(), TopAbs_VERTEX);
        for (int i = 1; i <= sv.Extent(); ++i) {
            const gp_Pnt p = BRep_Tool::Pnt(TopoDS::Vertex(sv(i)));
            std::printf(" (%.9g,%.9g,%.9g)", p.X(), p.Y(), p.Z());
        }
        std::printf("\n");
        const double length = through ? 100 : depth + margin;
        BRepAlgoAPI_Cut outside(probe, target);
        double outVol = 0;
        if (count(outside.Shape(), TopAbs_FACE) > 0) {
            BRepBuilderAPI_Transform up(outside.Shape(), [&] { gp_Trsf t; t.SetTranslation(gp_Vec(f.n) * margin); return t; }(), Standard_True);
            BRepPrimAPI_MakePrism op(up.Shape(), gp_Vec(f.n) * -length);
            BRepAlgoAPI_Common oc(op.Shape(), body);
            outVol = volume(oc.Shape());
        }
        std::printf("   outsideFaces=%d outsideMaterialVolume=%.9g (checks %.1f ms)\n", count(outside.Shape(), TopAbs_FACE), outVol, ms(t0));
        const TopoDS_Face tool = profile(margin, true);
        BRepPrimAPI_MakePrism prism(tool, gp_Vec(f.n) * -length);
        auto t1 = std::chrono::steady_clock::now();
        BRepAlgoAPI_Cut c(body, prism.Shape());
        if (!c.IsDone()) { std::printf("   cut not done\n"); return; }
        describe(label, c.Shape(), ms(t1));
        std::printf("   removed=%.9g\n", volume(body) - volume(c.Shape()));
        edgeHistory(label, c, body, c.Shape());
        if (!names) return;
        const TopoDS_Shape res = explore(c.Shape(), TopAbs_SOLID) == 1 ? firstSolid(c.Shape()) : c.Shape();
        const TopTools_IndexedMapOfShape re = mapOf(res, TopAbs_EDGE), ie = mapOf(body, TopAbs_EDGE);
        for (int i = 1; i <= ie.Extent(); ++i) {
            const std::vector<int> im = imagesOf(c, ie(i), re);
            if (im.size() == 1 && re(im[0]).IsSame(ie(i))) continue;
            printImages("changed input edge", i - 1, im, re);
        }
        for (size_t i = 0; i < vs.size(); ++i)
            for (TopTools_ListIteratorOfListOfShape it(prism.Generated(vs[i])); it.More(); it.Next())
                if (it.Value().ShapeType() == TopAbs_EDGE) printImages("OG8 corner", i, imagesOf(c, it.Value(), re), re);
        for (size_t i = 0; i < es.size(); ++i) {
            std::vector<int> section;
            for (TopTools_ListIteratorOfListOfShape it(prism.Generated(es[i])); it.More(); it.Next())
                if (it.Value().ShapeType() == TopAbs_FACE)
                    for (TopTools_ListIteratorOfListOfShape s(c.Generated(it.Value())); s.More(); s.Next())
                        if (re.FindIndex(s.Value()) > 0) addUnique(section, re.FindIndex(s.Value()));
            printImages("OG8 section of wall", i, section, re);
            const TopoDS_Shape last = prism.LastShape(es[i]);
            if (!through && !last.IsNull() && last.ShapeType() == TopAbs_EDGE) printImages("OG8 floor of wall", i, imagesOf(c, last, re), re);
        }
    } catch (const Standard_Failure& e) {
        std::printf("[%s] THREW %s\n", label, e.GetMessageString());
    }
}

static void g5a(const std::string& only) {
    const TopoDS_Shape box = BRepPrimAPI_MakeBox(40, 30, 20).Shape();
    const int top = faceWhere(box, 0, 0, 1);
    if (!only.empty()) {
        // OG6: tiny overshoot beyond the rim (u = 20) or tiny remainder next to it; one process per case.
        const double eps = std::stod(only.substr(only.find(':') + 1));
        if (only.rfind("over:", 0) == 0) openCase(only.c_str(), box, top, rectAt(15 + eps / 2, 0, 10 + eps, 10), 0, 0, 0, 5, false, false);
        else openCase(only.c_str(), box, top, rectAt((12 + 20 - eps) / 2 - 0, 0, 8 - eps, 40), 0, 0, 0, 5, false, false);
        return;
    }
    std::printf("== G5a (OCCT %s)\n", OCC_VERSION_COMPLETE);
    for (double deg : {30.0, 45.0, 90.0}) pocketCase(("RG1 square10 rot " + std::to_string(static_cast<int>(deg))).c_str(), box, rotSquare(10, deg), 0, 0, 0, 5, false, deg == 45);
    openCase("RG2 square20 rot45", box, top, rotSquare(20, 45), 0, 0, 0, 5, false, false);
    openCase("RG2 square22 rot45", box, top, rotSquare(22, 45), 0, 0, 0, 5, false, false);
    openCase("OG1 one side", box, top, rectAt(17.5, 0, 10, 10), 0, 0, 0, 5, false, true);
    openCase("OG1 through", box, top, rectAt(17.5, 0, 10, 10), 0, 0, 0, 5, true, true);
    openCase("OG2 slot blind", box, top, rectAt(0, 0, 10, 40), 0, 0, 0, 5, false, true);
    openCase("OG2 slot through", box, top, rectAt(0, 0, 10, 40), 0, 0, 0, 5, true, false);
    openCase("OG3 half circle", box, top, {}, 10, 20, 0, 5, false, true);
    const TopoDS_Shape stepped = firstSolid(BRepAlgoAPI_Cut(box, BRepPrimAPI_MakeBox(gp_Pnt(20, 0, 15), gp_Pnt(40, 30, 20)).Shape()).Shape());
    int stepFace = 0;
    for (int i = 1; i <= count(stepped, TopAbs_FACE); ++i) {
        GProp_GProps p;
        BRepGProp::SurfaceProperties(faceAt(stepped, i), p);
        if (std::abs(p.CentreOfMass().Z() - 15) < 1e-6 && std::abs(p.CentreOfMass().X() - 30) < 1e-6) stepFace = i;
    }
    openCase("OG4 under the high part", stepped, stepFace, rectAt(-10, 0, 10, 10), 0, 0, 0, 5, false, false);
    openCase("OG5 collinear partial", box, top, {{15, -5}, {20, -5}, {20, 5}, {25, 5}, {25, 10}, {15, 10}}, 0, 0, 0, 5, false, false);
    openCase("OG5 point on rim", box, top, {{15, -5}, {20, 0}, {25, 5}, {15, 5}}, 0, 0, 0, 5, false, false);
    openCase("OG5 through a face corner", box, top, {{15, 10}, {25, 20}, {15, 20}}, 0, 0, 0, 5, false, false);
    openCase("OG5 circle tangent inside", box, top, {}, 10, 15, 0, 5, false, false);
    openCase("OG5 circle tangent outside", box, top, {}, 10, 25, 0, 5, false, false);
    openCase("OG5 circle crossing+tangent", box, top, {}, 10, 17, 10, 5, false, false);
    openCase("OG5 midpoint on rim (crossing)", box, top, rectAt(20, 0, 10, 10), 0, 0, 0, 5, false, false);
    for (int n : {198, 398}) {
        const TopoDS_Shape p = ngon(n, 100, 20);
        openCase(("timing " + std::to_string(n) + "-gon").c_str(), p, faceWhere(p, 0, 0, 1), rectAt(100, 0, 20, 10), 0, 0, 0, 5, false, false);
    }
}

// ---------------- Welle G5b (ADR-0112): draft of curved faces and inward offset ("recess") ----------------
static void full(const std::string& label, const TopoDS_Shape& res, double opMs) {
    auto t0 = std::chrono::steady_clock::now();
    const bool valid = BRepCheck_Analyzer(res).IsValid();
    const double tc = ms(t0);
    t0 = std::chrono::steady_clock::now();
    const bool noSelf = BRepAlgoAPI_Check(res, Standard_True, Standard_True).IsValid();
    const double ta = ms(t0);
    Bnd_Box b;
    BRepBndLib::AddOptimal(res, b, Standard_False, Standard_False);
    double x0 = 0, y0 = 0, z0 = 0, x1 = 0, y1 = 0, z1 = 0;
    if (!b.IsVoid()) b.Get(x0, y0, z0, x1, y1, z1);
    std::printf("[%s] V=%.7f F=%d solids=%d shells=%d check=%d(%.1fms) boolCheck=%d(%.1fms) op=%.1fms bbox x[%.8g,%.8g] y[%.8g,%.8g] z[%.8g,%.8g]\n",
                label.c_str(), volume(res), count(res, TopAbs_FACE), explore(res, TopAbs_SOLID), explore(res, TopAbs_SHELL), valid ? 1 : 0, tc,
                noSelf ? 1 : 0, ta, opMs, x0, x1, y0, y1, z0, z1);
}
static std::vector<int> facesOfType(const TopoDS_Shape& s, GeomAbs_SurfaceType t) {
    std::vector<int> out;
    const TopTools_IndexedMapOfShape fs = mapOf(s, TopAbs_FACE);
    for (int i = 1; i <= fs.Extent(); ++i)
        if (BRepAdaptor_Surface(TopoDS::Face(fs(i))).GetType() == t) out.push_back(i);
    return out;
}
static std::vector<int> both(std::vector<int> a, const std::vector<int>& b) {
    a.insert(a.end(), b.begin(), b.end());
    return a;
}
static void draftG5b(const std::string& label, const TopoDS_Shape& in, const std::vector<int>& faces, double deg, double neutralZ,
                     gp_Dir pull = gp_Dir(0, 0, 1), bool print = false) {
    try {
        auto t0 = std::chrono::steady_clock::now();
        BRepOffsetAPI_DraftAngle da(in);
        const gp_Pln neutral(gp_Pnt(0, 0, neutralZ), pull);
        for (int i : faces) {
            da.Add(faceAt(in, i), pull, deg * M_PI / 180, neutral);
            if (!da.AddDone()) {
                std::printf("[%s] AddDone false face %d status %d\n", label.c_str(), i - 1, static_cast<int>(da.Status()));
                return;
            }
        }
        da.Build();
        if (!da.IsDone()) { std::printf("[%s] IsDone false status %d\n", label.c_str(), static_cast<int>(da.Status())); return; }
        const double op = ms(t0);
        const TopoDS_Shape res = firstSolid(da.Shape());
        full(label, res, op);
        const TopTools_IndexedMapOfShape re = mapOf(res, TopAbs_EDGE), ie = mapOf(in, TopAbs_EDGE);
        std::vector<std::vector<int>> images(ie.Extent());
        int threw = 0;
        for (int i = 1; i <= ie.Extent(); ++i) {
            try {
                const TopoDS_Shape m = da.ModifiedShape(ie(i));
                if (!m.IsNull() && m.ShapeType() == TopAbs_EDGE && re.FindIndex(m) > 0) images[i - 1].push_back(re.FindIndex(m));
            } catch (const Standard_Failure&) { ++threw; }
        }
        std::printf("   threw=%d\n", threw);
        verdict("DG1", in, images, re, print);
    } catch (const Standard_Failure& e) {
        std::printf("[%s] THREW %s\n", label.c_str(), e.GetMessageString());
    }
}
static void recessG5b(const std::string& label, const TopoDS_Shape& in, const std::vector<std::pair<int, double>>& faces, bool print = false) {
    try {
        auto t0 = std::chrono::steady_clock::now();
        BRepOffset_MakeOffset mo;
        mo.Initialize(in, 0.0, Precision::Confusion(), BRepOffset_Skin, Standard_True, Standard_False, GeomAbs_Intersection, Standard_False);
        for (auto& f : faces) mo.SetOffsetOnFace(faceAt(in, f.first), -f.second);
        mo.MakeOffsetShape();
        if (!mo.IsDone()) { std::printf("[%s] IsDone false error %d\n", label.c_str(), static_cast<int>(mo.Error())); return; }
        const double op = ms(t0);
        const TopoDS_Shape raw = mo.Shape();
        if (explore(raw, TopAbs_SOLID) != 1) std::printf("   raw solids=%d shells=%d type=%d\n", explore(raw, TopAbs_SOLID), explore(raw, TopAbs_SHELL), raw.IsNull() ? -1 : static_cast<int>(raw.ShapeType()));
        if (raw.IsNull()) return;
        const TopoDS_Shape res = firstSolid(raw);
        full(label, res, op);
        t0 = std::chrono::steady_clock::now();
        BRepAlgoAPI_Cut cut(res, in);
        const double added = cut.IsDone() ? volume(cut.Shape()) : -1;
        std::printf("   containment: addedVolume=%.9g (%.1fms) removed=%.9g\n", added, ms(t0), volume(in) - volume(res));
        // Semantics: nothing of the result may remain within `depth` below any selected face.
        t0 = std::chrono::steady_clock::now();
        TopTools_ListOfShape args, tools;
        args.Append(res);
        for (auto& f : faces) {
            const TopoDS_Face face = faceAt(in, f.first);
            BRepAdaptor_Surface sa(face);
            if (sa.GetType() != GeomAbs_Plane) continue;
            gp_Dir n = sa.Plane().Axis().Direction();
            if (!sa.Plane().Direct()) n.Reverse();
            if (face.Orientation() == TopAbs_REVERSED) n.Reverse();
            tools.Append(BRepPrimAPI_MakePrism(face, gp_Vec(n) * -f.second).Shape());
        }
        if (!tools.IsEmpty()) {
            BRepAlgoAPI_Common slab;
            slab.SetArguments(args);
            slab.SetTools(tools);
            slab.Build();
            std::printf("   slab: overlapVolume=%.9g (%.1fms) topology F %d->%d E %d->%d V %d->%d\n", slab.IsDone() ? volume(slab.Shape()) : -1.0, ms(t0),
                        count(in, TopAbs_FACE), count(res, TopAbs_FACE), count(in, TopAbs_EDGE), count(res, TopAbs_EDGE),
                        count(in, TopAbs_VERTEX), count(res, TopAbs_VERTEX));
        }
        const TopTools_IndexedMapOfShape re = mapOf(res, TopAbs_EDGE), ie = mapOf(in, TopAbs_EDGE);
        std::vector<std::vector<int>> images(ie.Extent());
        int threw = 0;
        for (int i = 1; i <= ie.Extent(); ++i) {
            try {
                const TopoDS_Shape& e = ie(i);
                if (re.FindIndex(e) > 0) addUnique(images[i - 1], re.FindIndex(e));
                for (TopTools_ListIteratorOfListOfShape it(mo.Modified(e)); it.More(); it.Next())
                    if (it.Value().ShapeType() == TopAbs_EDGE && re.FindIndex(it.Value()) > 0) addUnique(images[i - 1], re.FindIndex(it.Value()));
                for (TopTools_ListIteratorOfListOfShape it(mo.Generated(e)); it.More(); it.Next())
                    if (it.Value().ShapeType() == TopAbs_EDGE && re.FindIndex(it.Value()) > 0) addUnique(images[i - 1], re.FindIndex(it.Value()));
            } catch (const Standard_Failure&) { ++threw; }
        }
        std::printf("   threw=%d\n", threw);
        verdict("TG1", in, images, re, print);
    } catch (const Standard_Failure& e) {
        std::printf("[%s] THREW %s\n", label.c_str(), e.GetMessageString());
    }
}
static TopoDS_Shape roundedBox(bool topEdge) {
    const TopoDS_Shape box = BRepPrimAPI_MakeBox(40, 30, 20).Shape();
    BRepFilletAPI_MakeFillet f(box);
    const TopTools_IndexedMapOfShape es = mapOf(box, TopAbs_EDGE);
    for (int i = 1; i <= es.Extent(); ++i) {
        BRepAdaptor_Curve c(TopoDS::Edge(es(i)));
        const gp_Pnt a = c.Value(c.FirstParameter()), b = c.Value(c.LastParameter());
        const bool vertical = std::abs(a.Z() - b.Z()) > 1;
        if (!topEdge && vertical) f.Add(4, TopoDS::Edge(es(i)));
        if (topEdge && std::abs(a.Z() - 20) < 1e-6 && std::abs(b.Z() - 20) < 1e-6) f.Add(4, TopoDS::Edge(es(i)));
    }
    return firstSolid(f.Shape());
}
static void g5b(const std::string& c) {
    const TopoDS_Shape box = BRepPrimAPI_MakeBox(40, 30, 20).Shape();
    const TopoDS_Shape cyl = BRepPrimAPI_MakeCylinder(10, 20).Shape();
    const int side = facesOfType(cyl, GeomAbs_Cylinder)[0];
    const TopoDS_Shape holed = firstSolid(BRepAlgoAPI_Cut(box, BRepPrimAPI_MakeCylinder(gp_Ax2(gp_Pnt(20, 15, -5), gp_Dir(0, 0, 1)), 4, 30).Shape()).Shape());
    const int top = faceWhere(box, 0, 0, 1), px = faceWhere(box, 1, 0, 0);
    // D profile: half disc r 10 on a 20 wide, 10 deep rectangle
    auto dprism = [] {
        BRepBuilderAPI_MakeWire w;
        w.Add(BRepBuilderAPI_MakeEdge(gp_Pnt(0, 10, 0), gp_Pnt(-10, 10, 0)).Edge());
        w.Add(BRepBuilderAPI_MakeEdge(gp_Pnt(-10, 10, 0), gp_Pnt(-10, -10, 0)).Edge());
        w.Add(BRepBuilderAPI_MakeEdge(gp_Pnt(-10, -10, 0), gp_Pnt(0, -10, 0)).Edge());
        w.Add(BRepBuilderAPI_MakeEdge(gp_Circ(gp_Ax2(gp_Pnt(0, 0, 0), gp_Dir(0, 0, 1), gp_Dir(0, -1, 0)), 10), gp_Pnt(0, -10, 0), gp_Pnt(0, 10, 0)).Edge());
        return firstSolid(BRepPrimAPI_MakePrism(BRepBuilderAPI_MakeFace(w.Wire(), Standard_True).Face(), gp_Vec(0, 0, 20)).Shape());
    };
    auto num = [&] { return std::stod(c.substr(c.find(':') + 1)); };
    auto is = [&](const char* p) { return c.rfind(p, 0) == 0; };
    if (is("dc1:")) draftG5b(c, cyl, {side}, num(), 0, gp_Dir(0, 0, 1), true);
    else if (is("dc2:")) draftG5b(c, cyl, {side}, num(), 10);
    else if (is("dc3:")) draftG5b(c, cyl, {side}, num(), 0, gp_Dir(0, std::sin(10 * M_PI / 180), std::cos(10 * M_PI / 180)));
    else if (is("dc4:")) draftG5b(c, holed, facesOfType(holed, GeomAbs_Cylinder), num(), 0, gp_Dir(0, 0, 1), true);
    else if (is("dc4n:")) draftG5b(c, holed, facesOfType(holed, GeomAbs_Cylinder), num(), 10);
    else if (is("dc5")) {
        const TopoDS_Shape r = roundedBox(false);
        const std::vector<int> planes = sideFaces(r), cyls = facesOfType(r, GeomAbs_Cylinder);
        std::printf("   rounded V=%.7f planes=%zu cyls=%zu\n", volume(r), planes.size(), cyls.size());
        if (is("dc5a:")) draftG5b(c, r, both(planes, cyls), num(), 0);
        else if (is("dc5a1:")) draftG5b(c, r, both(cyls, planes), num(), 0);
        else if (is("dc5b:")) draftG5b(c, r, planes, num(), 0);
        else if (is("dc5c:")) draftG5b(c, r, cyls, num(), 0);
        else if (is("dc5d:")) draftG5b(c, r, {cyls[0]}, num(), 0);
        else if (is("dc5e:")) draftG5b(c, r, {planes[0]}, num(), 0);
    } else if (is("dc6")) {
        const TopoDS_Shape d = dprism();
        const std::vector<int> cy = facesOfType(d, GeomAbs_Cylinder);
        std::printf("   dprism V=%.7f\n", volume(d));
        if (is("dc6a:")) draftG5b(c, d, cy, num(), 0);
        else if (is("dc6b:")) draftG5b(c, d, both(cy, sideFaces(d)), num(), 0);
        else if (is("dc6c:")) draftG5b(c, d, sideFaces(d), num(), 0);
    } else if (is("dc7cone:")) {
        const TopoDS_Shape k = firstSolid(BRepPrimAPI_MakeCone(10, 5, 20).Shape());
        draftG5b(c, k, facesOfType(k, GeomAbs_Cone), num(), 0);
    } else if (is("dc7sphere:")) {
        const TopoDS_Shape k = firstSolid(BRepPrimAPI_MakeSphere(10).Shape());
        draftG5b(c, k, facesOfType(k, GeomAbs_Sphere), num(), 0);
    } else if (is("dc8r:")) {  // r = 0.01
        const TopoDS_Shape k = BRepPrimAPI_MakeCylinder(0.01, 20).Shape();
        draftG5b(c, k, facesOfType(k, GeomAbs_Cylinder), num(), 0);
    } else if (is("dc8end:")) {  // end radius = value
        draftG5b(c, cyl, {side}, std::atan((10 - num()) / 20) * 180 / M_PI, 0);
    } else if (is("dc8a:")) draftG5b(c, cyl, {side}, num(), 0);
    else if (is("dc10:")) {
        const TopoDS_Shape p = ngon(static_cast<int>(num()), 100, 20);
        const TopoDS_Shape h = firstSolid(BRepAlgoAPI_Cut(p, BRepPrimAPI_MakeCylinder(gp_Ax2(gp_Pnt(0, 0, -5), gp_Dir(0, 0, 1)), 4, 30).Shape()).Shape());
        std::printf("   input faces=%d\n", count(h, TopAbs_FACE));
        draftG5b(c, h, facesOfType(h, GeomAbs_Cylinder), 5, 0);
    } else if (is("rc1:")) recessG5b(c, box, {{top, num()}}, num() == 2);
    else if (c == "rc2a") recessG5b(c, box, {{top, 2}, {px, 3}});
    else if (c == "rc2b") recessG5b(c, box, {{top, 2}, {px, 2}});
    else if (c == "rc3") {
        std::vector<std::pair<int, double>> all;
        for (int i = 1; i <= 6; ++i) all.push_back({i, 1});
        recessG5b(c, box, all);
    } else if (is("rc3big:")) {
        std::vector<std::pair<int, double>> all;
        for (int i = 1; i <= 6; ++i) all.push_back({i, num()});
        recessG5b(c, box, all);
    } else if (is("rc4:")) {
        const TopoDS_Shape k = firstSolid(BRepAlgoAPI_Cut(box, BRepPrimAPI_MakeBox(gp_Pnt(15, 10, 15), 10, 10, 5).Shape()).Shape());
        recessG5b(c, k, {{faceWhere(k, 0, 0, 1), num()}});
    } else if (c == "rc5cap") recessG5b(c, cyl, {{faceWhere(cyl, 0, 0, 1), 2}}, true);
    else if (c == "rc5side") recessG5b(c, cyl, {{side, 2}});
    else if (is("rc6:")) {
        // step: x>20 is only 5 high; the step wall / floor pushed deeper than the material
        const TopoDS_Shape st = firstSolid(BRepAlgoAPI_Cut(box, BRepPrimAPI_MakeBox(gp_Pnt(20, 0, 5), gp_Pnt(40, 30, 20)).Shape()).Shape());
        for (int i : facesOfType(st, GeomAbs_Plane)) {
            GProp_GProps p;
            BRepGProp::SurfaceProperties(faceAt(st, i), p);
            const gp_Pnt m = p.CentreOfMass();
            if (std::abs(m.Z() - 20) < 1e-6) recessG5b(c + " high top (neighbour step at z=5)", st, {{i, num()}});
            if (std::abs(m.Z() - 5) < 1e-6) recessG5b(c + " low step face", st, {{i, num()}});
        }
    } else if (c == "rc6u") {
        // U body: slot from above; the slot floor pushed down through the bottom
        const TopoDS_Shape u = firstSolid(BRepAlgoAPI_Cut(box, BRepPrimAPI_MakeBox(gp_Pnt(15, 0, 5), gp_Pnt(25, 30, 20)).Shape()).Shape());
        for (int i : facesOfType(u, GeomAbs_Plane)) {
            GProp_GProps p;
            BRepGProp::SurfaceProperties(faceAt(u, i), p);
            const gp_Pnt m = p.CentreOfMass();
            if (std::abs(m.Z() - 5) < 1e-6) for (double d : {2.0, 7.0}) recessG5b("rc6u floor " + std::to_string(d), u, {{i, d}});
            if (std::abs(m.X() - 15) < 1e-6) for (double d : {2.0, 20.0}) recessG5b("rc6u wall " + std::to_string(d), u, {{i, d}});
        }
    } else if (c == "rc7") {
        BRepOffsetAPI_DraftAngle da(box);
        for (int i : sideFaces(box)) da.Add(faceAt(box, i), gp_Dir(0, 0, 1), 5 * M_PI / 180, gp_Pln(gp_Pnt(0, 0, 0), gp_Dir(0, 0, 1)));
        da.Build();
        const TopoDS_Shape k = firstSolid(da.Shape());
        recessG5b(c, k, {{faceWhere(k, 0, 0, 1), 2}});
    } else if (c == "rc8") {
        const TopoDS_Shape r = roundedBox(true);
        std::printf("   filleted V=%.7f\n", volume(r));
        recessG5b(c, r, {{faceWhere(r, 0, 0, 1), 2}});
    } else if (is("dc4w:")) {  // hole d8 at (35.5, 15): 0.5 mm of wall left
        const TopoDS_Shape k = firstSolid(BRepAlgoAPI_Cut(box, BRepPrimAPI_MakeCylinder(gp_Ax2(gp_Pnt(35.5, 15, -5), gp_Dir(0, 0, 1)), 4, 30).Shape()).Shape());
        draftG5b(c, k, facesOfType(k, GeomAbs_Cylinder), num(), 0);
    } else if (is("dc4two:")) {  // two holes d8 with a 0.5 mm web, both drafted
        TopoDS_Shape k = firstSolid(BRepAlgoAPI_Cut(box, BRepPrimAPI_MakeCylinder(gp_Ax2(gp_Pnt(15, 15, -5), gp_Dir(0, 0, 1)), 4, 30).Shape()).Shape());
        k = firstSolid(BRepAlgoAPI_Cut(k, BRepPrimAPI_MakeCylinder(gp_Ax2(gp_Pnt(23.5, 15, -5), gp_Dir(0, 0, 1)), 4, 30).Shape()).Shape());
        draftG5b(c, k, facesOfType(k, GeomAbs_Cylinder), num(), 0);
    } else if (is("rc11side:")) {  // horizontal through hole d2 at z=17 below the top face
        const TopoDS_Shape k = firstSolid(BRepAlgoAPI_Cut(box, BRepPrimAPI_MakeCylinder(gp_Ax2(gp_Pnt(-5, 15, 17), gp_Dir(1, 0, 0)), 1, 50).Shape()).Shape());
        recessG5b(c, k, {{faceWhere(k, 0, 0, 1), num()}});
    } else if (is("rc11void:")) {  // blind pocket from the bottom, floor at z=17
        const TopoDS_Shape k = firstSolid(BRepAlgoAPI_Cut(box, BRepPrimAPI_MakeBox(gp_Pnt(15, 10, 0), 10, 10, 17).Shape()).Shape());
        recessG5b(c, k, {{faceWhere(k, 0, 0, 1), num()}});
    } else if (is("rc10:")) {
        const TopoDS_Shape p = ngon(static_cast<int>(num()) - 2, 100, 20);
        recessG5b(c, p, {{faceWhere(p, 0, 0, 1), 2}});
    }
}


// ===================================================================================================================
// Welle H2 (ADR-0122): is the draft of PLANAR faces valid? Every case prints one `H2 <id> key=value ...` line with the
// verdicts of OCCT's own checkers (BRepCheck, BRepAlgoAPI_Check, BOPAlgo_ArgumentAnalyzer) and of independent checks
// (analytic volume, self-common, containment, closed/manifold/non-self-intersecting mesh).
// ===================================================================================================================
struct H2Tri { double p[3][3]; };
static std::vector<H2Tri> h2Triangles(const TopoDS_Shape& res, double diag) {
    BRepMesh_IncrementalMesh mesher(res, 0.01 * diag, Standard_False, 0.3, Standard_False);
    std::vector<H2Tri> out;
    const TopTools_IndexedMapOfShape fs = mapOf(res, TopAbs_FACE);
    for (int i = 1; i <= fs.Extent(); ++i) {
        const TopoDS_Face f = TopoDS::Face(fs(i));
        TopLoc_Location loc;
        const Handle(Poly_Triangulation)& t = BRep_Tool::Triangulation(f, loc);
        if (t.IsNull()) continue;
        const bool rev = f.Orientation() == TopAbs_REVERSED;
        for (int k = 1; k <= t->NbTriangles(); ++k) {
            int a, b, c;
            t->Triangle(k).Get(a, b, c);
            if (rev) std::swap(b, c);
            const int ix[3] = {a, b, c};
            H2Tri tr;
            for (int v = 0; v < 3; ++v) {
                const gp_Pnt q = t->Node(ix[v]).Transformed(loc.Transformation());
                tr.p[v][0] = q.X(); tr.p[v][1] = q.Y(); tr.p[v][2] = q.Z();
            }
            out.push_back(tr);
        }
    }
    return out;
}
static double h2Dot(const double* a, const double* b) { return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]; }
static void h2Sub(const double* a, const double* b, double* o) { for (int i = 0; i < 3; ++i) o[i] = a[i] - b[i]; }
static void h2Cross(const double* a, const double* b, double* o) { o[0] = a[1] * b[2] - a[2] * b[1]; o[1] = a[2] * b[0] - a[0] * b[2]; o[2] = a[0] * b[1] - a[1] * b[0]; }
/** Does segment (a,b) pierce the interior of triangle t (strictly, margin eps)? */
static bool h2Pierces(const double* a, const double* b, const H2Tri& t, double eps) {
    double e1[3], e2[3], n[3];
    h2Sub(t.p[1], t.p[0], e1); h2Sub(t.p[2], t.p[0], e2); h2Cross(e1, e2, n);
    const double nl = std::sqrt(h2Dot(n, n));
    if (nl < 1e-18) return false;
    for (int i = 0; i < 3; ++i) n[i] /= nl;
    double ra[3], rb[3];
    h2Sub(a, t.p[0], ra); h2Sub(b, t.p[0], rb);
    const double da = h2Dot(n, ra), db = h2Dot(n, rb);
    if (!((da > eps && db < -eps) || (da < -eps && db > eps))) return false;
    const double s = da / (da - db);
    double q[3];
    for (int i = 0; i < 3; ++i) q[i] = a[i] + s * (b[i] - a[i]);
    for (int k = 0; k < 3; ++k) {
        double edge[3], rel[3], c[3];
        h2Sub(t.p[(k + 1) % 3], t.p[k], edge); h2Sub(q, t.p[k], rel); h2Cross(edge, rel, c);
        if (h2Dot(c, n) < eps * std::sqrt(h2Dot(edge, edge))) return false;
    }
    return true;
}
struct H2Mesh { int tris = 0, open = 0, nonmanifold = 0, orient = 0, selfX = 0; double signedVolume = 0; };
static H2Mesh h2MeshJudge(const TopoDS_Shape& res, double diag) {
    H2Mesh m;
    const std::vector<H2Tri> tris = h2Triangles(res, diag);
    m.tris = static_cast<int>(tris.size());
    const double grid = 1e-7 * diag;
    std::map<std::tuple<long long, long long, long long>, int> ids;
    std::vector<std::array<int, 3>> idx;
    for (const H2Tri& t : tris) {
        std::array<int, 3> a{};
        for (int v = 0; v < 3; ++v) {
            const auto key = std::make_tuple(std::llround(t.p[v][0] / grid), std::llround(t.p[v][1] / grid), std::llround(t.p[v][2] / grid));
            auto it = ids.find(key);
            if (it == ids.end()) it = ids.emplace(key, static_cast<int>(ids.size())).first;
            a[v] = it->second;
        }
        idx.push_back(a);
        double c[3];
        h2Cross(t.p[1], t.p[2], c);
        m.signedVolume += h2Dot(t.p[0], c) / 6.0;
    }
    std::map<std::pair<int, int>, std::pair<int, int>> edges;  // undirected -> (forward count, backward count)
    for (const auto& a : idx) {
        if (a[0] == a[1] || a[1] == a[2] || a[0] == a[2]) continue;
        for (int k = 0; k < 3; ++k) {
            const int u = a[k], v = a[(k + 1) % 3];
            auto& e = edges[{std::min(u, v), std::max(u, v)}];
            if (u < v) ++e.first; else ++e.second;
        }
    }
    for (const auto& e : edges) {
        const int total = e.second.first + e.second.second;
        if (total == 1) ++m.open;
        else if (total > 2) ++m.nonmanifold;
        else if (e.second.first != 1 || e.second.second != 1) ++m.orient;
    }
    const double eps = 1e-7 * diag;
    for (size_t i = 0; i < tris.size() && m.selfX == 0; ++i) {
        double lo[3], hi[3];
        for (int d = 0; d < 3; ++d) { lo[d] = std::min({tris[i].p[0][d], tris[i].p[1][d], tris[i].p[2][d]}); hi[d] = std::max({tris[i].p[0][d], tris[i].p[1][d], tris[i].p[2][d]}); }
        for (size_t j = i + 1; j < tris.size(); ++j) {
            bool apart = false, shares = false;
            for (int d = 0; d < 3 && !apart; ++d)
                apart = std::min({tris[j].p[0][d], tris[j].p[1][d], tris[j].p[2][d]}) > hi[d] + eps || std::max({tris[j].p[0][d], tris[j].p[1][d], tris[j].p[2][d]}) < lo[d] - eps;
            if (apart) continue;
            for (int a = 0; a < 3 && !shares; ++a) for (int b = 0; b < 3; ++b) shares = shares || idx[i][a] == idx[j][b];
            if (shares) continue;
            bool x = false;
            for (int k = 0; k < 3 && !x; ++k) x = h2Pierces(tris[i].p[k], tris[i].p[(k + 1) % 3], tris[j], eps) || h2Pierces(tris[j].p[k], tris[j].p[(k + 1) % 3], tris[i], eps);
            if (x) { ++m.selfX; break; }
        }
    }
    return m;
}
static void judgeH2(const std::string& id, const TopoDS_Shape& in, const TopoDS_Shape& res, double vExp, int expectShrink, double bound) {
    const double v0 = volume(in), v1 = volume(res);
    Bnd_Box b;
    BRepBndLib::AddOptimal(res, b, Standard_False, Standard_False);
    double x0 = 0, y0 = 0, z0 = 0, x1 = 0, y1 = 0, z1 = 0;
    if (!b.IsVoid()) b.Get(x0, y0, z0, x1, y1, z1);
    const double diag = std::max(1e-6, std::sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0) + (z1 - z0) * (z1 - z0)));
    std::vector<std::string> bad;
    const bool brep = BRepCheck_Analyzer(res).IsValid();
    if (!brep) bad.push_back("brep");
    bool bop = true;
    try { bop = BRepAlgoAPI_Check(res, Standard_True, Standard_True).IsValid(); } catch (const Standard_Failure&) { bop = false; }
    if (!bop) bad.push_back("bop");
    int aaFaulty = -1, aaN = -1;
    try {
        BOPAlgo_ArgumentAnalyzer aa;
        aa.SetShape1(res);
        aa.SelfInterMode() = Standard_True; aa.SmallEdgeMode() = Standard_True; aa.RebuildFaceMode() = Standard_True; aa.TangentMode() = Standard_True;
        aa.MergeVertexMode() = Standard_True; aa.MergeEdgeMode() = Standard_True; aa.ContinuityMode() = Standard_True; aa.CurveOnSurfaceMode() = Standard_True;
        aa.Perform();
        aaFaulty = aa.HasFaulty() ? 1 : 0;
        aaN = aa.GetCheckResult().Extent();
    } catch (const Standard_Failure&) { aaFaulty = 2; }
    if (aaFaulty != 0) bad.push_back("aa");
    const bool positive = v1 > 0 && std::isfinite(v1);
    if (!positive) bad.push_back("V");
    const bool signOk = expectShrink == 0 || (expectShrink == 1 ? v1 < v0 : v1 > v0);
    if (!signOk) bad.push_back("sign");
    const bool boundOk = std::abs(v1 - v0) <= bound;
    double relErr = std::numeric_limits<double>::quiet_NaN();
    if (!std::isnan(vExp)) {
        relErr = std::abs(v1 - vExp) / std::max(1.0, std::abs(vExp));
        if (!(relErr <= 1e-6)) bad.push_back("vexp");
    }
    double selfCommon = std::numeric_limits<double>::quiet_NaN();
    try {
        const TopoDS_Shape copy = BRepBuilderAPI_Copy(res).Shape();
        BRepAlgoAPI_Common common(res, copy);
        selfCommon = common.IsDone() ? volume(common.Shape()) : -1.0;
    } catch (const Standard_Failure&) { selfCommon = -2.0; }
    if (!(std::abs(selfCommon - v1) <= 1e-6 * std::max(1.0, v1))) bad.push_back("selfCommon");
    double contain = std::numeric_limits<double>::quiet_NaN();
    if (expectShrink != 0) {
        try {
            BRepAlgoAPI_Cut cut(expectShrink == 1 ? res : in, expectShrink == 1 ? in : res);
            contain = cut.IsDone() ? volume(cut.Shape()) : -1.0;
        } catch (const Standard_Failure&) { contain = -2.0; }
        if (!(std::abs(contain) <= 1e-9 * std::max(1.0, v0))) bad.push_back("contain");
    }
    const H2Mesh mesh = h2MeshJudge(res, diag);
    if (mesh.open) bad.push_back("meshOpen");
    if (mesh.nonmanifold) bad.push_back("meshNonManifold");
    if (mesh.orient) bad.push_back("meshOrient");
    if (mesh.selfX) bad.push_back("meshSelfX");
    const double meshErr = std::abs(mesh.signedVolume - v1) / std::max(1.0, std::abs(v1));
    if (meshErr > 2e-2) bad.push_back("meshVolume");
    const bool bridgePasses = brep && positive && signOk && std::abs(v1 - v0) > 1e-12 * v0;
    std::string why;
    for (const auto& w : bad) why += (why.empty() ? "" : ",") + w;
    std::printf("H2 %s brep=%d bop=%d aa=%d/%d V0=%.6f V=%.6f Vexp=%.6f relErr=%.2e sign=%d bound=%d selfCommon=%.6f contain=%.3e mesh(tris=%d open=%d nm=%d orient=%d selfX=%d volErr=%.1e) bridge=%s verdict=%s%s%s\n",
                id.c_str(), brep, bop, aaFaulty, aaN, v0, v1, vExp, relErr, signOk, boundOk, selfCommon, contain, mesh.tris, mesh.open, mesh.nonmanifold,
                mesh.orient, mesh.selfX, meshErr, bridgePasses ? "accepts" : "rejects", bad.empty() ? "CONSISTENT" : "WRONG", bad.empty() ? "" : " why=", why.c_str());
    if (!bad.empty() && bridgePasses) std::printf("H2 %s accepted-by-bridge=1\n", id.c_str());
}

struct H2Stage { std::function<std::vector<int>(const TopoDS_Shape&)> pick; double deg; double nz; gp_Dir pull; };
struct H2Case { std::string id; TopoDS_Shape in; std::vector<H2Stage> stages; double vExp = std::numeric_limits<double>::quiet_NaN(); bool thicken = false; double thickenD = 0; };

/** Planar face with this outward normal whose plane is at offset `d` along it (d = NaN: any). */
static int h2Face(const TopoDS_Shape& s, double nx, double ny, double nz, double d = std::numeric_limits<double>::quiet_NaN()) {
    const TopTools_IndexedMapOfShape m = mapOf(s, TopAbs_FACE);
    for (int i = 1; i <= m.Extent(); ++i) {
        BRepAdaptor_Surface sa(TopoDS::Face(m(i)));
        if (sa.GetType() != GeomAbs_Plane) continue;
        gp_Dir n = sa.Plane().Axis().Direction();
        if (m(i).Orientation() == TopAbs_REVERSED) n.Reverse();
        if (n.Dot(gp_Dir(nx, ny, nz)) < 1 - 1e-9) continue;
        if (!std::isnan(d) && std::abs(n.XYZ().Dot(sa.Plane().Location().XYZ()) - d) > 1e-6) continue;
        return i;
    }
    return 0;
}
static std::vector<int> h2Slanted(const TopoDS_Shape& s) {
    std::vector<int> out;
    const TopTools_IndexedMapOfShape fs = mapOf(s, TopAbs_FACE);
    for (int i = 1; i <= fs.Extent(); ++i) {
        BRepAdaptor_Surface sa(TopoDS::Face(fs(i)));
        if (sa.GetType() == GeomAbs_Plane && std::abs(sa.Plane().Axis().Direction().Z()) < 0.9) out.push_back(i);
    }
    return out;
}
static double h2Tan(double deg) { return std::tan(deg * M_PI / 180.0); }
/** Box a x b x h, all four sides drafted by `deg` from a neutral plane at the bottom: V = int (a-2s)(b-2s) dz with s = z tan(deg). */
static double h2Frustum(double a, double b, double h, double deg) {
    const double k = h2Tan(deg);
    const double d = h * k;
    if (!(a - 2 * d > 0 && b - 2 * d > 0)) return std::numeric_limits<double>::quiet_NaN();
    return a * b * h - k * (a + b) * h * h + 4.0 / 3.0 * k * k * h * h * h;
}
/** Wall 40 x t x H, both long sides drafted by `deg`, neutral plane at z = zn. */
static double h2WallVolume(double t, double h, double zn, double deg) {
    const double k = h2Tan(deg);
    const double top = t - 2 * k * (h - zn), bottom = t - 2 * k * (0 - zn);
    if (!(top > 0 && bottom > 0)) return std::numeric_limits<double>::quiet_NaN();
    return 40.0 * h * (t - k * (h - 2 * zn));
}
static TopoDS_Shape h2FilletVertical(const TopoDS_Shape& box, double r) {
    BRepFilletAPI_MakeFillet f(box);
    const TopTools_IndexedMapOfShape es = mapOf(box, TopAbs_EDGE);
    for (int i = 1; i <= es.Extent(); ++i) {
        BRepAdaptor_Curve c(TopoDS::Edge(es(i)));
        if (std::abs(c.Value(c.FirstParameter()).Z() - c.Value(c.LastParameter()).Z()) > 1) f.Add(r, TopoDS::Edge(es(i)));
    }
    return firstSolid(f.Shape());
}
static TopoDS_Shape h2UBody() { return firstSolid(BRepAlgoAPI_Cut(BRepPrimAPI_MakeBox(40, 30, 20).Shape(), BRepPrimAPI_MakeBox(gp_Pnt(15, -1, 5), gp_Pnt(25, 31, 21)).Shape()).Shape()); }
static TopoDS_Shape h2LPrism() {
    BRepBuilderAPI_MakePolygon p;
    for (auto q : std::vector<std::pair<double, double>>{{0, 0}, {40, 0}, {40, 15}, {15, 15}, {15, 30}, {0, 30}}) p.Add(gp_Pnt(q.first, q.second, 0));
    p.Close();
    return BRepPrimAPI_MakePrism(BRepBuilderAPI_MakeFace(p.Wire(), Standard_True).Face(), gp_Vec(0, 0, 20)).Shape();
}
static std::vector<H2Case> h2Cases() {
    std::vector<H2Case> cs;
    const gp_Dir up(0, 0, 1), down(0, 0, -1);
    const TopoDS_Shape box = BRepPrimAPI_MakeBox(40, 30, 20).Shape();
    const TopoDS_Shape wall = BRepPrimAPI_MakeBox(40, 2, 40).Shape();
    auto sides = [](const TopoDS_Shape& s) { return sideFaces(s); };
    auto longSides = [](const TopoDS_Shape& s) { return std::vector<int>{h2Face(s, 0, 1, 0), h2Face(s, 0, -1, 0)}; };
    auto add = [&](const std::string& id, const TopoDS_Shape& in, std::function<std::vector<int>(const TopoDS_Shape&)> pick, double deg, double nz, gp_Dir pull, double vExp) {
        H2Case c; c.id = id; c.in = in; c.stages.push_back({pick, deg, nz, pull}); c.vExp = vExp; cs.push_back(c);
    };
    // W: thin tall wall
    for (double a : {1.0, 1.4, 1.5, 5.0, 20.0, 44.9, -5.0, -44.9}) {
        char id[32]; std::snprintf(id, sizeof id, "W.%g", a);
        add(id, wall, longSides, a, 0, up, h2WallVolume(2, 40, 0, a));
    }
    add("W.one.5", wall, [](const TopoDS_Shape& s) { return std::vector<int>{h2Face(s, 0, 1, 0)}; }, 5, 0, up, std::numeric_limits<double>::quiet_NaN());
    for (double a : {5.0, -5.0}) { char id[32]; std::snprintf(id, sizeof id, "W.top.%g", a); add(id, wall, longSides, a, 40, up, h2WallVolume(2, 40, 40, a)); }
    for (double a : {5.0, -5.0, 20.0, -20.0}) { char id[32]; std::snprintf(id, sizeof id, "W.mid.%g", a); add(id, wall, longSides, a, 20, up, h2WallVolume(2, 40, 20, a)); }
    // A: analytic box
    for (double a : {5.0, 30.0, 44.9, -5.0, -30.0, -44.9}) { char id[32]; std::snprintf(id, sizeof id, "A.%g", a); add(id, box, sides, a, 0, up, h2Frustum(40, 30, 20, a)); }
    add("A.cross", BRepPrimAPI_MakeBox(40, 10, 20).Shape(), sides, 20, 0, up, std::numeric_limits<double>::quiet_NaN());
    // F: fillet neighbourhood
    const TopoDS_Shape rv = h2FilletVertical(box, 4);
    for (double a : {5.0, 20.0, 44.9}) { char id[32]; std::snprintf(id, sizeof id, "F.vert.%g", a); add(id, rv, sides, a, 0, up, std::numeric_limits<double>::quiet_NaN()); }
    const TopoDS_Shape rt = roundedBox(true);
    for (double a : {5.0, 20.0}) { char id[32]; std::snprintf(id, sizeof id, "F.top.%g", a); add(id, rt, [](const TopoDS_Shape& s) { return std::vector<int>{h2Face(s, 1, 0, 0)}; }, a, 0, up, std::numeric_limits<double>::quiet_NaN()); }
    add("F.thin.5", h2FilletVertical(wall, 0.9), sides, 5, 0, up, std::numeric_limits<double>::quiet_NaN());
    // R: direction reversal
    add("R.up.5", box, sides, 5, 0, up, h2Frustum(40, 30, 20, 5));
    add("R.down.-5", box, sides, -5, 0, down, std::numeric_limits<double>::quiet_NaN());
    add("R.down.5", box, sides, 5, 0, down, std::numeric_limits<double>::quiet_NaN());
    add("R.skew.5", box, sides, 5, 0, gp_Dir(0, std::sin(10 * M_PI / 180), std::cos(10 * M_PI / 180)), std::numeric_limits<double>::quiet_NaN());
    // L: angle limits
    for (double a : {1e-3, 1.0001e-3, 44.999, -44.999}) { char id[32]; std::snprintf(id, sizeof id, "L.%g", a); add(id, box, sides, a, 0, up, h2Frustum(40, 30, 20, a)); }
    add("L.small.44.999", BRepPrimAPI_MakeBox(1, 1, 1).Shape(), sides, 44.999, 0, up, std::numeric_limits<double>::quiet_NaN());
    add("L.far.1e-3", box, sides, 1e-3, -1000, up, std::numeric_limits<double>::quiet_NaN());
    add("L.far.5", box, sides, 5, -1000, up, std::numeric_limits<double>::quiet_NaN());
    // K: concave / convex
    const TopoDS_Shape lp = h2LPrism();
    auto lOuter = [](const TopoDS_Shape& s) { return std::vector<int>{h2Face(s, 0, -1, 0, 0), h2Face(s, 1, 0, 0, 40), h2Face(s, 0, 1, 0, 30), h2Face(s, -1, 0, 0, 0)}; };
    auto lInner = [](const TopoDS_Shape& s) { return std::vector<int>{h2Face(s, 0, 1, 0, 15), h2Face(s, 1, 0, 0, 15)}; };
    for (double a : {10.0, 30.0, -10.0, -30.0}) {
        char id[40]; std::snprintf(id, sizeof id, "K.Lout.%g", a); add(id, lp, lOuter, a, 0, up, std::numeric_limits<double>::quiet_NaN());
        std::snprintf(id, sizeof id, "K.Lin.%g", a); add(id, lp, lInner, a, 0, up, std::numeric_limits<double>::quiet_NaN());
    }
    add("K.Lin.-44.9", lp, lInner, -44.9, 0, up, std::numeric_limits<double>::quiet_NaN());
    add("K.Lin.44.9", lp, lInner, 44.9, 0, up, std::numeric_limits<double>::quiet_NaN());
    const TopoDS_Shape ub = h2UBody();
    auto slot = [](const TopoDS_Shape& s) { return std::vector<int>{h2Face(s, 1, 0, 0, 15), h2Face(s, -1, 0, 0, -25)}; };
    for (double a : {-10.0, -20.0, -44.9, 10.0}) { char id[32]; std::snprintf(id, sizeof id, "K.U.%g", a); add(id, ub, slot, a, 5, up, std::numeric_limits<double>::quiet_NaN()); }
    const TopoDS_Shape pocket = firstSolid(BRepAlgoAPI_Cut(box, BRepPrimAPI_MakeBox(gp_Pnt(0.5, 5, -1), gp_Pnt(20, 25, 21)).Shape()).Shape());
    auto pocketWalls = [](const TopoDS_Shape& s) {
        return std::vector<int>{h2Face(s, 1, 0, 0, 0.5), h2Face(s, -1, 0, 0, -20), h2Face(s, 0, 1, 0, 5), h2Face(s, 0, -1, 0, -25)};
    };
    for (double a : {5.0, 30.0, -5.0, -30.0}) { char id[32]; std::snprintf(id, sizeof id, "K.pocket.%g", a); add(id, pocket, pocketWalls, a, 0, up, std::numeric_limits<double>::quiet_NaN()); }
    const TopoDS_Shape two = firstSolid(BRepAlgoAPI_Cut(firstSolid(BRepAlgoAPI_Cut(box, BRepPrimAPI_MakeBox(gp_Pnt(5, 5, -1), gp_Pnt(19.75, 25, 21)).Shape()).Shape()),
                                                         BRepPrimAPI_MakeBox(gp_Pnt(20.25, 5, -1), gp_Pnt(35, 25, 21)).Shape()).Shape());
    auto twoWalls = [](const TopoDS_Shape& s) { return std::vector<int>{h2Face(s, -1, 0, 0, -19.75), h2Face(s, 1, 0, 0, 20.25)}; };
    for (double a : {5.0, 30.0, -5.0, -30.0}) { char id[32]; std::snprintf(id, sizeof id, "K.web.%g", a); add(id, two, twoWalls, a, 0, up, std::numeric_limits<double>::quiet_NaN()); }
    // S: stacked drafts
    auto stack = [&](const std::string& id, const TopoDS_Shape& in, std::vector<double> angles, double vExp) {
        H2Case c; c.id = id; c.in = in; c.vExp = vExp;
        bool first = true;
        for (double a : angles) {
            c.stages.push_back({first ? std::function<std::vector<int>(const TopoDS_Shape&)>(sides) : std::function<std::vector<int>(const TopoDS_Shape&)>(h2Slanted), a, 0, up});
            first = false;
        }
        cs.push_back(c);
    };
    stack("S.2x30", box, {30, 30}, h2Frustum(40, 30, 20, 30));
    stack("S.3x20", box, {20, 20, 20}, h2Frustum(40, 30, 20, 20));
    stack("S.back", box, {30, -30}, h2Frustum(40, 30, 20, -30));
    stack("S.thin.1x2", wall, {1, 1}, h2WallVolume(2, 40, 0, 1));
    stack("S.thin.1x3", wall, {1, 1, 1}, h2WallVolume(2, 40, 0, 1));
    for (auto& c : cs) if (c.id.rfind("S.thin", 0) == 0) { c.stages[0].pick = longSides; for (size_t k = 1; k < c.stages.size(); ++k) c.stages[k].pick = [](const TopoDS_Shape& sh) { std::vector<int> o; for (int i : h2Slanted(sh)) { BRepAdaptor_Surface sa(TopoDS::Face(mapOf(sh, TopAbs_FACE)(i))); if (std::abs(sa.Plane().Axis().Direction().Y()) > 0.5) o.push_back(i); } return o; }; }
    // T: thicken (offset outwards by d)
    auto thick = [&](const std::string& id, std::function<std::vector<int>(const TopoDS_Shape&)> pick, double d) {
        H2Case c; c.id = id; c.in = ub; c.thicken = true; c.thickenD = d; c.stages.push_back({pick, 0, 0, up}); cs.push_back(c);
    };
    for (double d : {2.0, 10.0, 15.0}) { char id[32]; std::snprintf(id, sizeof id, "T.floor.%g", d); thick(id, [](const TopoDS_Shape& s) { return std::vector<int>{h2Face(s, 0, 0, 1, 5)}; }, d); }
    for (double d : {20.0}) { char id[32]; std::snprintf(id, sizeof id, "T.floor.%g", d); thick(id, [](const TopoDS_Shape& s) { return std::vector<int>{h2Face(s, 0, 0, 1, 5)}; }, d); }
    for (double d : {4.0, 10.0, 12.0}) { char id[32]; std::snprintf(id, sizeof id, "T.wall.%g", d); thick(id, [](const TopoDS_Shape& s) { return std::vector<int>{h2Face(s, 1, 0, 0, 15)}; }, d); }
    return cs;
}
static void h2(const std::string& id) {
    if (id == "list") { for (const auto& c : h2Cases()) std::printf("%s\n", c.id.c_str()); return; }
    for (H2Case& c : h2Cases()) {
        if (c.id != id) continue;
        try {
            TopoDS_Shape cur = c.in;
            int expectShrink = 0;
            double bound = 1e-6;
            if (c.thicken) {
                BRepOffset_MakeOffset mo;
                mo.Initialize(cur, 0.0, Precision::Confusion(), BRepOffset_Skin, Standard_True, Standard_False, GeomAbs_Intersection, Standard_False);
                for (int i : c.stages[0].pick(cur)) mo.SetOffsetOnFace(faceAt(cur, i), c.thickenD);
                mo.MakeOffsetShape();
                if (!mo.IsDone() || mo.Shape().IsNull()) { std::printf("H2 %s REJECTED-BY-OCCT IsDone=false\n", id.c_str()); return; }
                if (explore(mo.Shape(), TopAbs_SOLID) != 1) { std::printf("H2 %s REJECTED-BY-OCCT solids=%d\n", id.c_str(), explore(mo.Shape(), TopAbs_SOLID)); return; }
                judgeH2(id, c.in, firstSolid(mo.Shape()), c.vExp, -1, 1e300);
                return;
            }
            for (size_t st = 0; st < c.stages.size(); ++st) {
                const H2Stage& s = c.stages[st];
                const std::vector<int> faces = s.pick(cur);
                for (int f : faces) if (f <= 0) { std::printf("H2 %s SETUP-ERROR face selector failed at stage %zu\n", id.c_str(), st); return; }
                const gp_Pnt origin(0, 0, s.nz);
                const gp_Pln neutral(origin, s.pull);
                BRepOffsetAPI_DraftAngle da(cur);
                for (int i : faces) {
                    da.Add(faceAt(cur, i), s.pull, s.deg * M_PI / 180, neutral);
                    if (!da.AddDone()) { std::printf("H2 %s REJECTED-BY-OCCT AddDone=false face=%d status=%d stage=%zu\n", id.c_str(), i - 1, static_cast<int>(da.Status()), st); return; }
                }
                da.Build();
                if (!da.IsDone()) { std::printf("H2 %s REJECTED-BY-OCCT IsDone=false stage=%zu\n", id.c_str(), st); return; }
                if (explore(da.Shape(), TopAbs_SOLID) != 1 || explore(da.Shape(), TopAbs_SHELL) != 1) { std::printf("H2 %s REJECTED-BY-OCCT solids=%d stage=%zu\n", id.c_str(), explore(da.Shape(), TopAbs_SOLID), st); return; }
                const TopoDS_Shape next = firstSolid(da.Shape());
                if (st + 1 == c.stages.size()) {
                    Bnd_Box fb;
                    for (int i : faces) BRepBndLib::AddOptimal(faceAt(cur, i), fb, Standard_False, Standard_False);
                    double lo = 1e300, hi = -1e300, scale = 1.0;
                    double x0, y0, z0, x1, y1, z1;
                    fb.Get(x0, y0, z0, x1, y1, z1);
                    scale = std::max({x1 - x0, y1 - y0, z1 - z0, 1.0});
                    for (double cx : {x0, x1}) for (double cy : {y0, y1}) for (double cz : {z0, z1}) {
                        const double pr = s.pull.X() * cx + s.pull.Y() * cy + s.pull.Z() * (cz - s.nz);
                        lo = std::min(lo, pr); hi = std::max(hi, pr);
                    }
                    const double tol = 1e-9 * scale;
                    bool parallel = true;  // the containment argument needs faces parallel to the pull direction
                    for (int i : faces) {
                        BRepAdaptor_Surface sa(TopoDS::Face(faceAt(cur, i)));
                        parallel = parallel && sa.GetType() == GeomAbs_Plane && std::abs(sa.Plane().Axis().Direction().Dot(s.pull)) < 1e-9;
                    }
                    if (!parallel) { lo = -1; hi = 1; }
                    if (lo >= -tol) expectShrink = s.deg > 0 ? 1 : -1;
                    else if (hi <= tol) expectShrink = s.deg > 0 ? -1 : 1;
                    for (int i : faces) {
                        GProp_GProps area;
                        BRepGProp::SurfaceProperties(faceAt(cur, i), area);
                        double flo, fhi;
                        // projection of the face on the pull direction from the neutral plane
                        Bnd_Box one;
                        BRepBndLib::AddOptimal(faceAt(cur, i), one, Standard_False, Standard_False);
                        double a0, b0, c0, a1, b1, c1;
                        one.Get(a0, b0, c0, a1, b1, c1);
                        flo = 1e300; fhi = -1e300;
                        for (double cx : {a0, a1}) for (double cy : {b0, b1}) for (double cz : {c0, c1}) {
                            const double pr = s.pull.X() * cx + s.pull.Y() * cy + s.pull.Z() * (cz - s.nz);
                            flo = std::min(flo, pr); fhi = std::max(fhi, pr);
                        }
                        bound += 2.0 * area.Mass() * std::max(std::abs(flo), std::abs(fhi)) * std::tan(std::abs(s.deg) * M_PI / 180);
                    }
                }
                cur = next;
            }
            judgeH2(id, c.in, cur, c.vExp, expectShrink, bound);
        } catch (const Standard_Failure& e) {
            std::printf("H2 %s THREW %s\n", id.c_str(), e.GetMessageString());
        }
        return;
    }
    std::printf("H2 %s UNKNOWN-CASE\n", id.c_str());
}

int main(int argc, char** argv) {
    if (argc > 3 && std::string(argv[1]) == "--h2" && std::string(argv[2]) == "--h2-case") {
        h2(argv[3]);
        return 0;
    }
    if (argc > 3 && std::string(argv[1]) == "--g5b" && std::string(argv[2]) == "--g5b-case") {
        g5b(argv[3]);
        return 0;
    }
    if (argc > 1 && std::string(argv[1]) == "--g5a") {
        g5a(argc > 3 && std::string(argv[2]) == "--g5a-case" ? argv[3] : "");
        return 0;
    }
    if (argc > 1 && std::string(argv[1]) == "--g3-naming") {
        g3();
        return 0;
    }
    s1();
    s2();
    s3();
    s4();
    s5();
    return 0;
}
