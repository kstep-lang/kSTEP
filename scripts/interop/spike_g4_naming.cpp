// Spike for ADR-0110 (Welle G4): (M1..M5) how BRepBuilderAPI_Copy + BRep_Builder (the construction of
// nativeMakeCompound) maps the edges of several single solids into the compound, and what a union does with such a
// compound; (O1..O10) what BRepOffsetAPI_MakeThickSolid::Generated reports for an OUTWARD shell, with the exact
// parameters of shellShapeImpl. Standalone; build and run via scripts/interop/verify-g4-naming.sh --spike.
#include <BRepAlgoAPI_Fuse.hxx>
#include <BRepBndLib.hxx>
#include <BRepBuilderAPI_Copy.hxx>
#include <BRepBuilderAPI_MakeEdge.hxx>
#include <BRepBuilderAPI_MakeFace.hxx>
#include <BRepBuilderAPI_MakePolygon.hxx>
#include <BRepBuilderAPI_MakeWire.hxx>
#include <BRepCheck_Analyzer.hxx>
#include <BRepFilletAPI_MakeFillet.hxx>
#include <BRepGProp.hxx>
#include <BRepOffsetAPI_MakeThickSolid.hxx>
#include <BRepPrimAPI_MakeBox.hxx>
#include <BRepPrimAPI_MakeCylinder.hxx>
#include <BRepPrimAPI_MakePrism.hxx>
#include <BRepPrimAPI_MakeRevol.hxx>
#include <BRep_Builder.hxx>
#include <BRep_Tool.hxx>
#include <Bnd_Box.hxx>
#include <GProp_GProps.hxx>
#include <Precision.hxx>
#include <Standard_Version.hxx>
#include <TopExp.hxx>
#include <TopExp_Explorer.hxx>
#include <TopTools_IndexedMapOfShape.hxx>
#include <TopTools_ListIteratorOfListOfShape.hxx>
#include <TopoDS.hxx>
#include <TopoDS_Compound.hxx>
#include <gp_Ax1.hxx>

#include <cmath>
#include <cstdio>
#include <memory>
#include <set>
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
static TopoDS_Shape solidOf(const TopoDS_Shape& s) {
    TopExp_Explorer ex(s, TopAbs_SOLID);
    return ex.More() ? TopoDS_Shape(ex.Current()) : s;
}
static std::string describeEdge(const TopoDS_Shape& e) {
    const TopoDS_Edge edge = TopoDS::Edge(e);
    if (BRep_Tool::Degenerated(edge)) return "degenerated";
    Bnd_Box b;
    BRepBndLib::AddOptimal(e, b, Standard_False, Standard_False);
    double x0, y0, z0, x1, y1, z1;
    b.Get(x0, y0, z0, x1, y1, z1);
    GProp_GProps p;
    BRepGProp::LinearProperties(e, p);
    char buf[200];
    std::snprintf(buf, sizeof buf, "x[%.4g,%.4g] y[%.4g,%.4g] z[%.4g,%.4g] L=%.5g", x0, x1, y0, y1, z0, z1, p.Mass());
    return buf;
}

static TopoDS_Wire square(double x0, double y0, double x1, double y1) {
    BRepBuilderAPI_MakePolygon p;
    p.Add(gp_Pnt(x0, y0, 0));
    p.Add(gp_Pnt(x1, y0, 0));
    p.Add(gp_Pnt(x1, y1, 0));
    p.Add(gp_Pnt(x0, y1, 0));
    p.Close();
    return p.Wire();
}
static TopoDS_Shape prism(const TopoDS_Wire& outer, const TopoDS_Wire* hole, double h) {
    BRepBuilderAPI_MakeFace f(outer, Standard_True);
    if (hole != nullptr) f.Add(TopoDS::Wire(hole->Reversed()));
    return BRepPrimAPI_MakePrism(f.Face(), gp_Vec(0, 0, h)).Shape();
}

