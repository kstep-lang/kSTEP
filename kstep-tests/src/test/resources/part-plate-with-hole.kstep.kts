// part-plate-with-hole.kstep.kts -- the plate of export-plate-with-hole.kstep.kts written with a part block
// (ADR-0191): product, formation "PLATE-001-F", definition "PLATE-001-D" and the shared contexts are generated.
// Expected: volume 16000 - 160*pi = 15497.346, 7 faces.
stepFile(fileName = "plate-with-hole.step") {
    part("PLATE-001", "Plate with hole") {
        val blank = feature("blank") { OcctKernel.makeBox(40.0, 40.0, 10.0) }
        result(feature("bore") { OcctKernel.hole(blank, diameter = 8.0, depth = 10.0, x = 20.0, y = 20.0, z = 10.0) })
    }
}
