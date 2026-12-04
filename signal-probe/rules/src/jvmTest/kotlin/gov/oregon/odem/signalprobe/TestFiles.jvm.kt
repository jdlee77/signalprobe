package gov.oregon.odem.signalprobe

import java.io.File

actual object TestFiles {
    actual val platform = "jvm"
    actual fun env(name: String): String? = System.getenv(name)
    actual fun read(path: String): String? = File(path).takeIf { it.exists() }?.readText()
    actual fun write(path: String, text: String) { File(path).apply { parentFile?.mkdirs() }.writeText(text) }
}
