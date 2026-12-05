// Spike for ADR-0108 (sweep and loft): measures build, BRepCheck, BRepAlgoAPI_Check (self-interference),
// meshing (same deflection derivation as nativeShapeTriangles) and peak RSS per case. Every case runs in
// a fork()ed child with alarm(15). Run via scripts/interop/measure-sweep-loft.sh; not part of the build.
#include <sys/resource.h>
#include <sys/wait.h>
#include <unistd.h>

#include <chrono>
#include <cmath>
#include <cstdio>
#include <functional>
#include <string>
#include <vector>

#include <BRepAlgoAPI_Check.hxx>
#include <BRepBndLib.hxx>
#include <BRepBuilderAPI_MakeEdge.hxx>
#include <BRepBuilderAPI_MakeFace.hxx>
#include <BRepBuilderAPI_MakeWire.hxx>
#include <BRepCheck_Analyzer.hxx>
#include <BRepGProp.hxx>
#include <BRepMesh_IncrementalMesh.hxx>
#include <BRepOffsetAPI_MakePipe.hxx>
#include <BRepOffsetAPI_ThruSections.hxx>
#include <BRep_Tool.hxx>
#include <Bnd_Box.hxx>
#include <GC_MakeArcOfCircle.hxx>
#include <GProp_GProps.hxx>
#include <Poly_Triangulation.hxx>
#include <Standard_Failure.hxx>
#include <TopExp_Explorer.hxx>
#include <TopoDS.hxx>
#include <gp_Circ.hxx>

namespace {

double nowMs() {
    return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now().time_since_epoch()).count();
}

TopoDS_Wire circle(double cx, double r, double z) {
    return BRepBuilderAPI_MakeWire(BRepBuilderAPI_MakeEdge(gp_Circ(gp_Ax2(gp_Pnt(cx, 0, z), gp::DZ()), r)).Edge()).Wire();
}

TopoDS_Wire polygon(int n, double r, double z, double rot) {
    BRepBuilderAPI_MakeWire w;
    for (int i = 0; i < n; ++i) {
        const double a = rot + 2 * M_PI * i / n, b = rot + 2 * M_PI * (i + 1) / n;
        w.Add(BRepBuilderAPI_MakeEdge(gp_Pnt(r * cos(a), r * sin(a), z), gp_Pnt(r * cos(b), r * sin(b), z)).Edge());
    }
    return w.Wire();
}

TopoDS_Face face(const TopoDS_Wire& w) { return BRepBuilderAPI_MakeFace(w, Standard_True).Face(); }

struct Spine {
    BRepBuilderAPI_MakeWire wire;
    gp_Pnt at{0, 0, 0};
    void line(const gp_Pnt& end) {
        wire.Add(BRepBuilderAPI_MakeEdge(at, end).Edge());
        at = end;
    }
    void arc(const gp_Pnt& mid, const gp_Pnt& end) {
        wire.Add(BRepBuilderAPI_MakeEdge(GC_MakeArcOfCircle(at, mid, end).Value()).Edge());
        at = end;
    }
    // quarter turn in XZ from +Z towards +X with radius R
    void quarter(double R) {
        const gp_Pnt s = at;
        const double c = std::sqrt(0.5);
        arc(gp_Pnt(s.X() + R * (1 - c), 0, s.Z() + R * c), gp_Pnt(s.X() + R, 0, s.Z() + R));
    }
};

TopoDS_Shape pipe(Spine& s, const TopoDS_Face& f) {
    BRepOffsetAPI_MakePipe m(s.wire.Wire(), f);
    m.Build();
    return m.Shape();
}

TopoDS_Shape lineSweep(double r, double len) {
    Spine s;
    s.line(gp_Pnt(0, 0, len));
    return pipe(s, face(circle(0, r, 0)));
}

// S-curve of `n` semicircle-free quarter pairs: alternating arcs that stay G1 and drift along Z.
TopoDS_Shape sCurve(int n, double R, const TopoDS_Face& f) {
    Spine s;
    const double th = M_PI / 6;
    double x = 0, z = 0;
    for (int i = 0; i < n; ++i) {
        const bool first = i % 2 == 0;
        const double sx = first ? 1.0 : -1.0;
        // first: tangent +Z turning towards +X by th; second: turning back to +Z.
        double mx, mz, ex, ez;
        if (first) {
            mx = x + R * (1 - cos(th / 2)); mz = z + R * sin(th / 2);
            ex = x + R * (1 - cos(th)); ez = z + R * sin(th);
        } else {
            mx = x + R * (cos(th / 2) - cos(th)); mz = z + R * (sin(th) - sin(th / 2));
            ex = x + R * (1 - cos(th)); ez = z + R * sin(th);
        }
        (void) sx;
        s.arc(gp_Pnt(mx, 0, mz), gp_Pnt(ex, 0, ez));
        x = ex;
        z = ez;
    }
    return pipe(s, f);
}

