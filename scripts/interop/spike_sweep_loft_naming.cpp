// Spike for ADR-0129 (Welle K3): what BRepOffsetAPI_MakePipe::Generated (S1..S8) and
// BRepOffsetAPI_ThruSections::Generated / FirstShape / LastShape (L1..L6) report, built exactly like
// sweepRegionImpl / loftImpl of the bridge. Standalone; build and run via
// scripts/interop/verify-sweep-loft-naming.sh --spike.
#include <BRepAlgoAPI_Check.hxx>
#include <BRepBndLib.hxx>
#include <BRepBuilderAPI_MakeEdge.hxx>
#include <BRepBuilderAPI_MakeFace.hxx>
#include <BRepBuilderAPI_MakeWire.hxx>
#include <BRepCheck_Analyzer.hxx>
#include <BRepGProp.hxx>
#include <BRepOffsetAPI_MakePipe.hxx>
#include <BRepOffsetAPI_ThruSections.hxx>
#include <BRep_Tool.hxx>
#include <Bnd_Box.hxx>
#include <GC_MakeArcOfCircle.hxx>
#include <GProp_GProps.hxx>
#include <Geom_TrimmedCurve.hxx>
#include <Standard_Version.hxx>
#include <TopExp.hxx>
#include <TopExp_Explorer.hxx>
#include <TopTools_IndexedMapOfShape.hxx>
#include <TopTools_ListIteratorOfListOfShape.hxx>
#include <TopoDS.hxx>
#include <gp_Circ.hxx>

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

// ---- Sweep -------------------------------------------------------------------------------------
static TopoDS_Wire pathWire(const std::vector<Seg>& segs) {
    BRepBuilderAPI_MakeWire w;
    for (const Seg& s : segs) {
        gp_Pnt a(s.a.x, s.a.y, 0), b(s.b.x, s.b.y, 0);
        (void)a; (void)b;
    }
    return w.Wire();
}
struct P3 { double x, y, z; };
struct PSeg { bool arc; P3 a, m, b; };
static TopoDS_Wire spineOf(const std::vector<PSeg>& segs) {
    BRepBuilderAPI_MakeWire w;
    for (const PSeg& s : segs) {
        gp_Pnt a(s.a.x, s.a.y, s.a.z), b(s.b.x, s.b.y, s.b.z);
        if (!s.arc) {
            w.Add(BRepBuilderAPI_MakeEdge(a, b).Edge());
        } else {
            GC_MakeArcOfCircle m(a, gp_Pnt(s.m.x, s.m.y, s.m.z), b);
            Handle(Geom_TrimmedCurve) c = m.Value();
            w.Add(BRepBuilderAPI_MakeEdge(c, c->FirstParameter(), c->LastParameter()).Edge());
        }
    }
    return w.Wire();
}

static std::vector<std::string> sweepSignature;  // determinism check

static void sweepCase(const char* name, const TopoDS_Face& face, const TopoDS_Wire& spine, bool queryHistory = true) {
    printf("\n== %s\n", name);
    BRepOffsetAPI_MakePipe maker(spine, face);
    maker.Build();
    if (!maker.IsDone()) { printf("  MakePipe failed\n"); return; }
    TopoDS_Shape result = unwrap(maker.Shape());
    BRepCheck_Analyzer an(result);
    TopTools_IndexedMapOfShape edges, faceVerts, faceEdges;
    TopExp::MapShapes(result, TopAbs_EDGE, edges);
    TopExp::MapShapes(face, TopAbs_VERTEX, faceVerts);
    TopExp::MapShapes(face, TopAbs_EDGE, faceEdges);
    TopoDS_Vertex s1, s2;
    TopExp::Vertices(spine, s1, s2);
    printf("  result: valid=%d edges=%d volume=%.3f spineEdges=%d\n", an.IsValid(), edges.Extent(), volume(result),
           (int)[&] { TopTools_IndexedMapOfShape m; TopExp::MapShapes(spine, TopAbs_EDGE, m); return m.Extent(); }());
    if (!queryHistory) return;
    std::string sig;
    for (int v = 1; v <= faceVerts.Extent(); ++v) {
        gp_Pnt p = BRep_Tool::Pnt(TopoDS::Vertex(faceVerts(v)));
        std::vector<int> im;
        const TopTools_ListOfShape& g = maker.Generated(faceVerts(v));
        for (TopTools_ListIteratorOfListOfShape it(g); it.More(); it.Next())
            for (int i : images(it.Value(), edges)) { bool seen = false; for (int k : im) seen = seen || k == i; if (!seen) im.push_back(i); }
        printf("  SIDE vertex %d (%.2f,%.2f): n=%zu %s", v, p.X(), p.Y(), im.size(), list(im).c_str());
        for (int i : im) printf(" %s", edgeStr(edges(i + 1)).c_str());
        printf("\n");
        sig += list(im);
    }
    for (int e = 1; e <= faceEdges.Extent(); ++e) {
        const TopoDS_Shape& pe = faceEdges(e);
        std::vector<int> st, en;
        std::set<int> faceEdgesOf;
        int nfaces = 0;
        {
            const TopTools_ListOfShape& g = maker.Generated(pe);
            for (TopTools_ListIteratorOfListOfShape it(g); it.More(); it.Next()) {
                ++nfaces;
                for (int i : images(it.Value(), edges)) faceEdgesOf.insert(i);
            }
        }
        for (int i : images(maker.FirstShape(), edges)) if (faceEdgesOf.count(i)) st.push_back(i);
        for (int i : images(maker.LastShape(), edges)) if (faceEdgesOf.count(i)) en.push_back(i);
        printf("  (Generated(profileEdge) faces=%d)\n", nfaces);
        printf("  EDGE %d %s: START(first cap ∩ Generated faces)=%s END=%s", e, edgeStr(pe).c_str(), list(st).c_str(), list(en).c_str());
        for (int i : st) printf(" S:%s", edgeStr(edges(i + 1)).c_str());
        for (int i : en) printf(" E:%s", edgeStr(edges(i + 1)).c_str());
        printf("\n");
        sig += list(st) + list(en);
    }
    {
        std::vector<int> fs = images(maker.FirstShape(), edges), ls = images(maker.LastShape(), edges);
        printf("  FirstShape edges=%s LastShape edges=%s\n", list(fs).c_str(), list(ls).c_str());
    }
    sweepSignature.push_back(sig);
}

