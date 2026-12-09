// Spike for ADR-0134 (Welle L4a): persistent FACE names. Measures (G) which faces BRepPrimAPI_MakePrism / MakeRevol /
// BRepOffsetAPI_MakePipe / ThruSections generate from a profile edge and its first/last copy, and (H) the fate of an
// operand face through transform, fillet/chamfer, boolean/hole/pocket, shell, draft and offset (thicken/recess), with
// exactly the Modified -> identity -> IsDeleted order of encodeEdgeHistory. Standalone; run via
// scripts/interop/verify-face-naming.sh --spike.
#include <BRepAlgoAPI_Common.hxx>
#include <BRepAlgoAPI_Cut.hxx>
#include <BRepAlgoAPI_Fuse.hxx>
#include <BRepBuilderAPI_MakeEdge.hxx>
#include <BRepBuilderAPI_MakeFace.hxx>
#include <BRepBuilderAPI_MakeWire.hxx>
#include <BRepBuilderAPI_Transform.hxx>
#include <BRepBuilderAPI_GTransform.hxx>
#include <BRepFilletAPI_MakeChamfer.hxx>
#include <BRepFilletAPI_MakeFillet.hxx>
#include <BRepGProp.hxx>
#include <BRepAdaptor_Surface.hxx>
#include <BRepOffsetAPI_DraftAngle.hxx>
#include <BRepOffsetAPI_MakePipe.hxx>
#include <BRepOffsetAPI_MakeThickSolid.hxx>
#include <BRepOffsetAPI_ThruSections.hxx>
#include <BRepOffset_MakeOffset.hxx>
#include <BRepPrimAPI_MakeBox.hxx>
#include <BRepPrimAPI_MakePrism.hxx>
#include <BRepPrimAPI_MakeRevol.hxx>
#include <BRep_Tool.hxx>
#include <GC_MakeArcOfCircle.hxx>
#include <GProp_GProps.hxx>
#include <Geom_Plane.hxx>
#include <Geom_TrimmedCurve.hxx>
#include <Precision.hxx>
#include <Standard_Failure.hxx>
#include <Standard_Version.hxx>
#include <TopExp.hxx>
#include <TopExp_Explorer.hxx>
#include <TopTools_IndexedDataMapOfShapeListOfShape.hxx>
#include <TopTools_IndexedMapOfShape.hxx>
#include <TopTools_ListIteratorOfListOfShape.hxx>
#include <TopoDS.hxx>
#include <gp_Ax1.hxx>
#include <gp_GTrsf.hxx>
#include <gp_Trsf.hxx>

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <set>
#include <string>
#include <vector>

struct Pt2 { double x, y; };
struct Seg { bool arc; Pt2 a, m, b; };  // arc: a -> m -> b

static Seg line(Pt2 a, Pt2 b) { return Seg{false, a, {0, 0}, b}; }
static Seg arc(Pt2 a, Pt2 m, Pt2 b) { return Seg{true, a, m, b}; }