TopoDS_Shape loft(const std::vector<TopoDS_Wire>& ws, bool ruled) {
    BRepOffsetAPI_ThruSections t(Standard_True, ruled, 1e-6);
    for (const auto& w : ws) t.AddWire(w);
    t.CheckCompatibility(Standard_True);
    t.Build();
    return t.Shape();
}

void measure(const std::function<TopoDS_Shape()>& build) {
    double t0 = nowMs();
    TopoDS_Shape s = build();
    double t1 = nowMs();
    BRepCheck_Analyzer an(s);
    const bool valid = an.IsValid();
    GProp_GProps p;
    BRepGProp::VolumeProperties(s, p);
    double t2 = nowMs();
    BRepAlgoAPI_Check chk(s, Standard_True, Standard_True);
    const bool selfOk = chk.IsValid();
    double t3 = nowMs();
    Bnd_Box b;
    BRepBndLib::Add(s, b);
    double x0, y0, z0, x1, y1, z1;
    b.Get(x0, y0, z0, x1, y1, z1);
    double d = std::sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0) + (z1 - z0) * (z1 - z0)) * 0.005;
    d = std::max(1e-5, std::min(1e3, d));
    BRepMesh_IncrementalMesh mesh(s, d, Standard_False, 0.5, Standard_False);
    long long tris = 0;
    int faces = 0;
    for (TopExp_Explorer ex(s, TopAbs_FACE); ex.More(); ex.Next(), ++faces) {
        TopLoc_Location loc;
        auto tr = BRep_Tool::Triangulation(TopoDS::Face(ex.Current()), loc);
        if (!tr.IsNull()) tris += tr->NbTriangles();
    }
    double t4 = nowMs();
    printf("faces=%d valid=%d selfOk=%d volume=%.6g build=%.0fms check=%.0fms bop=%.0fms mesh=%.0fms triangles=%lld",
           faces, valid, selfOk, p.Mass(), t1 - t0, t2 - t1, t3 - t2, t4 - t3, tris);
}

void run(const std::string& name, const std::function<TopoDS_Shape()>& build) {
    fflush(stdout);
    const pid_t pid = fork();
    if (pid == 0) {
        alarm(15);
        printf("%-34s ", name.c_str());
        fflush(stdout);
        try {
            measure(build);
        } catch (const Standard_Failure& e) {
            printf("Standard_Failure: %s", e.GetMessageString());
        }
        rusage u{};
        getrusage(RUSAGE_SELF, &u);
        printf(" rss=%ldMB\n", static_cast<long>(u.ru_maxrss / (1024 * 1024)));
        fflush(stdout);
        _exit(0);
    }
    int status = 0;
    waitpid(pid, &status, 0);
    if (WIFSIGNALED(status)) printf(" KILLED by signal %d\n", WTERMSIG(status));
}

}  // namespace

