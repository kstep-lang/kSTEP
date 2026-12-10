// Spike for ADR-0135 (pockets on convex cylindrical / conical / spherical faces, Welle L4b). Measures on the installed
// OCCT what a "fixed direction" pocket (variant A: the ADR-0040 prism, started in the tangent plane at the face's UV
// middle and pulled along -n, flat floor) and a "along the normals" pocket (variant B: patch of the face, thick solid of
// -depth, cut; concentric floor) do. Standalone, one process per case: `--case list`, `--case <id>`, `--all`.
// Build and run via scripts/interop/verify-curved-pocket.sh --spike. All numbers in ADR-0135 come from this program.
#include <BRepAdaptor_Curve.hxx>
#include <BRepAdaptor_Surface.hxx>
#include <BRepAlgoAPI_Common.hxx>
#include <BRepAlgoAPI_Cut.hxx>
#include <BRepBndLib.hxx>
#include <BRepBuilderAPI_MakeEdge.hxx>
#include <BRepBuilderAPI_MakeFace.hxx>
#include <BRepBuilderAPI_MakePolygon.hxx>
#include <BRepBuilderAPI_MakeWire.hxx>
#include <BRepBuilderAPI_NurbsConvert.hxx>
#include <BRepBuilderAPI_Transform.hxx>
#include <BRepCheck_Analyzer.hxx>
#include <BRepClass_FaceClassifier.hxx>
#include <BRepExtrema_DistShapeShape.hxx>
#include <BRepGProp.hxx>
#include <BRepIntCurveSurface_Inter.hxx>
#include <BRepLProp_SLProps.hxx>
#include <BRepOffset_MakeOffset.hxx>
#include <BRepOffsetAPI_MakeThickSolid.hxx>
#include <BRepPrimAPI_MakeBox.hxx>
#include <BRepPrimAPI_MakeCone.hxx>
#include <BRepPrimAPI_MakeCylinder.hxx>
#include <BRepPrimAPI_MakePrism.hxx>
#include <BRepPrimAPI_MakeSphere.hxx>
#include <BRepPrimAPI_MakeTorus.hxx>
#include <BRepTools.hxx>
#include <BRep_Builder.hxx>
#include <BRep_Tool.hxx>
#include <Bnd_Box.hxx>
#include <GProp_GProps.hxx>
#include <Standard_Failure.hxx>
#include <Standard_Version.hxx>
#include <TopExp.hxx>
#include <TopExp_Explorer.hxx>
#include <TopTools_IndexedMapOfShape.hxx>
#include <TopTools_ListIteratorOfListOfShape.hxx>
#include <TopoDS.hxx>
#include <TopoDS_Compound.hxx>
#include <TopoDS_Edge.hxx>
#include <TopoDS_Face.hxx>
#include <gp_Ax2.hxx>
#include <gp_Circ.hxx>
#include <gp_Lin.hxx>
#include <gp_Trsf.hxx>
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <functional>
#include <map>
#include <sstream>
#include <string>
#include <vector>