static TopoDS_Wire wireOf(const std::vector<Seg>& segs, double z) {
    BRepBuilderAPI_MakeWire w;
    for (const Seg& s : segs) {
        gp_Pnt a(s.a.x, s.a.y, z), b(s.b.x, s.b.y, z);
        if (!s.arc) {
            w.Add(BRepBuilderAPI_MakeEdge(a, b).Edge());
        } else {
            GC_MakeArcOfCircle m(a, gp_Pnt(s.m.x, s.m.y, z), b);
            Handle(Geom_TrimmedCurve) c = m.Value();
            w.Add(BRepBuilderAPI_MakeEdge(c, c->FirstParameter(), c->LastParameter()).Edge());
        }
    }
    return w.Wire();
}
static std::vector<Seg> rect(double x0, double y0, double x1, double y1) {
    return {line({x0, y0}, {x1, y0}), line({x1, y0}, {x1, y1}), line({x1, y1}, {x0, y1}), line({x0, y1}, {x0, y0})};
}
static std::vector<Seg> ngon(int n, double r, double cx = 0, double cy = 0) {
    std::vector<Seg> v;
    for (int i = 0; i < n; ++i) {
        double a0 = 2 * M_PI * i / n, a1 = 2 * M_PI * (i + 1) / n;
        v.push_back(line({cx + r * cos(a0), cy + r * sin(a0)}, {cx + r * cos(a1), cy + r * sin(a1)}));
    }
    return v;
}
static TopoDS_Face faceOf(const TopoDS_Wire& outer, const TopoDS_Wire* hole = nullptr) {
    BRepBuilderAPI_MakeFace f(outer, Standard_True);
    if (hole) { TopoDS_Wire h = *hole; h.Reverse(); f.Add(h); }
    return f.Face();
}
static TopoDS_Shape unwrap(const TopoDS_Shape& s) {
    TopExp_Explorer ex(s, TopAbs_SOLID);
    return ex.More() ? TopoDS_Shape(ex.Current()) : s;
}
static double volume(const TopoDS_Shape& s) { GProp_GProps p; BRepGProp::VolumeProperties(s, p); return p.Mass(); }
static std::string edgeStr(const TopoDS_Shape& e) {
    const TopoDS_Edge edge = TopoDS::Edge(e);
    TopoDS_Vertex a, b;
    TopExp::Vertices(edge, a, b);
    gp_Pnt p = BRep_Tool::Pnt(a), q = BRep_Tool::Pnt(b);
    char buf[160];
    snprintf(buf, sizeof buf, "(%.2f,%.2f,%.2f)->(%.2f,%.2f,%.2f)", p.X(), p.Y(), p.Z(), q.X(), q.Y(), q.Z());
    return buf;
}
static std::vector<int> images(const TopoDS_Shape& s, const TopTools_IndexedMapOfShape& m, std::set<int>* all = nullptr) {
    std::vector<int> out;
    for (TopExp_Explorer ex(s, TopAbs_EDGE); ex.More(); ex.Next()) {
        if (BRep_Tool::Degenerated(TopoDS::Edge(ex.Current()))) continue;
        int i = m.FindIndex(ex.Current());
        if (i <= 0) continue;
        bool seen = false;
        for (int k : out) seen = seen || k == i - 1;
        if (!seen) out.push_back(i - 1);
        if (all) all->insert(i - 1);
    }
    return out;
}
static std::string list(const std::vector<int>& v) {
    std::string s = "[";
    for (size_t i = 0; i < v.size(); ++i) s += (i ? "," : "") + std::to_string(v[i]);
    return s + "]";
}