static void sweeps() {
    const double L = 100;
    std::vector<PSeg> straight = {{false, {0, 0, 0}, {0, 0, 0}, {0, 0, L}}};
    TopoDS_Wire spine = spineOf(straight);
    // S1/S2
    TopoDS_Face r1 = faceOf(wireOf(rect(-20, -15, 20, 15), 0));
    sweepCase("S1/S2 rectangle 40x30 along a line L=100", r1, spine);
    // S1 again with different parameters
    TopoDS_Face r2 = faceOf(wireOf(rect(-30, -15, 30, 15), 0));
    sweepCase("S1b rectangle 60x30 (parameter change)", r2, spine);
    // S3 line + arc + line (bend in XZ plane, radius 80)
    {
        double R = 80, a = M_PI / 4;
        double cx = R, cz = 20;  // centre of the arc at x=R after a 20 straight
        P3 p0{0, 0, 0}, p1{0, 0, 20};
        P3 pm{R - R * cos(a / 2), 0, 20 + R * sin(a / 2)};
        P3 p2{R - R * cos(a), 0, 20 + R * sin(a)};
        double dx = sin(a), dz = cos(a);
        P3 p3{p2.x + 30 * dx, 0, p2.z + 30 * dz};
        (void)cx; (void)cz;
        std::vector<PSeg> bent = {{false, p0, {}, p1}, {true, p1, pm, p2}, {false, p2, {}, p3}};
        sweepCase("S3 rectangle along line+arc+line", r1, spineOf(bent));
        // S6 arc radius close to profile reach (1.05 x reach 25)
        double R2 = 25 * 1.05;
        P3 q1{0, 0, 20};
        P3 qm{R2 - R2 * cos(a / 2), 0, 20 + R2 * sin(a / 2)};
        P3 q2{R2 - R2 * cos(a), 0, 20 + R2 * sin(a)};
        std::vector<PSeg> tight = {{false, p0, {}, q1}, {true, q1, qm, q2}};
        sweepCase("S6 rectangle, bend radius 1.05 x reach", r1, spineOf(tight));
    }
    // S4 rectangle with hole
    {
        TopoDS_Wire outer = wireOf(rect(-20, -15, 20, 15), 0), hole = wireOf(rect(-5, -5, 5, 5), 0);
        sweepCase("S4 rectangle with square hole", faceOf(outer, &hole), spine);
    }
    // S5 circle profile
    {
        gp_Circ c(gp_Ax2(gp_Pnt(0, 0, 0), gp::DZ()), 10);
        BRepBuilderAPI_MakeWire w(BRepBuilderAPI_MakeEdge(c).Edge());
        sweepCase("S5 circle r=10", faceOf(w.Wire()), spine);
    }
    // S7 off-centre profile
    sweepCase("S7 profile off the path start", faceOf(wireOf(rect(10, 10, 50, 40), 0)), spine);
    // S8 determinism: with and without Generated queries
    {
        BRepOffsetAPI_MakePipe a(spine, r1), b(spine, r1);
        a.Build(); b.Build();
        TopTools_IndexedMapOfShape ea, eb;
        TopExp::MapShapes(unwrap(a.Shape()), TopAbs_EDGE, ea);
        TopTools_IndexedMapOfShape fv;
        TopExp::MapShapes(r1, TopAbs_VERTEX, fv);
        for (int v = 1; v <= fv.Extent(); ++v) (void)b.Generated(fv(v));
        TopExp::MapShapes(unwrap(b.Shape()), TopAbs_EDGE, eb);
        bool same = ea.Extent() == eb.Extent();
        for (int i = 1; same && i <= ea.Extent(); ++i) same = edgeStr(ea(i)) == edgeStr(eb(i));
        printf("\n== S8 edge order identical with/without Generated queries: %s\n", same ? "yes" : "NO");
    }
}

