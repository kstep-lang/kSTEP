package dev.kstep.desktop.run

/** A sound `configurationData` block for the tests, every part of it replaceable (ADR-0240). */
internal object ConfigurationBlocks {
    const val REF = """{"ref":0,"productId":"P1","name":"bracket","revision":"B"}"""
    const val PERSON =
        """{"personId":"al","lastName":"Lovelace","firstName":"Ada","organization":"ACME","role":"quality"}"""
    const val ITEM =
        """{"ref":0,"productId":"P1","name":"bracket","revision":"B","description":"wider","status":"approved",""" +
            """"approver":$PERSON,"approvalDate":"2026-03-01","earlier":[{"id":"A"}],"earlierTotal":1}"""
    const val USAGE =
        """{"usageId":"U1","assembly":{"ref":1,"name":"gearbox"},"child":$REF,"id":"E1",""" +
            """"range":{"kind":"serial","from":"100","to":"200"}}"""
    const val VARIANT =
        """{"id":"CI-1","name":"n","concept":{"id":"PC","name":"c","marketSegment":"m"},""" +
            """"designs":[$REF],"designsTotal":1}"""
    const val REQUEST =
        """{"id":"CR-7","description":"d","requester":{"personId":"gh","organization":"ACME"},""" +
            """"revisions":[$REF],"revisionsTotal":1}"""
    const val ORDER = """{"id":"CO-2","requests":["CR-7"],"requestsTotal":1}"""

    private fun sections(totals: List<Int>): String =
        listOf("items", "usages", "configurations", "requests", "orders", "productIds")
            .mapIndexed { i, name -> """"$name":{"total":${totals[i]},"returned":1}""" }
            .joinToString(",", "{", "}")

    fun block(
        version: String = "1",
        status: String = "\"ok\"",
        items: String = "[$ITEM]",
        usages: String = "[$USAGE]",
        configurations: String = "[$VARIANT]",
        requests: String = "[$REQUEST]",
        orders: String = "[$ORDER]",
        productIds: String = """["P1"]""",
        totals: List<Int> = List(6) { 1 },
        sections: String = sections(totals),
        truncated: String = "false",
        extra: String = "",
    ): String =
        """{"version":$version,"status":$status,"items":$items,"usages":$usages,""" +
            """"configurations":$configurations,"requests":$requests,"orders":$orders,""" +
            """"productIds":$productIds,"sections":$sections,"truncated":$truncated$extra}"""

    fun line(block: String): String = """{"status":"success","configurationData":$block}"""
}