// Exactly the construction of nativeMakeCompound, plus the Copy history per part.
static TopoDS_Shape compoundOf(const std::vector<TopoDS_Shape>& parts, const char* label) {
    std::vector<TopoDS_Shape> copies;
    std::vector<std::vector<std::pair<TopoDS_Shape, TopoDS_Shape>>> pairs;
    for (const TopoDS_Shape& part : parts) {
        TopTools_IndexedMapOfShape whole, unwrapped;
        TopExp::MapShapes(part, TopAbs_EDGE, whole);
        TopExp::MapShapes(solidOf(part), TopAbs_EDGE, unwrapped);
        bool same = whole.Extent() == unwrapped.Extent();
        for (int i = 1; same && i <= whole.Extent(); ++i) same = whole(i).IsSame(unwrapped(i));
        std::printf("   [%s M2] part edges %d, unwrapped %d, same indexing=%d\n", label, whole.Extent(), unwrapped.Extent(), same);
        BRepBuilderAPI_Copy copier(solidOf(part), Standard_True, Standard_False);
        copies.push_back(copier.Shape());
        pairs.emplace_back();
        for (int i = 1; i <= whole.Extent(); ++i) pairs.back().push_back({whole(i), copier.ModifiedShape(whole(i))});
    }
    BRep_Builder builder;
    TopoDS_Compound c;
    builder.MakeCompound(c);
    for (const TopoDS_Shape& s : copies) builder.Add(c, s);
    TopTools_IndexedMapOfShape edges;
    TopExp::MapShapes(c, TopAbs_EDGE, edges);
    std::set<int> used;
    int offset = 0, total = 0, missing = 0, duplicate = 0, offsetOk = 0;
    for (size_t k = 0; k < parts.size(); ++k) {
        for (size_t i = 0; i < pairs[k].size(); ++i) {
            const int idx = edges.FindIndex(pairs[k][i].second);
            ++total;
            if (idx <= 0) ++missing;
            else if (!used.insert(idx).second) ++duplicate;
            if (idx == offset + static_cast<int>(i) + 1) ++offsetOk;
        }
        offset += static_cast<int>(pairs[k].size());
    }
    std::printf("[%s] solids=%zu part edges total=%d compound edges=%d missing=%d duplicate=%d bijective=%d offsetArithmetic=%d/%d V=%.6f\n",
                label, parts.size(), total, edges.Extent(), missing, duplicate,
                (missing == 0 && duplicate == 0 && total == edges.Extent()) ? 1 : 0, offsetOk, total, volume(c));
    return c;
}

