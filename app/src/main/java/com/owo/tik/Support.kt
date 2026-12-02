package com.owo.tik

// "Support OWO": tips by MTN Mobile Money (shared by every OWO app; template ~/Projects/owo-kit/Support.kt.template).

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast

object Support {
    const val NUMBER = "0780 449828"
    const val NETWORK = "MTN Mobile Money"
    private const val USSD = "*165#"          // MTN MoMo menu
    const val NOTE = "OWO apps are free, with no ads, made by one person in Uganda. " +
        "If one of them made your day easier, a small tip helps keep them coming."

    fun copy(c: Context) {
        c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("OWO MoMo", NUMBER.replace(" ", "")))
        Toast.makeText(c, "Number copied: $NUMBER", Toast.LENGTH_SHORT).show()
    }

    /** opens the dialer with the MTN MoMo menu ready: Send money → this number → amount → PIN */
    fun dial(c: Context) {
        copy(c)
        try { c.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(USSD)))) }
        catch (e: Exception) { Toast.makeText(c, "Dial $USSD to send with MTN MoMo", Toast.LENGTH_LONG).show() }
    }
}
