package com.forgemind.app.data.prefs

import android.content.Context

/** Small local-only settings. No credentials and no remote permission imports. */
interface LocalFeaturePersistence {
    fun read(): String?
    fun write(value: String): Boolean
}

internal class AndroidLocalFeaturePersistence(context: Context, name: String) : LocalFeaturePersistence {
    private val prefs = (context.applicationContext ?: context).getSharedPreferences(name, Context.MODE_PRIVATE)
    override fun read(): String? = prefs.getString("state", null)
    override fun write(value: String): Boolean = prefs.edit().putString("state", value).commit()
}