static void multiBody() {
    const TopoDS_Shape a = prism(square(5, 5, 15, 15), nullptr, 10);
    const TopoDS_Shape b = prism(square(25, 5, 35, 15), nullptr, 10);
    const TopoDS_Shape c = compoundOf({a, b}, "M1");

    const TopoDS_Wire hole = square(2, 2, 18, 18);
    compoundOf({prism(square(0, 0, 20, 20), &hole, 10), prism(square(6, 6, 14, 14), nullptr, 10),
                prism(square(30, 0, 40, 10), nullptr, 10)}, "M3");

    // M4: fuse the compound with a plate 40x20x4 and follow the 8 vertical boss edges.
    const TopoDS_Shape plate = BRepPrimAPI_MakeBox(40.0, 20.0, 4.0).Shape();
    BRepAlgoAPI_Fuse fuse(c, plate);
    const TopoDS_Shape raw = fuse.Shape();
    int solids = 0;
    for (TopExp_Explorer ex(raw, TopAbs_SOLID); ex.More(); ex.Next()) ++solids;
    const TopoDS_Shape result = solidOf(raw);
    std::printf("[M4] done=%d solids=%d faces=%d edges=%d V=%.6f\n", fuse.IsDone(), solids, count(result, TopAbs_FACE),
                count(result, TopAbs_EDGE), volume(result));
    TopTools_IndexedMapOfShape in, out;
    TopExp::MapShapes(c, TopAbs_EDGE, in);
    TopExp::MapShapes(result, TopAbs_EDGE, out);
    std::vector<TopoDS_Shape> boss;
    for (int i = 1; i <= in.Extent(); ++i) {
        Bnd_Box bb;
        BRepBndLib::AddOptimal(in(i), bb, Standard_False, Standard_False);
        double x0, y0, z0, x1, y1, z1;
        bb.Get(x0, y0, z0, x1, y1, z1);
        if (z1 - z0 < 9) continue;
        const auto& m = fuse.Modified(in(i));
        std::printf("   [M4] in %s Modified=%d IsDeleted=%d keptByIdentity=%d\n", describeEdge(in(i)).c_str(), m.Extent(),
                    fuse.IsDeleted(in(i)), out.FindIndex(in(i)) > 0);
        for (TopTools_ListIteratorOfListOfShape it(m); it.More(); it.Next()) {
            std::printf("        -> %s inResult=%d\n", describeEdge(it.Value()).c_str(), out.FindIndex(it.Value()) > 0);
            boss.push_back(it.Value());
        }
    }
    BRepFilletAPI_MakeFillet f(result);
    for (const TopoDS_Shape& e : boss) f.Add(1.0, TopoDS::Edge(e));
    const TopoDS_Shape rounded = f.Shape();
    std::printf("[M4 fillet] edges=%zu faces=%d V=%.4f\n", boss.size(), count(rounded, TopAbs_FACE), volume(rounded));
    // height 16
    BRepAlgoAPI_Fuse tall(compoundOf({prism(square(5, 5, 15, 15), nullptr, 16), prism(square(25, 5, 35, 15), nullptr, 16)}, "M4b"), plate);
    const TopoDS_Shape t = solidOf(tall.Shape());
    std::printf("[M4b] V=%.4f faces=%d\n", volume(t), count(t, TopAbs_FACE));
    {
        BRepFilletAPI_MakeFillet tf(t);
        TopTools_IndexedMapOfShape te;
        TopExp::MapShapes(t, TopAbs_EDGE, te);
        for (int i = 1; i <= te.Extent(); ++i) {
            Bnd_Box bb;
            BRepBndLib::AddOptimal(te(i), bb, Standard_False, Standard_False);
            double x0, y0, z0, x1, y1, z1;
            bb.Get(x0, y0, z0, x1, y1, z1);
            if (std::abs(z0 - 4) < 1e-3 && std::abs(z1 - 16) < 1e-3 && x1 - x0 < 1e-3 && y1 - y0 < 1e-3) tf.Add(1.0, TopoDS::Edge(te(i)));
        }
        const TopoDS_Shape r = tf.Shape();
        std::printf("[M4b fillet] faces=%d V=%.4f\n", count(r, TopAbs_FACE), volume(r));
    }

    // M5: revolve two regions about Y; one of them touches the axis in a second run.
    for (double inner : {2.0, 0.0}) {
        const gp_Ax1 y(gp_Pnt(0, 0, 0), gp_Dir(0, 1, 0));
        std::vector<TopoDS_Shape> parts;
        for (const TopoDS_Wire& w : {square(inner, 0, inner + 2, 3), square(6, 0, 8, 3)}) {
            BRepBuilderAPI_MakeFace face(w, Standard_True);
            BRepPrimAPI_MakeRevol rev(face.Face(), y);
            parts.push_back(rev.Shape());
        }
        const TopoDS_Shape rc = compoundOf(parts, inner > 0 ? "M5" : "M5-axis");
        std::printf("[M5] faces=%d edges=%d\n", count(rc, TopAbs_FACE), count(rc, TopAbs_EDGE));
    }
}

