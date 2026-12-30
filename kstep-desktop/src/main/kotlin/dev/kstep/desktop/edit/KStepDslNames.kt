package dev.kstep.desktop.edit

/**
 * Names of the kSTEP script DSL that the editor highlights (ADR-0052, ADR-0089). The lists are checked-in data: the
 * desktop must not load the script module (ADR-0062), so a test checks [scriptNames] for completeness against the
 * `kstep-script` sources and [libraryNames] for existence.
 */
object KStepDslNames {
    /** Top-level functions of kstep-script plus the members of `KStepModelBuilder`, `PartScope`, `ExportBlockBuilder`, `StandardsScope`, `MechanismBuilder`. */
    val scriptNames: Set<String> =
        setOf(
            "stepFile",
            "inputFile",
            "readInput",
            "part",
            "feature",
            "param",
            "material",
            "purchased",
            "revision",
            "earlierRevision",
            "result",
            "roots",
            "root",
            "shape",
            "expectShape",
            "requirement",
            "fit",
            "deviations",
            "waive",
            "attest",
            "standards",
            "standard",
            "use",
            "place",
            "style",
            "styleFaces",
            "styleEdges",
            "styleInstance",
            "effectivity",
            "datedEffectivity",
            "serialEffectivity",
            "lotEffectivity",
            "productConcept",
            "configurationItem",
            "changeRequest",
            "changeOrder",
            "pmi",
            "sketchShape",
            "export",
            "drawing",
            "partsList",
            "mechanism",
            "ground",
            "link",
            "prismatic",
            "revolute",
            "screw",
            "drive",
            "contact",
            "step",
            "glb",
            "stl",
            "threeMf",
            "dxf",
            "svg",
        )

    /** Curated entry points of the shape and geometry libraries. */
    val libraryNames: Set<String> = setOf("vec", "OcctKernel")

    val names: Set<String> = scriptNames + libraryNames
}
