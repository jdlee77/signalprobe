package gov.oregon.odem.signalprobe

import android.content.SharedPreferences

/**
 * The carrier the user named for a SIM at Start (CONTEXT.md: Chosen Carrier). Remembered per SIM card
 * (by its subscription id), so the next drive with the same SIM offers it again. Recording puts it into
 * every reading as "carrierChosen", next to the name the phone gave, so the maps use it and the
 * phone's own name is still kept.
 */
object CarrierChoice {
    /** The first pick-list entry: use the phone's own name. */
    const val AS_PHONE = ""
    const val OTHER = "Other…"

    fun key(subId: Int) = "carrierChosen-$subId"

    /** The saved choice for this SIM, or null to use the phone's name. */
    fun load(prefs: SharedPreferences, subId: Int): String? =
        prefs.getString(key(subId), null)?.trim()?.takeIf { it.isNotEmpty() }

    fun save(edit: SharedPreferences.Editor, subId: Int, name: String?) {
        val n = name?.trim().orEmpty()
        if (n.isEmpty()) edit.remove(key(subId)) else edit.putString(key(subId), n.take(40))
    }
}