// ---- Loft --------------------------------------------------------------------------------------
static void loftCase(const char* name, const std::vector<TopoDS_Wire>& wires, bool ruled) {
    printf("\n== %s (ruled=%d)\n", name, ruled);
    BRepOffsetAPI_ThruSections maker(Standard_True, ruled, 1e-6);
    for (const TopoDS_Wire& w : wires) maker.AddWire(w);
    maker.CheckCompatibility(Standard_True);
    maker.Build();
    if (!maker.IsDone()) { printf("  ThruSections failed\n"); return; }
    TopoDS_Shape result = unwrap(maker.Shape());
    BRepCheck_Analyzer an(result);
    TopTools_IndexedMapOfShape edges;
    TopExp::MapShapes(result, TopAbs_EDGE, edges);
    printf("  result: valid=%d edges=%d volume=%.3f\n", an.IsValid(), edges.Extent(), volume(result));
    for (size_t k = 0; k < wires.size(); ++k) {
        TopTools_IndexedMapOfShape verts, wedges;
        TopExp::MapShapes(wires[k], TopAbs_VERTEX, verts);
        TopExp::MapShapes(wires[k], TopAbs_EDGE, wedges);
        for (int v = 1; v <= verts.Extent(); ++v) {
            gp_Pnt p = BRep_Tool::Pnt(TopoDS::Vertex(verts(v)));
            std::vector<int> im;
            const TopTools_ListOfShape& g = maker.Generated(verts(v));
            for (TopTools_ListIteratorOfListOfShape it(g); it.More(); it.Next())
                if (it.Value().ShapeType() == TopAbs_EDGE)
                    for (int i : images(it.Value(), edges)) { bool seen = false; for (int q : im) seen = seen || q == i; if (!seen) im.push_back(i); }
            printf("  section %zu vertex %d (%.2f,%.2f): SIDE n=%zu %s", k, v, p.X(), p.Y(), im.size(), list(im).c_str());
            for (int i : im) printf(" %s", edgeStr(edges(i + 1)).c_str());
            printf("\n");
        }
        for (int e = 1; e <= wedges.Extent(); ++e) {
            std::set<int> fromFaces;
            std::vector<int> faceEdgesAll;
            const TopTools_ListOfShape& g = maker.Generated(wedges(e));
            int nfaces = 0;
            for (TopTools_ListIteratorOfListOfShape it(g); it.More(); it.Next()) {
                ++nfaces;
                for (int i : images(it.Value(), edges)) fromFaces.insert(i);
            }
            std::vector<int> cap;
            if (k == 0 || k + 1 == wires.size()) {
                std::vector<int> capEdges = images(k == 0 ? maker.FirstShape() : maker.LastShape(), edges);
                for (int i : capEdges) if (fromFaces.count(i)) cap.push_back(i);
            }
            printf("  section %zu edge %d %s: Generated shapes=%d (face edges=%zu) cap∩=%s", k, e,
                   edgeStr(wedges(e)).c_str(), nfaces, fromFaces.size(), list(cap).c_str());
            for (int i : cap) printf(" %s", edgeStr(edges(i + 1)).c_str());
            printf("\n");
        }
    }
    printf("  FirstShape edges=%s LastShape edges=%s\n", list(images(maker.FirstShape(), edges)).c_str(),
           list(images(maker.LastShape(), edges)).c_str());
}

static void lofts() {
    auto sq = [](double h, double z) { return wireOf(rect(-h, -h, h, h), z); };
    loftCase("L1 ruled square->square", {sq(10, 0), sq(15, 40)}, true);
    loftCase("L1b ruled square->square (params)", {sq(10, 0), sq(25, 40)}, true);
    loftCase("L2 smooth over 3 squares", {sq(10, 0), sq(15, 30), sq(12, 60)}, false);
    loftCase("L2b ruled over 3 squares", {sq(10, 0), sq(15, 30), sq(12, 60)}, true);
    loftCase("L3 ruled square->triangle (4 -> 3 segments)", {sq(10, 0), wireOf(ngon(3, 12), 40)}, true);
    loftCase("L3b ruled square->hexagon (4 -> 6 segments)", {sq(10, 0), wireOf(ngon(6, 12), 40)}, true);
    loftCase("L3c smooth square->hexagon", {sq(10, 0), wireOf(ngon(6, 12), 40)}, false);
    {
        gp_Circ c(gp_Ax2(gp_Pnt(0, 0, 0), gp::DZ()), 10);
        BRepBuilderAPI_MakeWire w(BRepBuilderAPI_MakeEdge(c).Edge());
        loftCase("L4 ruled circle->square", {w.Wire(), sq(12, 40)}, true);
    }
    loftCase("L6 ruled square -> rotated square (45 deg)", {sq(10, 0), wireOf(ngon(4, 14), 40)}, true);
}

int main() {
    printf("OCCT %s\n", OCC_VERSION_COMPLETE);
    sweeps();
    lofts();
    return 0;
}
