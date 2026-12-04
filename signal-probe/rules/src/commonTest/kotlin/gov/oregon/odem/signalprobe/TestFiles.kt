package gov.oregon.odem.signalprobe

/** File access for tests, which the JVM and Node.js each provide. */
expect object TestFiles {
    val platform: String
    fun env(name: String): String?
    fun read(path: String): String?
    fun write(path: String, text: String)
}
