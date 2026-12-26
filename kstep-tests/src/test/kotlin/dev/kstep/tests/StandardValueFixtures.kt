package dev.kstep.tests

/** An invented package with two keys and columns in `mm` and `deg`. No value comes from a real standard. */
internal const val VALUES_FILE = "rules/values.kstep-rules.json"

internal const val VALUES_USE = """use("demo-values", "2026-03", "rules/values.kstep-rules.json")"""

internal const val VALUES_TITLE = "VALUESTITLEMARKER"
internal const val VALUES_COVERAGE = "VALUESCOVERAGEMARKER"

internal fun valuesRulePackage(): String {
    val holes =
        listOf(
            """{"size":"A1","fit":"loose","diameter":12.5,"angle":90}""",
            """{"size":"A1","fit":"tight","diameter":11.25,"angle":60}""",
            """{"size":"B2","fit":"loose","diameter":7777.5,"angle":45}""",
        ).joinToString(",")
    val many = (1..300).joinToString(",") { """{"n":"r$it","length":$it}""" }
    return """{"schema":"rule-package/0","id":"demo-values","edition":"2026-03","title":"$VALUES_TITLE",""" +
        """"coverage":"$VALUES_COVERAGE","validFrom":"2026-03-01","validUntil":"2027-02-28",""" +
        """"jurisdictions":["DE"],"sectors":["machinery"],"tables":[""" +
        """{"id":"demo-holes","keys":["size","fit"],""" +
        """"columns":[{"id":"diameter","unit":"mm"},{"id":"angle","unit":"deg"}],"rows":[$holes]},""" +
        """{"id":"demo-many","keys":["n"],"columns":[{"id":"length","unit":"mm"}],"rows":[$many]}]}""" + "\n"
}

/** `standard(...)` for one cell of the table `demo-holes`, as script source. */
internal fun standardCall(
    size: String = "A1",
    fit: String = "loose",
    column: String = "diameter",
    unit: String = "mm",
): String =
    """standard("demo-values", "demo-holes", "size" to "$size", "fit" to "$fit", """ +
        """column = "$column", unit = "$unit")"""