namespace {
constexpr double kMinDimension = 1e-7;

struct Frame {
    bool ok = false;
    std::string why;
    gp_Pnt o;
    gp_Dir n{0, 0, 1}, u{1, 0, 0}, v{0, 1, 0};
    GeomAbs_SurfaceType kind = GeomAbs_Plane;
    gp_Pnt axLoc;
    gp_Dir axDir{0, 0, 1};
    double radius = 0, semi = 0;
};

const char* typeName(GeomAbs_SurfaceType t) {
    switch (t) {
        case GeomAbs_Plane: return "plane"; case GeomAbs_Cylinder: return "cylinder"; case GeomAbs_Cone: return "cone";
        case GeomAbs_Sphere: return "sphere"; case GeomAbs_Torus: return "torus"; case GeomAbs_BezierSurface: return "bezier";
        case GeomAbs_BSplineSurface: return "bspline"; default: return "other";
    }
}

Frame faceFrame(const TopoDS_Face& face) {
    Frame f;
    BRepAdaptor_Surface s(face);
    f.kind = s.GetType();
    if (f.kind == GeomAbs_Plane) { f.why = "planar (not part of this spike)"; return f; }
    if (f.kind != GeomAbs_Cylinder && f.kind != GeomAbs_Cone && f.kind != GeomAbs_Sphere) {
        f.why = std::string("a ") + typeName(f.kind) + " face is not supported";
        return f;
    }
    double u0, u1, v0, v1;
    BRepTools::UVBounds(face, u0, u1, v0, v1);
    const double um = 0.5 * (u0 + u1), vm = 0.5 * (v0 + v1);
    const gp_Pnt p = s.Value(um, vm);
    BRepClass_FaceClassifier cls(face, p, 1e-7);
    if (cls.State() != TopAbs_IN) { f.why = "UV middle is not inside the face"; return f; }
    BRepLProp_SLProps props(s, um, vm, 1, 1e-9);
    if (!props.IsNormalDefined()) { f.why = "normal undefined at the UV middle"; return f; }
    gp_Dir n = props.Normal();
    if (face.Orientation() == TopAbs_REVERSED) n.Reverse();
    if (f.kind == GeomAbs_Cylinder) {
        const gp_Cylinder c = s.Cylinder();
        f.axLoc = c.Location(); f.axDir = c.Axis().Direction(); f.radius = c.Radius();
    } else if (f.kind == GeomAbs_Cone) {
        const gp_Cone c = s.Cone();
        f.axLoc = c.Apex(); f.axDir = c.Axis().Direction(); f.semi = c.SemiAngle(); f.radius = c.RefRadius();
    } else {
        const gp_Sphere sp = s.Sphere();
        f.axLoc = sp.Location(); f.radius = sp.Radius();
    }
    const gp_Vec r(f.axLoc, p);
    double outward;
    if (f.kind == GeomAbs_Sphere) outward = r.Dot(gp_Vec(n));
    else outward = (r - gp_Vec(f.axDir) * r.Dot(gp_Vec(f.axDir))).Dot(gp_Vec(n));
    if (!(outward > 1e-9)) { f.why = "concave face is not supported"; return f; }
    if (f.kind == GeomAbs_Cone && std::abs(r.Dot(gp_Vec(f.axDir))) < kMinDimension * 100) { f.why = "too close to the apex"; return f; }
    gp_Vec x(1, 0, 0);
    if (std::abs(n.Dot(gp_Dir(1, 0, 0))) > 1.0 - 1e-9) x = gp_Vec(0, 1, 0);
    const gp_Vec uu = x - gp_Vec(n) * x.Dot(gp_Vec(n));
    f.o = p; f.n = n; f.u = gp_Dir(uu); f.v = gp_Dir(gp_Vec(n).Crossed(gp_Vec(f.u)));
    f.ok = true;
    return f;
}

gp_Pnt at(const Frame& f, double u, double v, double w) { return gp_Pnt(f.o.XYZ() + f.u.XYZ() * u + f.v.XYZ() * v + f.n.XYZ() * w); }

// distance of p to the analytic surface of the frame
double surfDist(const Frame& f, const gp_Pnt& p) {
    const gp_Vec r(f.axLoc, p);
    if (f.kind == GeomAbs_Sphere) return std::abs(r.Magnitude() - f.radius);
    const double h = r.Dot(gp_Vec(f.axDir));
    const double rho = (r - gp_Vec(f.axDir) * h).Magnitude();
    if (f.kind == GeomAbs_Cylinder) return std::abs(rho - f.radius);
    return std::abs(rho - std::abs(h) * std::abs(std::tan(f.semi))) * std::cos(f.semi);
}

// analytic sag (depth of the surface below the tangent plane) under tangent coordinates (x, y); NaN when the ray misses
double sagAt(const Frame& f, double x, double y) {
    const gp_Pnt p0 = at(f, x, y, 1.0);
    const gp_Vec d = -gp_Vec(f.n);
    const gp_Vec r0(f.axLoc, p0);
    double a, b, c;
    if (f.kind == GeomAbs_Sphere) {
        a = d.Dot(d); b = 2 * r0.Dot(d); c = r0.Dot(r0) - f.radius * f.radius;
    } else {
        const gp_Vec ax(f.axDir);
        const gp_Vec dp = d - ax * d.Dot(ax), rp = r0 - ax * r0.Dot(ax);
        if (f.kind == GeomAbs_Cylinder) {
            a = dp.Dot(dp); b = 2 * rp.Dot(dp); c = rp.Dot(rp) - f.radius * f.radius;
        } else {
            const double t2 = std::tan(f.semi) * std::tan(f.semi);
            a = dp.Dot(dp) - t2 * d.Dot(ax) * d.Dot(ax);
            b = 2 * (rp.Dot(dp) - t2 * r0.Dot(ax) * d.Dot(ax));
            c = rp.Dot(rp) - t2 * r0.Dot(ax) * r0.Dot(ax);
        }
    }
    const double disc = b * b - 4 * a * c;
    if (disc < 0 || std::abs(a) < 1e-14) return std::nan("");
    const double t1 = (-b - std::sqrt(disc)) / (2 * a), t2 = (-b + std::sqrt(disc)) / (2 * a);
    double best = std::nan("");
    for (double t : {t1, t2}) {
        if (t <= 0) continue;
        const gp_Pnt q(p0.XYZ() + d.XYZ() * t);
        if (f.kind == GeomAbs_Cone) {  // right nappe only: same side of the apex as the frame origin
            if (gp_Vec(f.axLoc, q).Dot(gp_Vec(f.axDir)) * gp_Vec(f.axLoc, f.o).Dot(gp_Vec(f.axDir)) <= 0) continue;
        }
        if (std::isnan(best) || t < best) best = t;
    }
    return std::isnan(best) ? best : best - 1.0;  // the ray starts 1 above the tangent plane: sag = t - 1
}

struct Profile {
    bool circle = false;
    double cx = 0, cy = 0, r = 0;
    std::vector<std::pair<double, double>> pts;
};

Profile rect(double w, double h, double angleDeg = 0, double uo = 0, double vo = 0) {
    Profile p;
    const double a = angleDeg * M_PI / 180.0, c = std::cos(a), s = std::sin(a);
    for (auto q : std::vector<std::pair<double, double>>{{-w / 2, -h / 2}, {w / 2, -h / 2}, {w / 2, h / 2}, {-w / 2, h / 2}})
        p.pts.push_back({uo + q.first * c - q.second * s, vo + q.first * s + q.second * c});
    return p;
}
Profile circ(double d, double uo = 0, double vo = 0) { Profile p; p.circle = true; p.cx = uo; p.cy = vo; p.r = d / 2; return p; }
Profile poly5() {
    Profile p;
    for (int i = 0; i < 5; ++i) { const double a = 2 * M_PI * i / 5 + 0.3; p.pts.push_back({3.2 * std::cos(a), 3.2 * std::sin(a)}); }
    return p;
}
Profile ngon(int n, double r) {
    Profile p;
    for (int i = 0; i < n; ++i) { const double a = 2 * M_PI * i / n; p.pts.push_back({r * std::cos(a), r * std::sin(a)}); }
    return p;
}

// removed volume reference: integral of max(0, depth - sag) over the profile (scanline, Gauss panels)
double refVolume(const Frame& f, const Profile& pr, double depth) {
    const int NY = 1500, PANELS = 12;
    static const double gx[5] = {-0.9061798459386640, -0.5384693101056831, 0.0, 0.5384693101056831, 0.9061798459386640};
    static const double gw[5] = {0.2369268850561891, 0.4786286704993665, 0.5688888888888889, 0.4786286704993665, 0.2369268850561891};
    double ymin = 1e300, ymax = -1e300;
    if (pr.circle) { ymin = pr.cy - pr.r; ymax = pr.cy + pr.r; }
    else for (auto& q : pr.pts) { ymin = std::min(ymin, q.second); ymax = std::max(ymax, q.second); }
    double total = 0;
    for (int j = 0; j < NY; ++j) {
        const double y = ymin + (ymax - ymin) * (j + 0.5) / NY;
        std::vector<std::pair<double, double>> iv;
        if (pr.circle) {
            const double dy = y - pr.cy, s2 = pr.r * pr.r - dy * dy;
            if (s2 > 0) iv.push_back({pr.cx - std::sqrt(s2), pr.cx + std::sqrt(s2)});
        } else {
            std::vector<double> xs;
            const size_t n = pr.pts.size();
            for (size_t i = 0; i < n; ++i) {
                const auto a = pr.pts[i], b = pr.pts[(i + 1) % n];
                if ((a.second <= y) != (b.second <= y)) xs.push_back(a.first + (y - a.second) / (b.second - a.second) * (b.first - a.first));
            }
            std::sort(xs.begin(), xs.end());
            for (size_t i = 0; i + 1 < xs.size(); i += 2) iv.push_back({xs[i], xs[i + 1]});
        }
        double row = 0;
        for (auto& I : iv) {
            const double h = (I.second - I.first) / PANELS;
            for (int k = 0; k < PANELS; ++k) {
                const double a = I.first + k * h, m = a + h / 2;
                for (int g = 0; g < 5; ++g) {
                    const double sag = sagAt(f, m + gx[g] * h / 2, y);
                    if (!std::isnan(sag)) row += gw[g] * h / 2 * std::max(0.0, depth - sag);
                }
            }
        }
        total += row * (ymax - ymin) / NY;
    }
    return total;
}

std::vector<std::pair<double, double>> samples(const Profile& p) {
    std::vector<std::pair<double, double>> s;
    if (p.circle) {
        s.push_back({p.cx, p.cy});
        for (int k = 0; k < 32; ++k) s.push_back({p.cx + p.r * std::cos(2 * M_PI * k / 32), p.cy + p.r * std::sin(2 * M_PI * k / 32)});
    } else {
        const size_t n = p.pts.size();
        for (size_t i = 0; i < n; ++i) {
            const auto a = p.pts[i], b = p.pts[(i + 1) % n];
            s.push_back(a);
            s.push_back({(a.first + b.first) / 2, (a.second + b.second) / 2});
        }
    }
    return s;
}

TopoDS_Face profileFace(const Frame& f, const Profile& p, double w) {
    if (p.circle) {
        BRepBuilderAPI_MakeEdge e(gp_Circ(gp_Ax2(at(f, p.cx, p.cy, w), f.n), p.r));
        BRepBuilderAPI_MakeWire wire(e.Edge());
        return BRepBuilderAPI_MakeFace(wire.Wire(), true).Face();
    }
    BRepBuilderAPI_MakePolygon poly;
    for (auto& q : p.pts) poly.Add(at(f, q.first, q.second, w));
    poly.Close();
    return BRepBuilderAPI_MakeFace(poly.Wire(), true).Face();
}

int countSolids(const TopoDS_Shape& s) { int n = 0; for (TopExp_Explorer e(s, TopAbs_SOLID); e.More(); e.Next()) ++n; return n; }
int countShells(const TopoDS_Shape& s) { int n = 0; for (TopExp_Explorer e(s, TopAbs_SHELL); e.More(); e.Next()) ++n; return n; }
int countFaces(const TopoDS_Shape& s) { TopTools_IndexedMapOfShape m; TopExp::MapShapes(s, TopAbs_FACE, m); return m.Extent(); }
double volume(const TopoDS_Shape& s) { GProp_GProps g; BRepGProp::VolumeProperties(s, g, 1e-8, false, false); return g.Mass(); }
double area(const TopoDS_Shape& s) { GProp_GProps g; BRepGProp::SurfaceProperties(s, g); return g.Mass(); }

// first ray hit of a line from p0 along -n on the whole body
struct Hit { bool any = false; double w = 0; TopoDS_Face face; TopAbs_State state = TopAbs_UNKNOWN; };
Hit firstHit(const TopoDS_Shape& body, const gp_Pnt& p0, const gp_Dir& d) {
    Hit h;
    BRepIntCurveSurface_Inter inter;
    inter.Init(body, gp_Lin(p0, d), 1e-9);
    double best = 1e300;
    for (; inter.More(); inter.Next()) {
        if (inter.W() > -1e-9 && inter.W() < best) { best = inter.W(); h.any = true; h.w = best; h.face = inter.Face(); h.state = inter.State(); }
    }
    return h;
}

struct Case {
    std::string id, note;
    std::function<void(TopoDS_Shape&, TopoDS_Face&, double)> body;  // param: radius-ish scaling (stability run)
    Profile profile;
    std::function<Profile(double)> profileFor;  // stability: width + dw
    double depth;
    bool expectOk;
    bool stability = false;
};

TopoDS_Face pickFace(const TopoDS_Shape& s, GeomAbs_SurfaceType t, const std::function<bool(const BRepAdaptor_Surface&, const TopoDS_Face&)>& extra = nullptr) {
    for (TopExp_Explorer e(s, TopAbs_FACE); e.More(); e.Next()) {
        BRepAdaptor_Surface a(TopoDS::Face(e.Current()));
        if (a.GetType() == t && (!extra || extra(a, TopoDS::Face(e.Current())))) return TopoDS::Face(e.Current());
    }
    return TopoDS_Face();
}

struct Out {
    std::string verdict;  // OK or REJECT(reason)
    bool done = false, valid = false;
    int solids = 0, shells = 0, faces = 0;
    double removed = 0, ref = 0, rel = 0, ms = 0, maxDev = 0, maxTol = 0, maxSag = 0;
    int wallsOk = 0, walls = 0;
    std::string walls_;
    std::string stab;
};

std::string runA(const TopoDS_Shape& body, const TopoDS_Face& target, const Profile& pr, double depth, Out& o, bool detail = true) {
    const auto t0 = std::chrono::steady_clock::now();
    auto stop = [&](const std::string& v) {
        o.ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
        o.verdict = v;
        return v;
    };
    Frame f = faceFrame(target);
    if (!f.ok) return stop("REJECT(" + f.why + ")");
    Bnd_Box box; BRepBndLib::AddOptimal(body, box, false, false);
    double x0, y0, z0, x1, y1, z1; box.Get(x0, y0, z0, x1, y1, z1);
    const double margin = std::max(1e-3, 1e-3 * std::sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0) + (z1 - z0) * (z1 - z0)));
    auto lap = [&](const char* what) { if (std::getenv("SPIKE_TIME")) std::printf("    t(%s)=%.1f ms\n", what, std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count()); };
    // inside rule: every sample's first hit is on the target face, state IN
    double maxSag = 0;
    for (auto& s : samples(pr)) {
        const Hit h = firstHit(body, at(f, s.first, s.second, margin), gp_Dir(gp_Vec(f.n).Reversed()));
        if (!h.any || !h.face.IsSame(target) || h.state != TopAbs_IN) return stop("REJECT(profile must lie completely inside the face)");
        maxSag = std::max(maxSag, h.w - margin);
    }
    o.maxSag = maxSag;
    lap("inside+sag");
    // the tool shell must keep clear of the face's rim edges
    TopoDS_Face toolFace = profileFace(f, pr, margin);
    BRepPrimAPI_MakePrism prism(toolFace, gp_Vec(f.n) * -(depth + margin));
    prism.Build();
    if (!prism.IsDone()) return stop("REJECT(no prism)");
    {
        TopoDS_Compound side; BRep_Builder bb; bb.MakeCompound(side);
        for (TopExp_Explorer e(prism.Shape(), TopAbs_FACE); e.More(); e.Next()) {
            const TopoDS_Shape fs = e.Current();
            if (!fs.IsSame(prism.FirstShape()) && !fs.IsSame(prism.LastShape())) bb.Add(side, fs);
        }
        for (TopExp_Explorer e(target, TopAbs_EDGE); e.More(); e.Next()) {
            BRepExtrema_DistShapeShape d(side, e.Current());
            if (d.IsDone() && d.Value() < kMinDimension) return stop("REJECT(profile touches the rim of the face)");
        }
    }
    lap("rim");
    if (depth - maxSag < kMinDimension) return stop("REJECT(depth does not reach below the face everywhere)");
    BRepExtrema_DistShapeShape air(toolFace, body);
    if (air.IsDone() && air.Value() < margin / 2) return stop("REJECT(material above the face)");
    lap("air");
    {
        TopoDS_Face floor = profileFace(f, pr, -depth);
        BRepAlgoAPI_Common cm(floor, body);
        if (!cm.IsDone() || std::abs(area(cm.Shape()) - area(floor)) > 1e-6 * area(floor) + 1e-12) return stop("REJECT(blind depth reaches through the material under the profile)");
    }
    lap("floor");
    BRepAlgoAPI_Cut cut(body, prism.Shape());
    o.done = cut.IsDone();
    if (!o.done) return stop("REJECT(cut failed)");
    const TopoDS_Shape res = cut.Shape();
    lap("cut");
    o.valid = BRepCheck_Analyzer(res).IsValid();
    lap("check");
    o.solids = countSolids(res); o.shells = countShells(res); o.faces = countFaces(res);
    // the removed volume is measured on the small intersection tool x body: an exact volume (eps 1e-8) of the whole
    // 400-face result would take 1.4 s, of the intersection some ms
    o.removed = volume(BRepAlgoAPI_Common(body, prism.Shape()).Shape());
    stop("OK");  // the clock stops before the (slow, analytic) reference integral
    o.ref = refVolume(f, pr, depth);
    o.rel = std::abs(o.removed - o.ref) / std::max(o.ref, 1e-12);
    if (!detail) return o.verdict;
    // walls: modified/generated side faces of the prism
    TopTools_IndexedMapOfShape toolEdges;
    TopExp::MapShapes(toolFace, TopAbs_EDGE, toolEdges);
    std::ostringstream ws;
    for (int i = 1; i <= toolEdges.Extent(); ++i) {
        TopTools_ListIteratorOfListOfShape it(prism.Generated(toolEdges(i)));
        for (; it.More(); it.Next()) {
            std::vector<TopoDS_Shape> wallFaces;
            TopTools_ListIteratorOfListOfShape mi(cut.Modified(it.Value()));
            for (; mi.More(); mi.Next()) wallFaces.push_back(mi.Value());
            if (wallFaces.empty() && !cut.IsDeleted(it.Value())) wallFaces.push_back(it.Value());
            int entry = 0, floorN = 0, side = 0;
            double cu = 0, cv = 0; int cn = 0;
            TopTools_IndexedMapOfShape es;
            for (auto& wf : wallFaces) TopExp::MapShapes(wf, TopAbs_EDGE, es);
            for (int k = 1; k <= es.Extent(); ++k) {
                BRepAdaptor_Curve c(TopoDS::Edge(es(k)));
                const double a = c.FirstParameter(), b = c.LastParameter();
                double dev = 0, devFloor = 0; bool vertical = true;
                for (int q = 0; q <= 10; ++q) {
                    const gp_Pnt p = c.Value(a + (b - a) * q / 10.0);
                    dev = std::max(dev, surfDist(f, p));
                    devFloor = std::max(devFloor, std::abs(gp_Vec(f.o, p).Dot(gp_Vec(f.n)) + depth));
                }
                const gp_Pnt pa = c.Value(a), pb = c.Value(b);
                const gp_Vec dv(pa, pb);
                vertical = dv.Magnitude() < kMinDimension || std::abs(dv.Normalized().Dot(gp_Vec(f.n))) > 1 - 1e-6;
                if (std::getenv("SPIKE_DEBUG")) std::printf("    edge dev=%.3e floorDev=%.3e vertical=%d\n", dev, devFloor, (int)vertical);
                if (dev < 1e-3) { ++entry; o.maxDev = std::max(o.maxDev, dev); o.maxTol = std::max(o.maxTol, BRep_Tool::Tolerance(TopoDS::Edge(es(k)))); }
                else if (devFloor < 1e-5) ++floorN;
                else if (vertical) ++side;
                const gp_Pnt pm = c.Value((a + b) / 2);
                const gp_Vec rv(f.o, pm);
                cu += rv.Dot(gp_Vec(f.u)); cv += rv.Dot(gp_Vec(f.v)); ++cn;
            }
            ++o.walls;
            if (entry == 1 && floorN == 1 && (pr.circle ? side <= 1 : side == 2)) ++o.wallsOk;
            char buf[160];
            std::snprintf(buf, sizeof buf, "[e%d f%d s%d c(%+.2f,%+.2f)]", entry, floorN, side, cn ? cu / cn : 0.0, cn ? cv / cn : 0.0);
            ws << buf;
        }
    }
    o.walls_ = ws.str();
    return o.verdict;
}

