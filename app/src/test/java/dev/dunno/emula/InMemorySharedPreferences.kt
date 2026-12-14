package dev.dunno.emula

import android.content.SharedPreferences

internal class InMemorySharedPreferences : SharedPreferences {
    val values = linkedMapOf<String, Any?>()

    override fun getAll(): MutableMap<String, *> = values
    override fun getString(key: String?, defValue: String?): String? =
        (values[key] as? String) ?: defValue
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        defValues
    override fun getInt(key: String?, defValue: Int): Int =
        (values[key] as? Int) ?: defValue
    override fun getLong(key: String?, defValue: Long): Long =
        (values[key] as? Long) ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float =
        (values[key] as? Float) ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean =
        (values[key] as? Boolean) ?: defValue
    override fun contains(key: String?): Boolean = values.containsKey(key)
    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?
    ) {}
    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?
    ) {}

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private var clearAll = false
        private val updates = linkedMapOf<String, Any?>()
        private val removals = linkedSetOf<String>()

        override fun putString(key: String?, value: String?) = apply {
            if (key != null) updates[key] = value
        }
        override fun putStringSet(key: String?, values: MutableSet<String>?) = this
        override fun putInt(key: String?, value: Int) = apply {
            if (key != null) updates[key] = value
        }
        override fun putLong(key: String?, value: Long) = apply {
            if (key != null) updates[key] = value
        }
        override fun putFloat(key: String?, value: Float) = apply {
            if (key != null) updates[key] = value
        }
        override fun putBoolean(key: String?, value: Boolean) = apply {
            if (key != null) updates[key] = value
        }
        override fun remove(key: String?) = apply {
            if (key != null) removals.add(key)
        }
        override fun clear() = apply { clearAll = true }
        override fun commit(): Boolean {
            if (clearAll) values.clear()
            removals.forEach { values.remove(it) }
            values.putAll(updates)
            return true
        }
        override fun apply() {
            commit()
        }
    }
}