int main() {
    for (double len : {1e3, 1e4, 1e5}) run("sweep line r=1 len=" + std::to_string((long) len), [len] { return lineSweep(1, len); });
    run("sweep line r=1e-3 len=1", [] { return lineSweep(1e-3, 1); });
    run("sweep line r=1e-3 len=10", [] { return lineSweep(1e-3, 10); });
    run("sweep r=1e-6 arc R=1e3", [] { Spine s; s.quarter(1e3); return pipe(s, face(circle(0, 1e-6, 0))); });
    run("sweep r=1 arc R=636 (len~1000r)", [] { Spine s; s.quarter(636); return pipe(s, face(circle(0, 1, 0))); });
    for (double k : {0.9, 1.0, 1.01, 1.05}) {
        run("sweep bend R=" + std::to_string(k) + "*reach", [k] { Spine s; s.quarter(2 * k); return pipe(s, face(circle(0, 2, 0))); });
    }
    run("sweep U-turn overlapping legs", [] {
        Spine s;  // 180 degree turn of radius 1.5 with a profile of radius 2
        s.line(gp_Pnt(0, 0, 10));
        s.arc(gp_Pnt(1.5, 0, 11.5), gp_Pnt(3, 0, 10));
        s.line(gp_Pnt(3, 0, 0));
        return pipe(s, face(circle(0, 2, 0)));
    });
    run("sweep U-turn R=2.2 reach=2", [] {
        Spine s;
        s.line(gp_Pnt(0, 0, 10));
        s.arc(gp_Pnt(2.2, 0, 12.2), gp_Pnt(4.4, 0, 10));
        s.line(gp_Pnt(4.4, 0, 0));
        return pipe(s, face(circle(0, 2, 0)));
    });
    run("sweep S-curve 64 arcs circle", [] { return sCurve(64, 20, face(circle(0, 1, 0))); });
    for (int n : {16, 64, 128, 256, 512}) {
        for (int m : {2, 8, 16, 64}) {
            if (n * m > 8192) continue;
            run("sweep " + std::to_string(n) + "-gon x " + std::to_string(m) + " arcs",
                [n, m] { return sCurve(m, 20, face(polygon(n, 1, 0, 0))); });
        }
    }
    run("sweep R=1e6 r=1e4", [] { Spine s; s.quarter(1e6); return pipe(s, face(circle(0, 1e4, 0))); });

    for (bool ruled : {false, true}) {
        const std::string t = ruled ? " ruled" : " smooth";
        run("loft wave 16 r=1/100 h=15" + t, [ruled] { std::vector<TopoDS_Wire> w; for (int i = 0; i < 16; ++i) w.push_back(circle(0, i % 2 ? 100 : 1, i)); return loft(w, ruled); });
        run("loft wave 16 r=1/100 h=1500" + t, [ruled] { std::vector<TopoDS_Wire> w; for (int i = 0; i < 16; ++i) w.push_back(circle(0, i % 2 ? 100 : 1, 100 * i)); return loft(w, ruled); });
        run("loft twist 16 squares 45deg" + t, [ruled] { std::vector<TopoDS_Wire> w; for (int i = 0; i < 16; ++i) w.push_back(polygon(4, 10, i, i * M_PI / 4)); return loft(w, ruled); });
        run("loft r=1 h=1000 2 sections" + t, [ruled] { return loft({circle(0, 1, 0), circle(0, 1, 1000)}, ruled); });
        run("loft r=1 h=1e5 2 sections" + t, [ruled] { return loft({circle(0, 1, 0), circle(0, 1, 1e5)}, ruled); });
        run("loft r=1 h=1e5 16 sections" + t, [ruled] { std::vector<TopoDS_Wire> w; for (int i = 0; i < 16; ++i) w.push_back(circle(0, 1, i * 1e5 / 15)); return loft(w, ruled); });
        run("loft circle->64gon" + t, [ruled] { return loft({circle(0, 10, 0), polygon(64, 10, 20, 0)}, ruled); });
        run("loft r=1e-6->1" + t, [ruled] { return loft({circle(0, 1e-6, 0), circle(0, 1, 10)}, ruled); });
        run("loft r=1e-3->1" + t, [ruled] { return loft({circle(0, 1e-3, 0), circle(0, 1, 10)}, ruled); });
        run("loft r=1->1000 h=1000" + t, [ruled] { return loft({circle(0, 1, 0), circle(0, 1000, 1000)}, ruled); });
        run("loft 16x 16-gon" + t, [ruled] { std::vector<TopoDS_Wire> w; for (int i = 0; i < 16; ++i) w.push_back(polygon(16, 10 + i % 2, i, 0)); return loft(w, ruled); });
        run("loft 2x 128-gon" + t, [ruled] { return loft({polygon(128, 10, 0, 0), polygon(128, 5, 10, 0)}, ruled); });
        run("loft 3->253 gon mismatch" + t, [ruled] { return loft({polygon(3, 10, 0, 0), polygon(253, 10, 10, 0)}, ruled); });
        run("loft 16 x mismatched gons" + t, [ruled] { std::vector<TopoDS_Wire> w; const int n[16] = {3,5,7,11,13,17,19,23,3,5,7,11,13,17,19,23}; for (int i = 0; i < 16; ++i) w.push_back(polygon(n[i], 10, i, 0.01 * i)); return loft(w, ruled); });
    }
    return 0;
}
