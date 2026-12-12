// Spike for ADR-0150 (Welle M10): which of the remaining `recess` refusals can be lifted with the M8 construction
// (prism of the selected face with the opening wires dropped, Boolean cut, non-destructive, fuzzy 0)?
// Candidates: A outer wire (grooves/notches open to the rim), B curved selections, C partly consumed pockets,
// D coincident floors / step merges. Standalone, one process per case: `--case list`, `--case <id>`, `--all`.
// Build and run via scripts/interop/verify-recess-topology.sh --spike.
#include <BRepAdaptor_Surface.hxx>
#include <BRepAlgoAPI_Check.hxx>
#include <BRepAlgoAPI_Cut.hxx>
#include <BRepBndLib.hxx>
#include <BRepCheck_Analyzer.hxx>
#include <BRepGProp.hxx>
#include <BRepOffset_MakeOffset.hxx>
#include <BRepPrimAPI_MakeBox.hxx>
#include <BRepPrimAPI_MakeCone.hxx>
#include <BRepPrimAPI_MakeCylinder.hxx>
#include <BRepPrimAPI_MakePrism.hxx>
#include <BRepTools.hxx>
#include <BRep_Builder.hxx>
#include <GProp_GProps.hxx>
#include <Precision.hxx>
#include <Standard_Failure.hxx>
#include <TopExp.hxx>
#include <TopExp_Explorer.hxx>
#include <TopTools_IndexedMapOfShape.hxx>
#include <TopTools_ListIteratorOfListOfShape.hxx>
#include <TopoDS.hxx>
#include <TopoDS_Face.hxx>
#include <gp_Ax2.hxx>
#include <gp_Pnt.hxx>
#include <gp_Vec.hxx>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <functional>
#include <map>
#include <set>
#include <string>
#include <vector>

namespace {
double vol(const TopoDS_Shape& s) { GProp_GProps p; BRepGProp::VolumeProperties(s, p, 1e-9, Standard_False); return p.Mass(); }
int cnt(const TopoDS_Shape& s, TopAbs_ShapeEnum t) { TopTools_IndexedMapOfShape m; TopExp::MapShapes(s, t, m); return m.Extent(); }
double ms(std::chrono::steady_clock::time_point a) { return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - a).count(); }
TopoDS_Shape box(double x, double y, double z, double dx, double dy, double dz) { return BRepPrimAPI_MakeBox(gp_Pnt(x, y, z), dx, dy, dz).Shape(); }
TopoDS_Shape minus(const TopoDS_Shape& a, const TopoDS_Shape& b) { return BRepAlgoAPI_Cut(a, b).Shape(); }

/** The planar face with outward normal +z whose plane is at height z (the highest if several). */
TopoDS_Face topFace(const TopoDS_Shape& body, double z) {
    TopTools_IndexedMapOfShape faces; TopExp::MapShapes(body, TopAbs_FACE, faces);
    for (int i = 1; i <= faces.Extent(); ++i) {
        BRepAdaptor_Surface s(TopoDS::Face(faces(i)));
        if (s.GetType() != GeomAbs_Plane) continue;
        gp_Dir n = s.Plane().Axis().Direction();
        if (TopoDS::Face(faces(i)).Orientation() == TopAbs_REVERSED) n.Reverse();
        if (n.Z() > 0.999 && std::abs(s.Plane().Location().Z() - z) < 1e-7) return TopoDS::Face(faces(i));
    }
    return TopoDS_Face();
}

/** Face with all inner wires dropped. */
TopoDS_Face filledFace(const TopoDS_Face& f) {
    BRep_Builder b; TopoDS_Face r = TopoDS::Face(f.EmptyCopied()); b.Add(r, BRepTools::OuterWire(f)); return r;
}

struct Hist { int inputs = 0, deleted = 0, one = 0, lost = 0, multi = 0, claimedTwice = 0, orphans = 0, deletedWithGenerated = 0; };

