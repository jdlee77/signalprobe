package gov.oregon.odem.signalprobe

// Browsers only compress asynchronously, so the viewer's files are stored uncompressed.
internal actual fun deflateRaw(data: ByteArray, level: Int): ByteArray? = null
