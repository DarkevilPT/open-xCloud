package com.openxcloud.ui

import android.content.Context

/**
 * What the service has actually said about each title: a session that started means the account
 * can play it, and a `NoEntitlement` refusal means it cannot. The catalogue's own flags are not
 * enough on their own, so this record wins whenever it has an answer.
 */
class EntitlementStore(context: Context) {

    private val prefs = context.getSharedPreferences("openxcloud_entitlements", Context.MODE_PRIVATE)

    fun owned(): Set<String> = prefs.getStringSet(KEY_OWNED, emptySet())?.toSet() ?: emptySet()

    fun blocked(): Set<String> = prefs.getStringSet(KEY_BLOCKED, emptySet())?.toSet() ?: emptySet()

    fun markOwned(productId: String, titleId: String) = update(KEY_OWNED, KEY_BLOCKED, productId, titleId)

    fun markBlocked(productId: String, titleId: String) = update(KEY_BLOCKED, KEY_OWNED, productId, titleId)

    fun clear() = prefs.edit().clear().apply()

    private fun update(addKey: String, removeKey: String, productId: String, titleId: String) {
        val keys = listOf(productId.lowercase(), titleId.lowercase()).filter { it.isNotBlank() }
        if (keys.isEmpty()) return
        val add = prefs.getStringSet(addKey, emptySet())!!.toMutableSet().apply { addAll(keys) }
        val remove = prefs.getStringSet(removeKey, emptySet())!!.toMutableSet().apply { removeAll(keys) }
        prefs.edit().putStringSet(addKey, add).putStringSet(removeKey, remove).apply()
    }

    private companion object {
        const val KEY_OWNED = "owned"
        const val KEY_BLOCKED = "blocked"
    }
}
