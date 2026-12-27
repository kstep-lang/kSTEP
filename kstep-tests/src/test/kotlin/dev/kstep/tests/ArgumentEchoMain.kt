package dev.kstep.tests

/**
 * Child process of [ChildProcessArgumentEncodingTest]: prints `sun.jnu.encoding` and the code points of every argument,
 * ASCII only, so that the output encoding of the child cannot distort what arrived.
 */
object ArgumentEchoMain {
    @JvmStatic
    fun main(args: Array<String>) {
        println("encoding=${System.getProperty("sun.jnu.encoding")}")
        args.forEach { arg ->
            println("arg=" + arg.codePoints().toArray().joinToString(" ") { "U+%04X".format(it) })
        }
    }
}