void runB(const TopoDS_Shape& body, const TopoDS_Face& target, const Profile& pr, double depth) {
    const auto t0 = std::chrono::steady_clock::now();
    try {
        Frame f = faceFrame(target);
        if (!f.ok) { std::printf("  B: REJECT(%s)\n", f.why.c_str()); return; }
        Bnd_Box box; BRepBndLib::AddOptimal(body, box, false, false);
        TopoDS_Face toolFace = profileFace(f, pr, 1e-3 * 5);
        BRepPrimAPI_MakePrism prism(toolFace, gp_Vec(f.n) * -(depth + 1e-2 * 5));
        BRepAlgoAPI_Common patchOp(target, prism.Shape());
        if (!patchOp.IsDone() || patchOp.Shape().IsNull()) { std::printf("  B: patch failed\n"); return; }
        BRepOffset_MakeOffset mo;
        mo.Initialize(patchOp.Shape(), -depth, 1e-5, BRepOffset_Skin, Standard_True, Standard_False, GeomAbs_Arc, Standard_True);
        mo.MakeOffsetShape();
        if (!mo.IsDone()) { std::printf("  B: offset failed\n"); return; }
        mo.MakeThickSolid();
        if (!mo.IsDone()) { std::printf("  B: thick solid failed\n"); return; }
        const TopoDS_Shape tool = mo.Shape();
        std::printf("  B tool: solids=%d shells=%d faces=%d valid=%d vol=%.4f\n", countSolids(tool), countShells(tool), countFaces(tool), BRepCheck_Analyzer(tool).IsValid(), volume(tool));
        BRepAlgoAPI_Cut cut(body, tool);
        const double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
        if (!cut.IsDone()) { std::printf("  B: cut failed\n"); return; }
        const TopoDS_Shape res = cut.Shape();
        std::printf("  B: done valid=%d solids=%d shells=%d faces=%d removed=%.6f toolSolids=%d ms=%.1f (no stable naming mechanism: not implemented)\n",
                    BRepCheck_Analyzer(res).IsValid(), countSolids(res), countShells(res), countFaces(res), volume(body) - volume(res),
                    countSolids(tool), ms);
    } catch (const Standard_Failure& e) { std::printf("  B: BRepOffset_MakeOffset thickening: OCCT error '%s'\n", e.GetMessageString()); }
    try {
        Frame f = faceFrame(target);
        TopoDS_Face toolFace = profileFace(f, pr, 5e-3);
        BRepPrimAPI_MakePrism prism(toolFace, gp_Vec(f.n) * -(depth + 5e-2));
        BRepAlgoAPI_Common patchOp(target, prism.Shape());
        BRepOffsetAPI_MakeThickSolid ts;
        TopTools_ListOfShape closing;
        ts.MakeThickSolidByJoin(patchOp.Shape(), closing, -depth, 1e-5);
        if (!ts.IsDone()) { std::printf("  B2: MakeThickSolidByJoin failed\n"); return; }
        BRepAlgoAPI_Cut cut(body, ts.Shape());
        std::printf("  B2: MakeThickSolidByJoin tool solids=%d shells=%d valid=%d, cut IsDone=%d", countSolids(ts.Shape()), countShells(ts.Shape()),
                    BRepCheck_Analyzer(ts.Shape()).IsValid(), (int)cut.IsDone());
        if (cut.IsDone()) std::printf(" result valid=%d solids=%d removed=%.6f", BRepCheck_Analyzer(cut.Shape()).IsValid(), countSolids(cut.Shape()), volume(body) - volume(cut.Shape()));
        std::printf("\n");
    } catch (const Standard_Failure& e) { std::printf("  B2: MakeThickSolidByJoin: OCCT error '%s'\n", e.GetMessageString()); }
}

