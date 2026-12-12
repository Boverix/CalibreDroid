package net.calibredroid.local

/**
 * The equivalent of calibre's Tag browser: the authors, series, tags, publishers
 * and languages in the library, with how many books each has.
 */
enum class CategoryField(val key: String, val label: String) {
    AUTHORS("authors", "Authors"),
    SERIES("series", "Series"),
    TAGS("tags", "Tags"),
    PUBLISHER("publisher", "Publishers"),
    LANGUAGES("languages", "Languages"),
    FORMATS("formats", "Formats"),
    ;

    /** The search that lists the books of [item], in calibre's syntax: `authors:"=Isaac Asimov"`. */
    fun query(item: String): String = "$key:\"=${item.replace("\\", "\\\\").replace("\"", "\\\"")}\""

    companion object {
        fun fromKey(key: String): CategoryField? = entries.firstOrNull { it.key == key || (key == "publishers" && it == PUBLISHER) }
    }
}

data class CategoryItem(val name: String, val count: Int, val averageRating: Double)

object LibraryCategories {

    fun values(r: LocalBookRecord, field: CategoryField): List<String> = when (field) {
        CategoryField.AUTHORS -> r.authors
        CategoryField.SERIES -> listOfNotNull(r.series)
        CategoryField.TAGS -> r.tags
        CategoryField.PUBLISHER -> listOfNotNull(r.publisher)
        CategoryField.LANGUAGES -> r.languages
        CategoryField.FORMATS -> r.formats.keys.map { it.uppercase() }
    }.filter { it.isNotBlank() }.distinct()

    /**
     * Items of [field] with their book counts. Sorted like calibre: by name (authors
     * by their sort form, "Asimov, Isaac"), or by "popularity" (count) or "rating".
     */
    fun items(books: List<LocalBookRecord>, field: CategoryField, sort: String = "name", ascending: Boolean = true): List<CategoryItem> {
        // Case-insensitive grouping; the first spelling seen is shown.
        val groups = LinkedHashMap<String, MutableList<LocalBookRecord>>()
        val names = HashMap<String, String>()
        for (b in books) for (v in values(b, field)) {
            val key = LibrarySearch.fold(v)
            names.putIfAbsent(key, v)
            groups.getOrPut(key) { mutableListOf() } += b
        }
        val items = groups.map { (key, list) ->
            val rated = list.mapNotNull { it.rating?.takeIf { r -> r > 0 } }
            CategoryItem(names.getValue(key), list.size, if (rated.isEmpty()) 0.0 else rated.average())
        }
        val byName = compareBy<CategoryItem> {
            LibrarySearch.fold(if (field == CategoryField.AUTHORS) LibrarySearch.authorSort(it.name) else LibrarySearch.titleSort(it.name))
        }
        // Ties are always in name order.
        val comparator = when (sort) {
            "popularity", "count" -> compareBy<CategoryItem> { it.count }.let { if (ascending) it else it.reversed() }.then(byName)
            "rating" -> compareBy<CategoryItem> { it.averageRating }.let { if (ascending) it else it.reversed() }.then(byName)
            else -> if (ascending) byName else byName.reversed()
        }
        return items.sortedWith(comparator)
    }
}
