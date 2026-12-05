package com.sesameware.smartyard_oem.ui.main.address.inputAddress

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Filter
import android.widget.Filterable
import android.widget.TextView
import androidx.annotation.LayoutRes
import java.util.Locale

class InputAddressAdapter<T>(
    context: Context,
    private val hint: String,
    @field:LayoutRes
    private val layoutResource: Int = android.R.layout.simple_list_item_1,
    private val getItemText: (T) -> String,
    private val getItemId: (T) -> Long = { 0L }
) : ArrayAdapter<T>(context, layoutResource), Filterable {

    private val originalList = mutableListOf<T>()
    private val filteredList = mutableListOf<T>()


    fun addData(items: List<T>) {
        originalList.clear()
        originalList.addAll(items)
        filteredList.clear()
        filteredList.addAll(items)
        notifyDataSetChanged()
    }

    fun sanitize(query: String?): String = sanitizeAddressQuery(query, hint)

    fun findExactMatch(query: String): T? {
        val cleanQuery = sanitize(query)
        if (cleanQuery.isBlank()) return null

        return originalList.find { item ->
            val rawItemText = getItemText(item)
            val cleanItemText = sanitize(rawItemText)

            rawItemText.equals(cleanQuery, ignoreCase = true) ||
            cleanItemText.equals(cleanQuery, ignoreCase = true) ||
            rawItemText.equals(query.trim(), ignoreCase = true) ||
            cleanItemText.equals(query.trim(), ignoreCase = true)
        }
    }

    override fun getCount(): Int = filteredList.size
    override fun getItem(position: Int): T? = filteredList.getOrNull(position)
    override fun getItemId(position: Int): Long = filteredList.getOrNull(position)
        ?.let(getItemId)
        ?: 0L

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val view = (convertView as? TextView) ?:
            LayoutInflater.from(context)
                .inflate(layoutResource, parent, false) as TextView
        view.text = getItem(position)?.let(getItemText).orEmpty()
        return view
    }

    override fun getFilter(): Filter = object : Filter() {
        override fun performFiltering(constraint: CharSequence?): FilterResults {
            val cleanQuery = sanitizeAddressQuery(constraint?.toString(), hint)
                .lowercase(Locale.getDefault())

            val hasTwoValidChars = cleanQuery.contains(Regex("""\S{2}"""))
            val isNumber = cleanQuery.toIntOrNull() != null

            val results = FilterResults()

            if (hasTwoValidChars || isNumber) {
                results.values = originalList.filter {
                    getItemText(it).lowercase(Locale.getDefault()).contains(cleanQuery)
                }
                results.count = (results.values as List<*>).size
            } else {
                results.values = emptyList<T>()
                results.count = 0
            }

            return results
        }

        @Suppress("UNCHECKED_CAST")
        override fun publishResults(constraint: CharSequence?, results: FilterResults?) {
            filteredList.clear()
            if (results?.values is List<*>) {
                filteredList.addAll(results.values as List<T>)
            }
            notifyDataSetChanged()
        }
    }

    companion object {
        // Removes address part type, like "st.", "apt." or "city". Uses hint for comparison
        fun sanitizeAddressQuery(query: String?, hint: String): String {
            if (query.isNullOrBlank()) return ""
            val trimmed = query.trim()

            if (hint.startsWith(trimmed.removeSuffix("."), ignoreCase = true)) {
                return ""
            }

            val match = Regex("""^([^\s.]+)[.\s]+(.*)$""").find(trimmed)

            if (match != null) {
                val prefix = match.groupValues[1]
                val remainder = match.groupValues[2].trim()

                if (hint.startsWith(prefix, ignoreCase = true)) {
                    return remainder
                }
            }

            return trimmed
        }
    }
}