// ---- face helpers --------------------------------------------------------------------------------
static std::string faceStr(const TopoDS_Shape& f) {
    GProp_GProps p;
    BRepGProp::SurfaceProperties(f, p);
    gp_Pnt c = p.CentreOfMass();
    BRepAdaptor_Surface s(TopoDS::Face(f));
    char buf[200];
    if (s.GetType() == GeomAbs_Plane) {
        gp_Dir n = s.Plane().Axis().Direction();
        if (f.Orientation() == TopAbs_REVERSED) n.Reverse();
        snprintf(buf, sizeof buf, "plane n=(%.1f,%.1f,%.1f) c=(%.1f,%.1f,%.1f) A=%.1f", n.X(), n.Y(), n.Z(), c.X(), c.Y(), c.Z(), p.Mass());
    } else {
        snprintf(buf, sizeof buf, "curved(%d) c=(%.1f,%.1f,%.1f) A=%.1f", (int)s.GetType(), c.X(), c.Y(), c.Z(), p.Mass());
    }
    return buf;
}
static int findFace(const TopoDS_Shape& solid, double nx, double ny, double nz) {  // planar face with normal
    TopTools_IndexedMapOfShape fs; TopExp::MapShapes(solid, TopAbs_FACE, fs);
    for (int i = 1; i <= fs.Extent(); ++i) {
        BRepAdaptor_Surface s(TopoDS::Face(fs(i)));
        if (s.GetType() != GeomAbs_Plane) continue;
        gp_Dir n = s.Plane().Axis().Direction();
        if (fs(i).Orientation() == TopAbs_REVERSED) n.Reverse();
        if (std::abs(n.X() - nx) < 1e-6 && std::abs(n.Y() - ny) < 1e-6 && std::abs(n.Z() - nz) < 1e-6) return i;
    }
    return 0;
}
static std::vector<int> faceImages(const TopoDS_Shape& s, const TopTools_IndexedMapOfShape& m) {
    std::vector<int> out;
    for (TopExp_Explorer ex(s, TopAbs_FACE); ex.More(); ex.Next()) {
        int i = m.FindIndex(ex.Current());
        if (i > 0 && std::find(out.begin(), out.end(), i - 1) == out.end()) out.push_back(i - 1);
    }
    return out;
}
static std::vector<int> ancestorFaces(const TopoDS_Shape& result, const TopoDS_Shape& edge) {
    TopTools_IndexedDataMapOfShapeListOfShape anc;
    TopExp::MapShapesAndAncestors(result, TopAbs_EDGE, TopAbs_FACE, anc);
    TopTools_IndexedMapOfShape fs; TopExp::MapShapes(result, TopAbs_FACE, fs);
    std::vector<int> out;
    int idx = anc.FindIndex(edge);
    if (idx <= 0) return out;
    for (TopTools_ListIteratorOfListOfShape it(anc.FindFromIndex(idx)); it.More(); it.Next()) {
        int i = fs.FindIndex(it.Value());
        if (i > 0 && std::find(out.begin(), out.end(), i - 1) == out.end()) out.push_back(i - 1);
    }
    return out;
}
static std::vector<int> minus(std::vector<int> a, const std::vector<int>& b) {
    std::vector<int> out;
    for (int x : a) if (std::find(b.begin(), b.end(), x) == b.end()) out.push_back(x);
    return out;
}
static std::string describe(const TopoDS_Shape& result, const std::vector<int>& idx) {
    TopTools_IndexedMapOfShape fs; TopExp::MapShapes(result, TopAbs_FACE, fs);
    std::string s;
    for (int i : idx) s += "\n      -> face " + std::to_string(i) + ": " + faceStr(fs(i + 1));
    return s;
}

// ---- G: generators -----------------------------------------------------------------------------
template <class Maker>
static void reportGen(const char* tag, Maker& maker, const TopoDS_Shape& profileFace, const TopoDS_Shape& result, bool pipe) {
    TopTools_IndexedMapOfShape rf; TopExp::MapShapes(result, TopAbs_FACE, rf);
    TopTools_IndexedMapOfShape pe; TopExp::MapShapes(profileFace, TopAbs_EDGE, pe);
    printf("%s: result faces=%d vol=%.1f\n", tag, rf.Extent(), volume(result));
    for (int i = 1; i <= pe.Extent(); ++i) {
        std::vector<int> side;
        for (TopTools_ListIteratorOfListOfShape it(maker.Generated(pe(i))); it.More(); it.Next()) {
            for (int k : faceImages(it.Value(), rf)) if (std::find(side.begin(), side.end(), k) == side.end()) side.push_back(k);
        }
        std::vector<int> st, en;
        if (!pipe) {
            if constexpr (!std::is_same<Maker, BRepOffsetAPI_MakePipe>::value) {
                st = minus(ancestorFaces(result, maker.FirstShape(pe(i))), side);
                en = minus(ancestorFaces(result, maker.LastShape(pe(i))), side);
            }
        } else {
            // Pipe: START/END cap = faces of the first/last cap shape that touch a lateral edge of this source.
            std::vector<int> firstCap = faceImages(maker.FirstShape(), rf), lastCap = faceImages(maker.LastShape(), rf);
            st = firstCap; en = lastCap;
        }
        printf("  profile edge %d: SIDE=%s START=%s END=%s%s", i, list(side).c_str(), list(st).c_str(), list(en).c_str(), describe(result, side).c_str());
        printf("\n");
    }
}