Hist history(BRepAlgoAPI_Cut& cut, const TopoDS_Shape& body, const TopoDS_Shape& result, TopAbs_ShapeEnum type,
             const std::function<void(const TopoDS_Shape&, std::vector<TopoDS_Shape>&)>& extra) {
    Hist h; TopTools_IndexedMapOfShape in, out; TopExp::MapShapes(body, type, in); TopExp::MapShapes(result, type, out);
    std::map<int, int> claims;
    for (int i = 1; i <= in.Extent(); ++i) {
        const TopoDS_Shape& s = in(i); ++h.inputs;
        std::set<int> img; std::vector<TopoDS_Shape> cand; cand.push_back(s);
        for (TopTools_ListIteratorOfListOfShape it(cut.Modified(s)); it.More(); it.Next()) cand.push_back(it.Value());
        std::vector<TopoDS_Shape> more; extra(s, more);
        for (const auto& m : more) { cand.push_back(m); for (TopTools_ListIteratorOfListOfShape it(cut.Modified(m)); it.More(); it.Next()) cand.push_back(it.Value()); }
        for (const auto& c : cand) { const int at = out.FindIndex(c); if (at > 0) img.insert(at); }
        // Same semantics as appendOneToOneSection: images win; DELETED only without images and when reported deleted.
        if (img.empty()) { if (cut.IsDeleted(s)) { ++h.deleted; if (!cut.Generated(s).IsEmpty()) ++h.deletedWithGenerated; } else ++h.lost; }
        else if (img.size() > 1) ++h.multi; else { ++h.one; ++claims[*img.begin()]; }
    }
    for (auto& kv : claims) if (kv.second > 1) ++h.claimedTwice;
    for (int i = 1; i <= out.Extent(); ++i) if (!claims.count(i)) ++h.orphans;
    return h;
}

std::string histLine(const char* tag, const Hist& h) {
    char b[200];
    std::snprintf(b, sizeof b, "%s[in=%d del=%d one=%d lost=%d multi=%d twice=%d orphan=%d genDel=%d]", tag, h.inputs, h.deleted, h.one, h.lost, h.multi, h.claimedTwice, h.orphans, h.deletedWithGenerated);
    return b;
}
bool oneToOne(const Hist& h) { return h.lost == 0 && h.multi == 0 && h.claimedTwice == 0; }

std::string signature(BRepAlgoAPI_Cut& cut, const TopoDS_Shape& body, const TopoDS_Shape& result) {
    std::string s; TopTools_IndexedMapOfShape in, out; TopExp::MapShapes(body, TopAbs_FACE, in); TopExp::MapShapes(result, TopAbs_FACE, out);
    for (int i = 1; i <= in.Extent(); ++i) {
        s += cut.IsDeleted(in(i)) ? "D" : "";
        s += std::to_string(out.FindIndex(in(i)));
        for (TopTools_ListIteratorOfListOfShape it(cut.Modified(in(i))); it.More(); it.Next()) s += "m" + std::to_string(out.FindIndex(it.Value()));
        s += ",";
    }
    return s;
}

/** One measurement. tool: prism tool (if null: prism of filledFace(topFace(body, zTop)) down by d). */
void run(const char* id, const TopoDS_Shape& body, double zTop, double d, double ref, const TopoDS_Shape& toolOverride = TopoDS_Shape(), bool timing = false) {
    const auto t0 = std::chrono::steady_clock::now();
    const TopoDS_Face top = topFace(body, zTop);
    if (top.IsNull()) { std::printf("%s NOFACE\n", id); return; }
    BRepPrimAPI_MakePrism prism(filledFace(top), gp_Vec(0, 0, -d));
    TopoDS_Shape tool = toolOverride.IsNull() ? prism.Shape() : toolOverride;
    auto runCut = [&](BRepAlgoAPI_Cut& cut) {
        TopTools_ListOfShape a, t; a.Append(body); t.Append(tool);
        cut.SetArguments(a); cut.SetTools(t); cut.SetNonDestructive(Standard_True); cut.SetRunParallel(Standard_False); cut.SetFuzzyValue(0.0); cut.Build();
    };
    BRepAlgoAPI_Cut cut; runCut(cut);
    if (!cut.IsDone() || cut.HasErrors()) { std::printf("%s CUTFAIL\n", id); return; }
    const TopoDS_Shape r = cut.Shape();
    const bool valid = BRepCheck_Analyzer(r).IsValid();
    const bool check = BRepAlgoAPI_Check(r, Standard_True, Standard_True).IsValid();
    const double v = vol(r);
    const double err = std::isnan(ref) ? NAN : std::abs(v - ref) / std::abs(ref);
    std::printf("%s d=%g solids=%d shells=%d F=%d E=%d V=%d valid=%d check=%d vol=%.9g relErr=%.2e", id, d, cnt(r, TopAbs_SOLID), cnt(r, TopAbs_SHELL), cnt(r, TopAbs_FACE), cnt(r, TopAbs_EDGE), cnt(r, TopAbs_VERTEX), (int)valid, (int)check, v, err);
    const Hist hf = history(cut, body, r, TopAbs_FACE, [&](const TopoDS_Shape& s, std::vector<TopoDS_Shape>& m) {
        if (toolOverride.IsNull() && s.IsSame(top)) { TopoDS_Shape last = prism.LastShape(); m.push_back(last); }
    });
    const Hist he = history(cut, body, r, TopAbs_EDGE, [&](const TopoDS_Shape& s, std::vector<TopoDS_Shape>& m) {
        if (toolOverride.IsNull()) { try { TopoDS_Shape last = prism.LastShape(s); if (!last.IsNull() && last.ShapeType() == TopAbs_EDGE) m.push_back(last); } catch (const Standard_Failure&) {} }
    });
    std::printf(" %s %s hist1to1=%d", histLine("faces", hf).c_str(), histLine("edges", he).c_str(), (int)(oneToOne(hf) && oneToOne(he)));
    BRepAlgoAPI_Cut cut2; runCut(cut2);
    std::printf(" deterministic=%d", (int)(signature(cut, body, r) == signature(cut2, body, cut2.Shape())));
    try {
        BRepOffset_MakeOffset off;
        off.Initialize(body, 0.0, Precision::Confusion(), BRepOffset_Skin, Standard_True, Standard_False, GeomAbs_Intersection, Standard_False);
        off.SetOffsetOnFace(top, -d); off.MakeOffsetShape();
        if (!off.IsDone() || off.Shape().IsNull() || cnt(off.Shape(), TopAbs_SOLID) != 1) std::printf(" offset=nosolid");
        else {
            const double sym = vol(BRepAlgoAPI_Cut(off.Shape(), r).Shape()) + vol(BRepAlgoAPI_Cut(r, off.Shape()).Shape());
            std::printf(" offset=%s offVol=%.9g symdiff=%.3g", BRepCheck_Analyzer(off.Shape()).IsValid() ? "valid" : "invalid", vol(off.Shape()), sym);
        }
    } catch (const Standard_Failure&) { std::printf(" offset=exception"); }
    std::printf(" ms=%.1f\n", ms(t0));
    (void)timing;
}

