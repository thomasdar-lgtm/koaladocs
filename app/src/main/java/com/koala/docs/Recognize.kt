package com.koala.docs

import java.io.File

/** Reconnaît un bulletin de paie et sa période, pour préremplir nom, dossier et mots-clés. */
object Recognize {
    data class Info(val name: String, val folder: String?, val tags: List<String>)
    data class Period(val month: Int, val year: Int)

    private const val DATE = "(\\d{2})[/. _-]?(\\d{2})[/. _-]?(20\\d{2})"
    private val PERIOD = Regex("(?<![a-z])du[ :_-]*$DATE[ _-]*au[ :_-]*$DATE(?!\\d)")
    private val PAYSLIP = Regex("bulletin[ _-]*(de[ _-]*)?(paie|paye|salaire)")
    private val NAMED = Regex("BSE \\d{4}( \\(\\d+\\))?")

    /** Mois du bulletin, d'après un nom de fichier ou un texte. Null si ce n'en est pas un ou en cas de doute. */
    fun payslip(text: String): Period? {
        val t = norm(text).replace(Regex("\\s+"), " ")
        if (!PAYSLIP.containsMatchIn(t)) return null
        val (d1, m1, y1, d2, m2, y2) = (PERIOD.find(t) ?: return null).destructured
        if (d1.toInt() !in 1..31 || d2.toInt() !in 1..31 || m1.toInt() !in 1..12) return null
        // Une période à cheval sur plusieurs mois n'est pas un bulletin mensuel : on ne devine pas
        if (m1 != m2 || y1 != y2) return null
        return Period(m1.toInt(), y1.toInt())
    }

    private fun base(p: Period) = "BSE %02d%02d".format(p.month, p.year % 100)

    /** `folder` = dossier déjà choisi (dossier ouvert ou sous-dossier du Drive) : il est toujours respecté. */
    fun suggest(lib: Library, file: File, name: String, folder: String?): Info {
        val p = payslip(name) ?: runCatching { payslip(PdfOps.extractText(file, 1)) }.getOrNull()
            ?: return Info(name, folder, emptyList())
        val s = lib.state.value
        val base = base(p)
        var n = base; var i = 2
        while (s.docs.any { norm(it.name) == norm(n) }) n = "$base (${i++})"
        // Même dossier que les bulletins précédents, sinon « Travail »
        val before = s.docs.filter { NAMED.matches(it.name) && lib.folder(it.folder) != null }.maxByOrNull { it.added }?.folder
        return Info(n, folder ?: before ?: s.folders.firstOrNull { norm(it.name) == "travail" }?.id, listOf("Bulletin de paie", "${p.year}"))
    }

    data class Rename(val id: String, val from: String, val to: String, val year: Int)

    /** Bulletins déjà rangés dont le nom ne suit pas la trame « BSE MMAA ». Ne modifie rien. */
    fun plan(lib: Library, docs: List<Doc>, onProgress: (Float) -> Unit = {}): List<Rename> {
        val found = docs.mapIndexedNotNull { i, d ->
            val p = payslip(d.name) ?: runCatching { payslip(PdfOps.extractText(lib.file(d.id), 1)) }.getOrNull()
            onProgress((i + 1f) / docs.size)
            p?.let { d to it }
        }.filterNot { (d, p) -> Regex(Regex.escape(base(p)) + "( \\(\\d+\\))?").matches(d.name) }
            .sortedWith(compareBy({ it.second.year }, { it.second.month }, { it.first.added }))
        val moving = found.map { it.first.id }.toSet()
        val used = lib.state.value.docs.filterNot { it.id in moving }.map { norm(it.name) }.toMutableSet()
        return found.map { (d, p) ->
            var n = base(p); var i = 2
            while (!used.add(norm(n))) n = "${base(p)} (${i++})"
            Rename(d.id, d.name, n, p.year)
        }
    }

    fun apply(lib: Library, list: List<Rename>) = list.forEach { r ->
        lib.update(r.id) { d -> d.copy(name = r.to, tags = (d.tags + "Bulletin de paie" + "${r.year}").distinctBy { norm(it) }) }
    }
}
