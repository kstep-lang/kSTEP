// export-sketch-vector-nosketch.kstep.kts -- a DXF target without any sketchShape (ADR-0136): sketch_required.
val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
val part = product("NOSKETCH") { name = "None"; frameOfReference = setOf(prodCtx) }.getOrThrow()
val pdf = productDefinitionFormation("NOSKETCH-F") { ofProduct = part }.getOrThrow()
val definition = productDefinition("NOSKETCH-D") { formation = pdf; frameOfReference = defCtx }.getOrThrow()
stepFile(fileName = "nosketch.step") {
    export { dxf("ns.dxf") }
    root(definition)
}