static void generators() {
    printf("== G1 prism 40x30x10 and 60x30x10\n");
    for (double w : {40.0, 60.0}) {
        TopoDS_Face f = faceOf(wireOf(rect(0, 0, w, 30), 0));
        BRepPrimAPI_MakePrism m(f, gp_Vec(0, 0, 10)); m.Build();
        char tag[40]; snprintf(tag, sizeof tag, "G1 w=%.0f", w);
        reportGen(tag, m, f, m.Shape(), false);
    }
    printf("== G2 prism region with hole + arc + circle\n");
    {
        TopoDS_Wire outer = wireOf({line({0, 0}, {40, 0}), line({40, 0}, {40, 30}), line({40, 30}, {0, 30}), line({0, 30}, {0, 0})}, 0);
        TopoDS_Wire hole = wireOf(rect(10, 10, 20, 20), 0);
        TopoDS_Face f = faceOf(outer, &hole);
        BRepPrimAPI_MakePrism m(f, gp_Vec(0, 0, 10)); m.Build();
        reportGen("G2 rect-with-hole", m, f, m.Shape(), false);
        TopoDS_Wire ar = wireOf({line({0, 0}, {40, 0}), arc({40, 0}, {50, 15}, {40, 30}), line({40, 30}, {0, 30}), line({0, 30}, {0, 0})}, 0);
        TopoDS_Face f2 = faceOf(ar);
        BRepPrimAPI_MakePrism m2(f2, gp_Vec(0, 0, 10)); m2.Build();
        reportGen("G2 with arc", m2, f2, m2.Shape(), false);
        gp_Circ c(gp_Ax2(gp_Pnt(0, 0, 0), gp::DZ()), 10);
        BRepBuilderAPI_MakeWire cw(BRepBuilderAPI_MakeEdge(c).Edge());
        TopoDS_Face f3 = faceOf(cw.Wire());
        BRepPrimAPI_MakePrism m3(f3, gp_Vec(0, 0, 10)); m3.Build();
        reportGen("G2 circle", m3, f3, m3.Shape(), false);
    }
    printf("== G3 revolve 90 / 360 around Y axis (profile x in 10..30)\n");
    for (double ang : {90.0, 360.0}) {
        TopoDS_Face f = faceOf(wireOf(rect(10, 0, 30, 20), 0));
        gp_Ax1 ax(gp_Pnt(0, 0, 0), gp_Dir(0, 1, 0));
        char tag[40]; snprintf(tag, sizeof tag, "G3 angle=%.0f", ang);
        if (ang == 360.0) { BRepPrimAPI_MakeRevol m(f, ax); m.Build(); reportGen(tag, m, f, m.Shape(), false); }
        else { BRepPrimAPI_MakeRevol m(f, ax, ang * M_PI / 180.0); m.Build(); reportGen(tag, m, f, m.Shape(), false); }
    }
    printf("== G3b revolve with an edge on the axis (x in 0..20)\n");
    for (double ang : {90.0, 360.0}) {
        TopoDS_Face f = faceOf(wireOf(rect(0, 0, 20, 20), 0));
        gp_Ax1 ax(gp_Pnt(0, 0, 0), gp_Dir(0, 1, 0));
        char tag[40]; snprintf(tag, sizeof tag, "G3b angle=%.0f", ang);
        if (ang == 360.0) { BRepPrimAPI_MakeRevol m(f, ax); m.Build(); reportGen(tag, m, f, m.Shape(), false); }
        else { BRepPrimAPI_MakeRevol m(f, ax, ang * M_PI / 180.0); m.Build(); reportGen(tag, m, f, m.Shape(), false); }
    }
    printf("== G4 pipe: straight and line+quarter-arc+line spine\n");
    {
        TopoDS_Face f = faceOf(wireOf(rect(-2, -2, 2, 2), 0));
        BRepBuilderAPI_MakeWire sw(BRepBuilderAPI_MakeEdge(gp_Pnt(0, 0, 0), gp_Pnt(0, 0, 30)).Edge());
        BRepOffsetAPI_MakePipe m(sw.Wire(), f); m.Build();
        reportGen("G4 straight", m, f, m.Shape(), true);
        BRepBuilderAPI_MakeWire sw2;
        sw2.Add(BRepBuilderAPI_MakeEdge(gp_Pnt(0, 0, 0), gp_Pnt(0, 0, 10)).Edge());
        GC_MakeArcOfCircle ac(gp_Pnt(0, 0, 10), gp_Pnt(10 - 10 * cos(M_PI / 4), 0, 10 + 10 * sin(M_PI / 4)), gp_Pnt(10, 0, 20));
        sw2.Add(BRepBuilderAPI_MakeEdge(ac.Value()).Edge());
        sw2.Add(BRepBuilderAPI_MakeEdge(gp_Pnt(10, 0, 20), gp_Pnt(30, 0, 20)).Edge());
        BRepOffsetAPI_MakePipe m2(sw2.Wire(), f); m2.Build();
        if (m2.IsDone()) reportGen("G4 bent", m2, f, m2.Shape(), true); else printf("G4 bent failed\n");
    }
    printf("== G5 loft ruled 2 sections (4 vs 5 vertices) and 3 sections\n");
    {
        for (int variant = 0; variant < 2; ++variant) {
            BRepOffsetAPI_ThruSections m(Standard_True, Standard_True, 1e-6);
            TopoDS_Wire w0 = wireOf(rect(0, 0, 20, 20), 0);
            m.AddWire(w0);
            if (variant == 0) m.AddWire(wireOf(rect(2, 2, 18, 18), 10)); else { m.AddWire(wireOf(rect(2, 2, 18, 18), 10)); m.AddWire(wireOf(rect(4, 4, 16, 16), 20)); }
            m.Build();
            if (!m.IsDone()) { printf("G5 variant %d failed\n", variant); continue; }
            TopoDS_Face f0 = faceOf(w0);
            TopTools_IndexedMapOfShape rf; TopExp::MapShapes(m.Shape(), TopAbs_FACE, rf);
            TopTools_IndexedMapOfShape pe; TopExp::MapShapes(w0, TopAbs_EDGE, pe);
            printf("G5 variant %d: faces=%d\n", variant, rf.Extent());
            for (int i = 1; i <= pe.Extent(); ++i) {
                std::vector<int> side;
                for (TopTools_ListIteratorOfListOfShape it(m.Generated(pe(i))); it.More(); it.Next()) {
                    for (int k : faceImages(it.Value(), rf)) side.push_back(k);
                }
                printf("  section0 edge %d: SIDE=%s\n", i, list(side).c_str());
            }
            printf("  FirstShape faces=%s LastShape faces=%s\n", list(faceImages(m.FirstShape(), rf)).c_str(), list(faceImages(m.LastShape(), rf)).c_str());
        }
    }
}