// ---------------------------------------------------------------------------------------------------------------
struct Shell {
    std::unique_ptr<BRepOffsetAPI_MakeThickSolid> maker;
    TopoDS_Shape result;
};
static Shell shell(const TopoDS_Shape& s, const std::vector<int>& open, double offset) {
    TopTools_IndexedMapOfShape faces;
    TopExp::MapShapes(s, TopAbs_FACE, faces);
    TopTools_ListOfShape closing;
    for (int i : open) closing.Append(faces(i));
    Shell r;
    r.maker = std::make_unique<BRepOffsetAPI_MakeThickSolid>();
    r.maker->MakeThickSolidByJoin(s, closing, offset, Precision::Confusion(), BRepOffset_Skin, Standard_True, Standard_False,
                                  GeomAbs_Intersection, Standard_False);
    r.maker->Build();
    if (r.maker->IsDone()) r.result = solidOf(r.maker->Shape());
    return r;
}
// Index (1-based) of the face whose centre is extreme along an axis (0..2), sign +1 / -1.
static int extremeFace(const TopoDS_Shape& s, int axis, int sign) {
    TopTools_IndexedMapOfShape faces;
    TopExp::MapShapes(s, TopAbs_FACE, faces);
    int best = 0;
    double v = -1e300;
    for (int i = 1; i <= faces.Extent(); ++i) {
        GProp_GProps p;
        BRepGProp::SurfaceProperties(faces(i), p);
        const double c = sign * p.CentreOfMass().Coord(axis + 1);
        if (c > v + 1e-9) { v = c; best = i; }
    }
    return best;
}
// A FORWARD solid holding the same shells with their composed orientation (the same TShapes, so the same edge indices).
static TopoDS_Shape forwardSolid(const TopoDS_Shape& solid) {
    if (solid.Orientation() != TopAbs_REVERSED) return solid;
    BRep_Builder builder;
    TopoDS_Solid out;
    builder.MakeSolid(out);
    for (TopExp_Explorer ex(solid, TopAbs_SHELL); ex.More(); ex.Next()) builder.Add(out, ex.Current());
    return out;
}
static void report(const char* label, const TopoDS_Shape& in, Shell& r, bool edgesToo = true) {
    if (!r.maker->IsDone()) { std::printf("[%s] IsDone()==false\n", label); return; }
    TopTools_IndexedMapOfShape inE, inF, outE, outF;
    TopExp::MapShapes(in, TopAbs_EDGE, inE);
    TopExp::MapShapes(in, TopAbs_FACE, inF);
    TopExp::MapShapes(r.result, TopAbs_EDGE, outE);
    TopExp::MapShapes(r.result, TopAbs_FACE, outF);
    std::printf("[%s] valid=%d faces=%d edges=%d V=%.6f\n", label, BRepCheck_Analyzer(r.result).IsValid(), outF.Extent(), outE.Extent(),
                volume(r.result));
    if (edgesToo) {
        for (int i = 1; i <= inE.Extent(); ++i) {
            std::string images;
            int n = 0;
            for (TopTools_ListIteratorOfListOfShape it(r.maker->Generated(inE(i))); it.More(); it.Next()) {
                if (it.Value().ShapeType() != TopAbs_EDGE) continue;
                ++n;
                images += " {" + describeEdge(it.Value()) + (outE.FindIndex(it.Value()) > 0 ? "" : " NOT-IN-RESULT") + "}";
            }
            std::printf("   [%s] edge %2d %s -> %d%s\n", label, i - 1, describeEdge(inE(i)).c_str(), n, images.c_str());
        }
    }
    for (int i = 1; i <= inF.Extent(); ++i) {
        int n = 0, inResult = 0;
        for (TopTools_ListIteratorOfListOfShape it(r.maker->Generated(inF(i))); it.More(); it.Next()) {
            if (it.Value().ShapeType() != TopAbs_FACE) continue;
            ++n;
            if (outF.FindIndex(it.Value()) > 0) ++inResult;
        }
        std::printf("   [%s] face %d -> generated faces %d (in result %d)\n", label, i - 1, n, inResult);
    }
}
static std::vector<TopoDS_Shape> verticalImages(const TopoDS_Shape& in, Shell& r) {
    TopTools_IndexedMapOfShape inE;
    TopExp::MapShapes(in, TopAbs_EDGE, inE);
    std::vector<TopoDS_Shape> out;
    for (int i = 1; i <= inE.Extent(); ++i) {
        Bnd_Box b;
        BRepBndLib::AddOptimal(inE(i), b, Standard_False, Standard_False);
        double x0, y0, z0, x1, y1, z1;
        b.Get(x0, y0, z0, x1, y1, z1);
        if (x1 - x0 > 1e-6 || y1 - y0 > 1e-6) continue;
        for (TopTools_ListIteratorOfListOfShape it(r.maker->Generated(inE(i))); it.More(); it.Next()) out.push_back(it.Value());
    }
    return out;
}

