package dev.kstep.rules.pack

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith

/** Marks a value that must never show up in a message. All numbers and names here are invented. */
internal const val SECRET = "SECRETCELL"

internal const val COLUMN = """{"id":"diameter","unit":"mm"}"""
internal const val ROW = """{"size":"SECRETCELL","fit":"loose","diameter":12.5}"""

internal fun table(
    id: String = "demo-holes",
    title: String = "\"Invented holes\"",
    keys: String = """["size","fit"]""",
    columns: String = "[$COLUMN]",
    rows: String = "[$ROW]",
): String = """{"id":"$id","title":$title,"keys":$keys,"columns":$columns,"rows":$rows}"""

internal fun header(): LinkedHashMap<String, String> =
    linkedMapOf(
        "schema" to "\"rule-package/0\"",
        "id" to "\"demo-works\"",
        "edition" to "\"2026-03\"",
        "title" to "\"Invented demo package\"",
        "coverage" to "\"Only the invented hole table; nothing else.\"",
        "validFrom" to "\"2026-03-01\"",
        "validUntil" to "\"2027-02-28\"",
        "jurisdictions" to """["DE","AT"]""",
        "sectors" to """["machinery"]""",
        "tables" to "[${table()}]",
    )

/** A document with the given raw JSON values replaced or added; a null value removes the field. */
internal fun document(vararg changes: Pair<String, String?>): String {
    val fields = header()
    for ((key, value) in changes) if (value == null) fields.remove(key) else fields[key] = value
    return fields.entries.joinToString(",", "{", "}") { "\"${it.key}\":${it.value}" }
}

internal fun decode(text: String): RulePackage = RulePackageFormat.decode(text.toByteArray())

/** A rejection with its kind, a stable code, no cause and a short ASCII message without field contents. */
internal fun checkRejection(
    error: RulePackageException,
    kind: RulePackageErrorKind,
    document: String = "rule package",
): RulePackageException {
    error.kind shouldBe kind
    error.code shouldBe kind.code
    error.cause.shouldBeNull()
    error.message!!.length shouldBeLessThan 400
    error.path.length shouldBeLessThan 201
    error.message!!.all { it.code in 0x20..0x7E } shouldBe true
    error.message!! shouldStartWith "${kind.code} $document ${kind.name} at '"
    error.message!! shouldNotContain SECRET
    return error
}

internal fun rejected(
    kind: RulePackageErrorKind,
    text: () -> String,
): RulePackageException = checkRejection(shouldThrow<RulePackageException> { decode(text()) }, kind)

internal fun resourceBytes(path: String): ByteArray =
    checkNotNull(PackageFixtures::class.java.getResourceAsStream(path)) { "missing resource $path" }
        .use { it.readBytes() }

internal object PackageFixtures