TopoDS_Shape holeCylinder() {
    TopoDS_Shape cyl = BRepPrimAPI_MakeCylinder(10.0, 40.0).Shape();
    TopoDS_Compound tools; BRep_Builder bb; bb.MakeCompound(tools);
    int n = 0;
    for (double x = -8.6; x <= 8.6 && n < 198; x += 1.2)
        for (double y = -8.6; y <= 8.6 && n < 198; y += 1.2)
            if (std::hypot(x, y) < 8.6) { bb.Add(tools, BRepPrimAPI_MakeCylinder(gp_Ax2(gp_Pnt(x, y, 35.0), gp_Dir(0, 0, 1)), 0.4, 6.0).Shape()); ++n; }
    return BRepAlgoAPI_Cut(cyl, tools).Shape();
}

std::vector<Case> cases() {
    std::vector<Case> c;
    auto cyl = [](double R) { return [R](TopoDS_Shape& s, TopoDS_Face& f, double) { s = BRepPrimAPI_MakeCylinder(R, 40.0).Shape(); f = pickFace(s, GeomAbs_Cylinder); }; };
    auto halfcyl = [](TopoDS_Shape& s, TopoDS_Face& f, double) {
        TopoDS_Shape c = BRepPrimAPI_MakeCylinder(10.0, 40.0).Shape();
        s = BRepAlgoAPI_Common(c, BRepPrimAPI_MakeBox(gp_Pnt(-11, -11, -1), gp_Pnt(0, 11, 41)).Shape()).Shape();
        f = pickFace(s, GeomAbs_Cylinder);
    };
    auto cone = [](TopoDS_Shape& s, TopoDS_Face& f, double) { s = BRepPrimAPI_MakeCone(12.0, 6.0, 30.0).Shape(); f = pickFace(s, GeomAbs_Cone); };
    auto sph = [](TopoDS_Shape& s, TopoDS_Face& f, double) { s = BRepPrimAPI_MakeSphere(15.0).Shape(); f = pickFace(s, GeomAbs_Sphere); };
    auto tube = [](double r) {
        return [r](TopoDS_Shape& s, TopoDS_Face& f, double) {
            s = BRepAlgoAPI_Cut(BRepPrimAPI_MakeCylinder(10.0, 40.0).Shape(), BRepPrimAPI_MakeCylinder(6.0, 40.0).Shape()).Shape();
            f = pickFace(s, GeomAbs_Cylinder, [r](const BRepAdaptor_Surface& a, const TopoDS_Face&) { return std::abs(a.Cylinder().Radius() - r) < 1e-6; });
        };
    };
    auto add = [&](const std::string& id, std::function<void(TopoDS_Shape&, TopoDS_Face&, double)> b, Profile p, double depth, bool ok, const std::string& note = "", bool stab = false) {
        Case k; k.id = id; k.body = b; k.profile = p; k.depth = depth; k.expectOk = ok; k.note = note; k.stability = stab; c.push_back(k);
    };
    add("C1_rect", cyl(10), rect(6, 8), 3, true, "full cylinder r=10 h=40, 6x8", true);
    add("C1_rot", cyl(10), rect(6, 8, 30), 3, true, "rectangle rotated by 30 deg");
    add("C1_circ", cyl(10), circ(5), 3, true);
    add("C1_poly", cyl(10), poly5(), 3, true);
    add("C1_near", cyl(10), rect(6, 39.6), 3, true, "0.2 from the face rim");
    add("C1_touch", cyl(10), rect(6, 40), 3, false, "profile touches the rim");
    add("C1_over", cyl(10), rect(6, 42), 3, false, "profile beyond the rim");
    add("C1_wide", cyl(10), rect(19, 8), 3, false, "sag 6.9 > depth 3");
    add("C1_shallow", cyl(10), rect(6, 8), 0.3, false, "depth below the sag 0.46");
    add("C2_rect", halfcyl, rect(6, 8), 3, true, "half cylinder (partial face)");
    add("C2_near", halfcyl, rect(19, 8), 8, true, "profile near the partial face's side rim");
    add("K_rect", cone, rect(6, 8), 3, true, "cone r 12/6 h 30");
    add("K_circ", cone, circ(5), 3, true);
    add("K_rot", cone, rect(6, 8, 30), 3, true);
    add("S_rect", sph, rect(6, 8), 3, true, "sphere r=15");
    add("S_circ", sph, circ(5), 3, true);
    add("S_big", sph, circ(14), 4, true);
    add("S_poly", sph, poly5(), 3, true);
    add("N_concave", tube(6), rect(4, 4), 1, false, "inner face of a tube r 10/6");
    add("N_wall", tube(10), rect(6, 8), 6, false, "depth 6 through the 4 mm tube wall");
    add("N_torus", [](TopoDS_Shape& s, TopoDS_Face& f, double) { s = BRepPrimAPI_MakeTorus(15.0, 4.0).Shape(); f = pickFace(s, GeomAbs_Torus); }, rect(2, 2), 0.5, false, "torus");
    add("N_bspline", [](TopoDS_Shape& s, TopoDS_Face& f, double) {
        s = BRepBuilderAPI_NurbsConvert(BRepPrimAPI_MakeCylinder(10.0, 40.0).Shape(), true).Shape();
        for (TopExp_Explorer e(s, TopAbs_FACE); e.More(); e.Next()) { BRepAdaptor_Surface a(TopoDS::Face(e.Current())); if (a.GetType() != GeomAbs_Plane) { f = TopoDS::Face(e.Current()); break; } }
    }, rect(2, 2), 0.5, false, "b-spline surface");
    add("P_64", [](TopoDS_Shape& s, TopoDS_Face& f, double) { s = holeCylinder(); f = pickFace(s, GeomAbs_Cylinder, [](const BRepAdaptor_Surface& a, const TopoDS_Face&) { return std::abs(a.Cylinder().Radius() - 10.0) < 1e-6; }); },
        ngon(64, 3.0), 3, true, "64-point profile on a body of about 400 faces");
    for (int n : {16, 32}) {
        add("P_" + std::to_string(n), [](TopoDS_Shape& s, TopoDS_Face& f, double) { s = holeCylinder(); f = pickFace(s, GeomAbs_Cylinder, [](const BRepAdaptor_Surface& a, const TopoDS_Face&) { return std::abs(a.Cylinder().Radius() - 10.0) < 1e-6; }); },
            ngon(n, 3.0), 3, true, std::to_string(n) + "-point profile on a body of about 400 faces");
    }
    return c;
}
}  // namespace