static void outward() {
    for (double h : {20.0, 30.0}) {
        const TopoDS_Shape box = BRepPrimAPI_MakeBox(40.0, 30.0, h).Shape();
        Shell r = shell(box, {extremeFace(box, 2, 1)}, 2.0);
        report(h == 20 ? "O1-O3,O5" : "O1-h30", box, r, h == 20);
        const auto v = verticalImages(box, r);
        std::printf("[O9 h=%g] thick solid orientation=%d (0 FORWARD, 1 REVERSED)\n", h, static_cast<int>(r.result.Orientation()));
        for (int normalised = 0; normalised < 2; ++normalised) {
            BRepFilletAPI_MakeFillet f(normalised ? forwardSolid(r.result) : r.result);
            for (const TopoDS_Shape& e : v) f.Add(1.0, TopoDS::Edge(e));
            const TopoDS_Shape rounded = f.Shape();
            std::printf("[O9 h=%g forward=%d] images=%zu faces=%d V=%.4f valid=%d\n", h, normalised, v.size(),
                        count(rounded, TopAbs_FACE), volume(rounded), BRepCheck_Analyzer(rounded).IsValid());
        }
    }
    const TopoDS_Shape box = BRepPrimAPI_MakeBox(40.0, 30.0, 20.0).Shape();
    {
        Shell r = shell(box, {extremeFace(box, 2, 1), extremeFace(box, 1, -1)}, 2.0);
        report("O4", box, r);
    }
    {
        const TopoDS_Shape cyl = BRepPrimAPI_MakeCylinder(10.0, 20.0).Shape();
        Shell r = shell(cyl, {extremeFace(cyl, 2, 1)}, 1.0);
        report("O6", cyl, r);
    }
    {
        BRepFilletAPI_MakeFillet f(box);
        TopTools_IndexedMapOfShape e;
        TopExp::MapShapes(box, TopAbs_EDGE, e);
        for (int i = 1; i <= e.Extent(); ++i) {
            Bnd_Box b;
            BRepBndLib::AddOptimal(e(i), b, Standard_False, Standard_False);
            double x0, y0, z0, x1, y1, z1;
            b.Get(x0, y0, z0, x1, y1, z1);
            if (z1 - z0 > 1) f.Add(3.0, TopoDS::Edge(e(i)));
        }
        const TopoDS_Shape rounded = solidOf(f.Shape());
        Shell r = shell(rounded, {extremeFace(rounded, 2, 1)}, 2.0);
        report("O7", rounded, r);
    }
    {
        BRepBuilderAPI_MakePolygon p;
        for (const auto& pt : {std::pair<double, double>{0, 0}, {40, 0}, {40, 10}, {20, 10}, {20, 30}, {0, 30}})
            p.Add(gp_Pnt(pt.first, pt.second, 0));
        p.Close();
        const TopoDS_Shape l = prism(p.Wire(), nullptr, 20);
        Shell r = shell(l, {extremeFace(l, 2, 1)}, 2.0);
        report("O8", l, r);
    }
    {
        Shell r = shell(box, {extremeFace(box, 2, 1)}, -2.0);
        report("O10 INWARD", box, r);
    }
}

int main() {
    std::printf("OCCT %s\n", OCC_VERSION_COMPLETE);
    multiBody();
    outward();
    return 0;
}