// ---- H: operation fates --------------------------------------------------------------------------
template <class Maker>
static void fates(const char* tag, Maker& maker, const TopoDS_Shape& operand, const TopoDS_Shape& result) {
    TopTools_IndexedMapOfShape rf; TopExp::MapShapes(result, TopAbs_FACE, rf);
    TopTools_IndexedMapOfShape of; TopExp::MapShapes(operand, TopAbs_FACE, of);
    printf("%s: operand faces=%d result faces=%d vol=%.1f\n", tag, of.Extent(), rf.Extent(), volume(result));
    std::vector<int> uses(rf.Extent(), 0);
    std::vector<std::vector<int>> imgs(of.Extent());
    std::vector<const char*> st(of.Extent(), "Lost");
    for (int i = 1; i <= of.Extent(); ++i) {
        const TopoDS_Shape& f = of(i);
        const TopTools_ListOfShape& modified = maker.Modified(f);
        std::vector<int>& images = imgs[i - 1];
        for (TopTools_ListIteratorOfListOfShape it(modified); it.More(); it.Next()) {
            if (it.Value().ShapeType() != TopAbs_FACE) continue;
            int idx = rf.FindIndex(it.Value());
            if (idx > 0 && std::find(images.begin(), images.end(), idx - 1) == images.end()) images.push_back(idx - 1);
        }
        if (!images.empty()) st[i - 1] = "Modified";
        else if (modified.IsEmpty()) {
            int idx = rf.FindIndex(f);
            if (idx > 0) { st[i - 1] = "Kept"; images.push_back(idx - 1); }
            else if (maker.IsDeleted(f)) st[i - 1] = "Deleted";
        } else if (maker.IsDeleted(f)) st[i - 1] = "Deleted";
        for (int k : images) ++uses[k];
    }
    int shared = 0;
    for (int u : uses) if (u > 1) ++shared;
    for (int i = 1; i <= of.Extent(); ++i) {
        printf("  in %d [%s] %s => %s %s", i - 1, faceStr(of(i)).c_str(), "", st[i - 1], list(imgs[i - 1]).c_str());
        printf("%s\n", describe(result, imgs[i - 1]).c_str());
    }
    printf("  result faces claimed by more than one input face: %d\n", shared);
}