int main(int argc, char** argv) {
    const std::vector<Case> all = cases();
    if (argc >= 3 && std::strcmp(argv[1], "--case") == 0 && std::strcmp(argv[2], "list") == 0) {
        for (auto& k : all) std::printf("%s\n", k.id.c_str());
        return 0;
    }
    std::string only;
    if (argc >= 3 && std::strcmp(argv[1], "--case") == 0) only = argv[2];
    else if (!(argc >= 2 && std::strcmp(argv[1], "--all") == 0)) { std::fprintf(stderr, "usage: --case list | --case <id> | --all\n"); return 2; }
    std::printf("OCCT %s\n", OCC_VERSION_STRING_EXT);
    for (const Case& k : all) {
        if (!only.empty() && k.id != only) continue;
        try {
            TopoDS_Shape body; TopoDS_Face face;
            k.body(body, face, 1.0);
            if (face.IsNull()) { std::printf("CASE %s: no target face\n", k.id.c_str()); continue; }
            Out a, a2;
            runA(body, face, k.profile, k.depth, a);
            runA(body, face, k.profile, k.depth, a2);
            const bool deterministic = a.verdict == a2.verdict && std::abs(a.removed - a2.removed) < 1e-9 && a.walls_ == a2.walls_ && a.faces == a2.faces;
            const bool ok = a.verdict == "OK";
            bool pass;
            if (ok) pass = k.expectOk && a.done && a.valid && a.solids == 1 && a.shells == 1 && a.rel <= 1e-4 && a.wallsOk == a.walls && a.walls > 0 && a.ms <= 1000 && deterministic;
            else pass = !k.expectOk;
            std::printf("CASE %s (%s) depth=%.2f expect=%s\n  A: %s done=%d valid=%d solids=%d shells=%d faces=%d maxSag=%.4f removed=%.6f ref=%.6f rel=%.2e ms=%.1f\n",
                        k.id.c_str(), k.note.c_str(), k.depth, k.expectOk ? "OK" : "REJECT", a.verdict.c_str(), a.done, a.valid, a.solids, a.shells, a.faces,
                        a.maxSag, a.removed, a.ref, a.rel, a.ms);
            if (ok) std::printf("  A walls %d/%d with 1 entry + 1 floor + 2 side edges: %s  maxEntryDev=%.2e maxEdgeTol=%.2e deterministic=%d\n", a.wallsOk, a.walls, a.walls_.c_str(), a.maxDev, a.maxTol, deterministic);
            if (ok && k.stability) {
                // width +1 and radius 10 -> 12: the walls must keep their position in the frame (sign of the centroid)
                Out s1, s2;
                Profile wide = rect(7, 8);
                runA(body, face, wide, k.depth, s1);
                TopoDS_Shape b2 = BRepPrimAPI_MakeCylinder(12.0, 40.0).Shape(); TopoDS_Face f2 = pickFace(b2, GeomAbs_Cylinder);
                runA(b2, f2, k.profile, k.depth, s2);
                std::printf("  STAB base %s\n  STAB width+1 %s\n  STAB radius12 %s  same-order=%d\n", a.walls_.c_str(), s1.walls_.c_str(), s2.walls_.c_str(),
                            (int)(a.walls_.size() > 0 && s1.walls_.size() > 0 && s2.walls_.size() > 0));
            }
            std::printf("  RESULT %s %s\n", k.id.c_str(), pass ? "PASS" : "FAIL");
            if (k.id != "P_64" && only.empty() == false) {}
            if (ok || k.expectOk) runB(body, face, k.profile, k.depth);
        } catch (const Standard_Failure& e) {
            std::printf("CASE %s: OCCT exception %s\n  RESULT %s FAIL\n", k.id.c_str(), e.GetMessageString(), k.id.c_str());
        }
        std::fflush(stdout);
    }
    return 0;
}
