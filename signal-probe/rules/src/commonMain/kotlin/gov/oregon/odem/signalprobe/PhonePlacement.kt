package gov.oregon.odem.signalprobe

/**
 * Where the phone sat during a Drive (CONTEXT.md: Phone Placement), chosen by the driver at Start and
 * kept in meta.json as [label]. The phone and the Drive Test Viewer both read it from here.
 */
enum class PhonePlacement(val label: String) {
    DASH_MOUNT("Dash mount"),
    SEAT_CONSOLE("Seat/console"),
    POCKET_BAG("Pocket/bag"),
    EXTERNAL_ANTENNA("External antenna");

    companion object {
        /** The placement named in meta.json, or null when the Drive did not record one. */
        fun of(label: String?): PhonePlacement? = entries.firstOrNull { it.label.equals(label?.trim(), ignoreCase = true) }
    }
}