static TopoDS_Shape box(double x, double y, double z) {
    TopoDS_Face f = faceOf(wireOf(rect(0, 0, x, y), 0));
    BRepPrimAPI_MakePrism m(f, gp_Vec(0, 0, z)); m.Build();
    return m.Shape();
}

static void steps() {
    for (double w : {40.0, 60.0}) {
        printf("\n######## H with width %.0f\n", w);
        TopoDS_Shape b = box(w, 30, 10);
        {
            gp_Trsf t; t.SetTranslation(gp_Vec(5, 6, 7));
            BRepBuilderAPI_Transform tr(b, t, Standard_True); fates("H1 translate", tr, b, tr.Shape());
            gp_Trsf mi; mi.SetMirror(gp_Ax2(gp_Pnt(0, 0, 0), gp_Dir(1, 0, 0)));
            BRepBuilderAPI_Transform tm(b, mi, Standard_True); fates("H1 mirror", tm, b, tm.Shape());
            gp_Trsf sc; sc.SetScale(gp_Pnt(0, 0, 0), 2.0);
            BRepBuilderAPI_Transform ts(b, sc, Standard_True); fates("H1 scale", ts, b, ts.Shape());
        }
        {   // fillet of one top edge (adjacent to the top face and one lateral face)
            TopTools_IndexedMapOfShape fs0; TopExp::MapShapes(b, TopAbs_FACE, fs0);
            int top = findFace(b, 0, 0, 1);
            TopTools_IndexedMapOfShape te; TopExp::MapShapes(fs0(top), TopAbs_EDGE, te);
            BRepFilletAPI_MakeFillet fm(b); fm.Add(1.5, TopoDS::Edge(te(1))); fm.Build();
            if (fm.IsDone()) fates("H2 fillet one top edge", fm, b, fm.Shape()); else printf("H2 fillet failed\n");
            BRepFilletAPI_MakeChamfer cm(b); cm.Add(1.5, TopoDS::Edge(te(1))); cm.Build();
            if (cm.IsDone()) fates("H2 chamfer one top edge", cm, b, cm.Shape()); else printf("H2 chamfer failed\n");
        }
        {   // boolean: cut a slot splitting the top face into two; fuse; common; hole
            TopoDS_Shape slot = box(4, 40, 20);
            gp_Trsf t; t.SetTranslation(gp_Vec(w / 2 - 2, -5, -5));
            TopoDS_Shape slotT = BRepBuilderAPI_Transform(slot, t, Standard_True).Shape();
            BRepAlgoAPI_Cut cut(b, slotT); cut.SimplifyResult(); fates("H3 cut splitting slot", cut, b, cut.Shape());
            gp_Trsf t2; t2.SetTranslation(gp_Vec(w - 5, 5, 5));
            TopoDS_Shape blk = BRepBuilderAPI_Transform(box(10, 10, 10), t2, Standard_True).Shape();
            BRepAlgoAPI_Fuse fuse(b, blk); fuse.SimplifyResult(); fates("H3 fuse overlapping block", fuse, b, fuse.Shape());
            BRepAlgoAPI_Common com(b, blk); com.SimplifyResult(); fates("H3 common", com, b, com.Shape());
            gp_Trsf t3; t3.SetTranslation(gp_Vec(10, 10, -1));
            TopoDS_Shape cyl = BRepPrimAPI_MakePrism(faceOf([&] { gp_Circ c(gp_Ax2(gp_Pnt(0, 0, 0), gp::DZ()), 4); return BRepBuilderAPI_MakeWire(BRepBuilderAPI_MakeEdge(c).Edge()).Wire(); }()), gp_Vec(0, 0, 12)).Shape();
            TopoDS_Shape cylT = BRepBuilderAPI_Transform(cyl, t3, Standard_True).Shape();
            BRepAlgoAPI_Cut hole(b, cylT); hole.SimplifyResult(); fates("H3 hole through top face", hole, b, hole.Shape());
        }
        {   // pocket: prism tool from the top face (blind 3)
            TopoDS_Face tf = faceOf(wireOf(rect(5, 5, 15, 15), 11));
            BRepPrimAPI_MakePrism tool(tf, gp_Vec(0, 0, -4)); tool.Build();
            BRepAlgoAPI_Cut cut(b, tool.Shape()); fates("H4 pocket blind from top", cut, b, cut.Shape());
        }
        {   // shell INWARD / OUTWARD opening the top face
            TopTools_IndexedMapOfShape fs; TopExp::MapShapes(b, TopAbs_FACE, fs);
            int top = findFace(b, 0, 0, 1);
            for (double off : {-1.0, 1.0}) {
                TopTools_ListOfShape closing; closing.Append(fs(top));
                BRepOffsetAPI_MakeThickSolid ms;
                ms.MakeThickSolidByJoin(b, closing, off, Precision::Confusion(), BRepOffset_Skin, Standard_True, Standard_False, GeomAbs_Intersection, Standard_False);
                ms.Build();
                if (ms.IsDone()) fates(off < 0 ? "H5 shell INWARD open top" : "H5 shell OUTWARD open top", ms, b, ms.Shape());
                else printf("H5 shell failed\n");
            }
        }
        {   // draft one lateral face
            TopTools_IndexedMapOfShape fs; TopExp::MapShapes(b, TopAbs_FACE, fs);
            int lat = findFace(b, 1, 0, 0);
            BRepOffsetAPI_DraftAngle d(b);
            d.Add(TopoDS::Face(fs(lat)), gp_Dir(0, 0, 1), 5.0 * M_PI / 180.0, gp_Pln(gp_Pnt(0, 0, 0), gp::DZ()));
            d.Build();
            if (d.IsDone()) {
                TopTools_IndexedMapOfShape rf; TopExp::MapShapes(d.Shape(), TopAbs_FACE, rf);
                printf("H6 draft: faces=%d vol=%.1f\n", rf.Extent(), volume(d.Shape()));
                for (int i = 1; i <= fs.Extent(); ++i) {
                    TopoDS_Shape m = d.ModifiedShape(fs(i));
                    int idx = rf.FindIndex(m);
                    printf("  in %d [%s] => ModifiedFace idx=%d  same-as-input=%d\n", i - 1, faceStr(fs(i)).c_str(), idx - 1, (int)m.IsSame(fs(i)));
                }
            } else printf("H6 draft failed\n");
            // thicken-like offset of the whole shell outward by 1 (MakeOffset)
            BRepOffset_MakeOffset off;
            off.Initialize(b, 1.0, Precision::Confusion(), BRepOffset_Skin, Standard_True, Standard_False, GeomAbs_Intersection, Standard_False);
            off.MakeOffsetShape();
            if (off.IsDone()) {
                TopTools_IndexedMapOfShape rf; TopExp::MapShapes(off.Shape(), TopAbs_FACE, rf);
                printf("H6 offset(MakeOffset 1.0): faces=%d\n", rf.Extent());
                int uniq = 0;
                for (int i = 1; i <= fs.Extent(); ++i) {
                    const TopTools_ListOfShape& g = off.Generated(fs(i));
                    int n = 0; for (TopTools_ListIteratorOfListOfShape it(g); it.More(); it.Next()) ++n;
                    printf("  in %d Generated=%d\n", i - 1, n);
                    uniq += n == 1;
                }
                printf("  1:1 faces: %d of %d\n", uniq, fs.Extent());
            } else printf("H6 offset failed\n");
        }
    }
}

int main() {
    printf("OCCT %s\n", OCC_VERSION_COMPLETE);
    try {
        generators();
        steps();
    } catch (const Standard_Failure& e) {
        printf("Standard_Failure: %s\n", e.GetMessageString());
        return 1;
    }
    return 0;
}
