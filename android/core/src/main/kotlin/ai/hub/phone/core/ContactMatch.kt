package ai.hub.phone.core

import java.text.Normalizer

/**
 * Finds contacts by a name as a voice assistant heard it: Latin and Cyrillic spellings match each
 * other (Andrii, Андрій), case, diacritics and common spelling variants are ignored, nicknames
 * count, and when nothing matches, one wrong letter per word is allowed.
 */
object ContactMatch {
    /** The contacts (one entry per distinct number) that fit the query, best tier first. */
    fun find(contacts: List<Contact>, query: String): List<Contact> {
        val words = words(query)
        if (words.isEmpty()) return emptyList()
        val seen = HashSet<String>()
        val unique = contacts.filter { seen.add("${it.id ?: it.name}|${Actions.digits(it.number)}") }
        val keyed = unique.map { it to names(it) }
        val whole = words.joinToString(" ")
        val exact = keyed.filter { (_, names) -> names.any { it.joinToString(" ") == whole } }
        if (exact.isNotEmpty()) return exact.map { it.first }
        val partial = keyed.filter { (_, names) -> names.any { name -> words.all { w -> name.any { it.startsWith(w) } } } }
        if (partial.isNotEmpty()) return partial.map { it.first }
        val inside = keyed.filter { (_, names) -> names.any { name -> words.all { w -> name.any { it.contains(w) } } } }
        if (inside.isNotEmpty()) return inside.map { it.first }
        return keyed.filter { (_, names) -> names.any { name -> words.all { w -> name.any { close(w, it) } } } }.map { it.first }
    }

    /** The name and each nickname of a contact, as lists of folded words. */
    private fun names(c: Contact): List<List<String>> = (listOf(c.name) + c.nicknames).map(::words).filter { it.isNotEmpty() }

    fun words(text: String): List<String> = fold(text).split(' ').filter { it.isNotEmpty() }

    /** Lowercase Latin letters and digits, with spelling variants folded together. */
    fun fold(text: String): String {
        val lower = text.lowercase()
        val latin = StringBuilder()
        for (ch in lower) latin.append(CYRILLIC[ch] ?: ch.toString())
        val plain = Normalizer.normalize(latin, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        var s = plain.replace(Regex("[^a-z0-9]+"), " ")
        for ((from, to) in VARIANTS) s = s.replace(from, to)
        return s.replace(Regex("(.)\\1+"), "$1").trim()
    }

    /** One letter added, dropped or changed, for words of four letters or more. */
    private fun close(word: String, name: String): Boolean {
        if (word.length < 4) return false
        val target = if (name.length > word.length + 1) name.substring(0, word.length) else name
        return distance(word, target) <= 1
    }

    private fun distance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            prev = cur
        }
        return prev[b.length]
    }

    private val VARIANTS = listOf("kh" to "h", "g" to "h", "w" to "v", "y" to "i", "j" to "i", "ph" to "f", "ck" to "k", "x" to "ks", "q" to "k")

    /** Ukrainian national transliteration, plus the Russian letters it lacks. */
    private val CYRILLIC: Map<Char, String> = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "h", 'ґ' to "g", 'д' to "d", 'е' to "e", 'є' to "ie",
        'ж' to "zh", 'з' to "z", 'и' to "y", 'і' to "i", 'ї' to "i", 'й' to "i", 'к' to "k", 'л' to "l",
        'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u",
        'ф' to "f", 'х' to "kh", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "shch", 'ь' to "", 'ю' to "iu",
        'я' to "ia", 'ы' to "y", 'э' to "e", 'ё' to "e", 'ъ' to "", '\'' to "", '’' to "", 'ʼ' to "",
    )
}
