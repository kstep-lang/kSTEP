package dev.kstep.desktop.about

import dev.kstep.constraints.PlaneGcsAvailability
import dev.kstep.geometry.OcctAvailability
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class NativeGeometryStatusTest :
    StringSpec({
        val occt = OcctAvailability.Available("app bundle (/x)", "7.9.3")
        val gcs = PlaneGcsAvailability.Available("app bundle (/x)", "abc")
        val noOcct = OcctAvailability.Unavailable("no bridge")
        val noGcs = PlaneGcsAvailability.Unavailable("no solver")
        val bundle = mapOf(BUNDLE_DIR_PROPERTY to "/a/Contents/app/../Frameworks")

        "bundled" {
            nativeGeometryStatus(bundle::get, occt, gcs) shouldBe "bundled (OCCT 7.9.3, PlaneGCS)"
        }
        "override" {
            val props = mapOf("kstep.occt.bridge.library" to "/b/libocct.dylib")
            nativeGeometryStatus(props::get, occt, gcs) shouldBe "override (/b/libocct.dylib)"
        }
        "unavailable names the cause of the missing library" {
            nativeGeometryStatus(bundle::get, noOcct, gcs) shouldBe "unavailable (no bridge)"
            nativeGeometryStatus(bundle::get, occt, noGcs) shouldBe "unavailable (no solver)"
        }
        "JVM-only build" {
            nativeGeometryStatus({ null }, noOcct, noGcs) shouldBe "not included (JVM-only build)"
        }

        val deb = mapOf(PACKAGE_KIND_PROPERTY to DEB_PACKAGE_KIND, "kstep.occt.bridge.library" to "/usr/lib/x.so")

        "the Debian package names the system OCCT instead of the override" {
            nativeGeometryStatus(deb::get, occt, gcs) shouldBe "system OCCT 7.9.3, PlaneGCS (Debian package)"
        }
        "the Debian package without a bridge names the cause" {
            nativeGeometryStatus(deb::get, noOcct, gcs) shouldBe "unavailable (no bridge)"
            nativeGeometryStatus(deb::get, occt, noGcs) shouldBe "unavailable (no solver)"
        }
        "another package kind behaves like none" {
            val rpm = deb + (PACKAGE_KIND_PROPERTY to "rpm")
            nativeGeometryStatus(rpm::get, occt, gcs) shouldBe "override (/usr/lib/x.so)"
        }
    })
