package gov.oregon.odem.signalprobe

external val process: dynamic
external fun require(module: String): dynamic

private val nodeFs: dynamic = require("fs")

actual object TestFiles {
    actual val platform = "js"
    actual fun env(name: String): String? = process.env[name] as? String
    actual fun read(path: String): String? = if (nodeFs.existsSync(path) as Boolean) nodeFs.readFileSync(path, "utf8") as String else null
    actual fun write(path: String, text: String) {
        nodeFs.mkdirSync(path.substringBeforeLast('/'), kotlin.js.json("recursive" to true))
        nodeFs.writeFileSync(path, text, "utf8")
    }
}