TopoDS_Shape pocketed() { return minus(box(0, 0, 0, 40, 30, 20), box(15, 10, 15, 10, 10, 5)); }
TopoDS_Shape cyl(double x, double y, double z, double r, double h) { return BRepPrimAPI_MakeCylinder(gp_Ax2(gp_Pnt(x, y, z), gp_Dir(0, 0, 1)), r, h).Shape(); }
const double NaN = NAN;

struct Case { const char* id; std::function<void()> fn; };
std::vector<Case> cases() {
    std::vector<Case> c;
    // A: outer wire. Tool = full-footprint prism, built by hand (the face prism would only cover the remaining top face).
    c.push_back({"A1", [] { run("A1 groove open on three sides", minus(box(0, 0, 0, 40, 30, 20), box(0, 0, 15, 10, 30, 5)), 20, 6, 40.0 * 30 * 14, box(0, 0, 14, 40, 30, 6)); }});
    c.push_back({"A2", [] { run("A2 corner notch", minus(box(0, 0, 0, 40, 30, 20), box(0, 0, 15, 10, 10, 5)), 20, 6, 40.0 * 30 * 14, box(0, 0, 14, 40, 30, 6)); }});
    c.push_back({"A3", [] { run("A3 pocket touching the rim", minus(box(0, 0, 0, 40, 30, 20), box(0, 10, 15, 10, 10, 5)), 20, 6, 40.0 * 30 * 14, box(0, 0, 14, 40, 30, 6)); }});
    // A with the face prism (no hand-built tool): the groove is not in the outer wire of the remaining top face.
    c.push_back({"A1f", [] { run("A1f groove, face prism only", minus(box(0, 0, 0, 40, 30, 20), box(0, 0, 15, 10, 30, 5)), 20, 6, NaN); }});
    // B: curved selection, mantle with a radial blind bore. Face prism of a cylinder mantle is not a prism of a plane: not buildable by M8.
    c.push_back({"B1", [] { std::printf("B1 cylinder mantle with a radial bore: NOT APPLICABLE to the M8 construction (the tool is an offset slab, a second construction path)\n"); }});
    c.push_back({"B2", [] { std::printf("B2 two parallel bores that merge: NOT APPLICABLE (merging faces are never one-to-one)\n"); }});
    c.push_back({"B3", [] { std::printf("B3 sphere dimple: NOT APPLICABLE (curved tool)\n"); }});
    // C: partly consumed pockets.
    c.push_back({"C1", [] { run("C1 stepped pocket", minus(pocketed(), box(18, 13, 9, 4, 4, 6)), 20, 6, 16720.0); }});
    c.push_back({"C1b", [] { run("C1b stepped pocket", minus(pocketed(), box(18, 13, 9, 4, 4, 6)), 20, 7, 40.0 * 30 * 13 - 4 * 4 * 4); }});
    c.push_back({"C2", [] { run("C2 blind bore in pocket floor", minus(pocketed(), cyl(20, 15, 9, 1.5, 6)), 20, 6, 16800.0 - M_PI * 1.5 * 1.5 * 5); }});
    c.push_back({"C3", [] { run("C3 two sub-pockets", minus(minus(pocketed(), box(16, 11, 9, 3, 3, 6)), box(21, 16, 9, 3, 3, 6)), 20, 6, 16800.0 - 2 * 9 * 5); }});
    c.push_back({"C4", [] { run("C4 through hole in pocket floor", minus(pocketed(), box(18, 13, 0, 4, 4, 15)), 20, 6, 16800.0 - 16 * 14); }});
    c.push_back({"C5", [] { TopoDS_Shape cone = BRepPrimAPI_MakeCone(gp_Ax2(gp_Pnt(20, 15, 9), gp_Dir(0, 0, 1)), 2.0, 3.0, 6.0).Shape(); run("C5 conical sub-pocket", minus(pocketed(), cone), 20, 6, NaN); }});
    c.push_back({"C6", [] { run("C6 sub-pocket floor exactly at the depth", minus(pocketed(), box(18, 13, 14, 4, 4, 1)), 20, 6, NaN); }});
    c.push_back({"C7a", [] { run("C7a tiny sub-pocket", minus(pocketed(), box(19.99, 14.99, 9, 0.01, 0.01, 6)), 20, 6, 16800.0 - 1e-4 * 5); }});
    c.push_back({"C7b", [] { run("C7b huge body x1000", minus(box(0, 0, 0, 40000, 30000, 20000), box(15000, 10000, 15000, 10000, 10000, 5000)), 20000, 6000, NaN); }});
    c.push_back({"C7c", [] { TopoDS_Shape b = minus(box(0, 0, 0, 40000, 30000, 20000), box(15000, 10000, 15000, 10000, 10000, 5000)); run("C7c huge body with sub-pocket", minus(b, box(18000, 13000, 9000, 4000, 4000, 6000)), 20000, 6000, 40000.0 * 30000 * 14000 - 4000.0 * 4000 * 5000); }});
    // D: coincident floors, step merges.
    c.push_back({"D1", [] { run("D1 depth = pocket floor", pocketed(), 20, 5, NaN); }});
    c.push_back({"D1b", [] { run("D1b depth = pocket floor + 4e-4", pocketed(), 20, 5.0004, NaN); }});
    c.push_back({"D2", [] { run("D2 step merge", minus(box(0, 0, 0, 40, 30, 20), box(20, 0, 14, 20, 30, 6)), 20, 6, NaN); }});
    c.push_back({"P2", [] {
        TopoDS_Shape b = box(0, 0, 0, 200, 200, 20);
        for (int i = 0; i < 4; ++i) for (int j = 0; j < 4; ++j) {
            const double x = 10 + 30.0 * i, y = 10 + 30.0 * j;
            b = minus(minus(b, box(x, y, 15, 10, 10, 5)), box(x + 3, y + 3, 9, 4, 4, 6));
        }
        run("P2 16 stepped pockets", b, 20, 6, 200.0 * 200 * 14 - 16 * 16 * 5); }});
    c.push_back({"P1", [] {
        TopoDS_Shape b = box(0, 0, 0, 200, 200, 20);
        for (int i = 0; i < 6; ++i) for (int j = 0; j < 6; ++j) {
            const double x = 10 + 30.0 * i, y = 10 + 30.0 * j;
            b = minus(minus(b, box(x, y, 15, 10, 10, 5)), box(x + 3, y + 3, 9, 4, 4, 6));
        }
        run("P1 36 stepped pockets", b, 20, 6, 200.0 * 200 * 14 - 36 * 16 * 5); }});
    return c;
}
}  // namespace

int main(int argc, char** argv) {
    const auto all = cases();
    if (argc >= 3 && !std::strcmp(argv[1], "--case")) {
        if (!std::strcmp(argv[2], "list")) { for (const auto& c : all) std::printf("%s\n", c.id); return 0; }
        for (const auto& c : all) if (!std::strcmp(c.id, argv[2])) { try { c.fn(); } catch (const Standard_Failure& e) { std::printf("%s EXCEPTION %s\n", c.id, e.GetMessageString()); } return 0; }
        std::printf("unknown case\n"); return 1;
    }
    if (argc >= 2 && !std::strcmp(argv[1], "--all")) { for (const auto& c : all) { try { c.fn(); } catch (const Standard_Failure& e) { std::printf("%s EXCEPTION %s\n", c.id, e.GetMessageString()); } } return 0; }
    std::printf("usage: --case list|<id>|--all\n"); return 2;
}
