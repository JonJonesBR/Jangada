package io.github.jonjonesbr.jangada

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences

/**
 * Contexto só com SharedPreferences em memória. Como no Android, ler um valor com o tipo errado
 * lança ClassCastException.
 */
class FakePrefsContext : ContextWrapper(null) {
    private val files = HashMap<String, FakePrefs>()

    override fun getApplicationContext(): Context = this

    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = files.getOrPut(name) { FakePrefs() }
}

private class FakePrefs : SharedPreferences {
    private val values = LinkedHashMap<String, Any>()

    override fun getAll(): MutableMap<String, *> = LinkedHashMap(values)
    override fun getString(key: String, defValue: String?): String? = (values[key] as String?) ?: defValue
    override fun getInt(key: String, defValue: Int): Int = (values[key] as Int?) ?: defValue
    override fun getLong(key: String, defValue: Long): Long = (values[key] as Long?) ?: defValue
    override fun getFloat(key: String, defValue: Float): Float = (values[key] as Float?) ?: defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean = (values[key] as Boolean?) ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        (values[key] as MutableSet<String>?) ?: defValues

    override fun contains(key: String): Boolean = key in values
    override fun edit(): SharedPreferences.Editor = Edit()
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) = Unit

    private inner class Edit : SharedPreferences.Editor {
        private val changes = LinkedHashMap<String, Any?>()
        private var clear = false

        private fun set(key: String, value: Any?) = apply { changes[key] = value }

        override fun putString(key: String, value: String?) = set(key, value)
        override fun putStringSet(key: String, values: MutableSet<String>?) = set(key, values?.toMutableSet())
        override fun putInt(key: String, value: Int) = set(key, value)
        override fun putLong(key: String, value: Long) = set(key, value)
        override fun putFloat(key: String, value: Float) = set(key, value)
        override fun putBoolean(key: String, value: Boolean) = set(key, value)
        override fun remove(key: String) = set(key, null)
        override fun clear() = apply { clear = true }
        override fun commit(): Boolean {
            if (clear) values.clear()
            for ((key, value) in changes) if (value == null) values.remove(key) else values[key] = value
            return true
        }

        override fun apply() {
            commit()
        }
    }
}
