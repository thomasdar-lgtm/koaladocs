package com.koala.docs

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.security.MessageDigest

enum class Same(val label: String) {
    File("Fichier identique"), Text("Même texte, à vérifier"), Month("Même mois de paie, à vérifier")
}

/** Un groupe : le document à garder, et ceux qui lui ressemblent (avec la raison). */
class DupGroup(val keep: Doc, val others: List<Pair<Doc, Same>>)

object Duplicates {
    private fun hash(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s -> val b = ByteArray(65536); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private class Sig(val hash: String, val text: String?, val month: Recognize.Period?)

    fun find(lib: Library, onProgress: (Float) -> Unit = {}): List<DupGroup> {
        val docs = lib.state.value.docs
        val sig = HashMap<String, Sig>()
        docs.forEachIndexed { i, d ->
            runCatching {
                val t = lib.indexedText(d.id) ?: runCatching { PdfOps.extractText(lib.file(d.id)) }.getOrDefault("")
                val n = norm(t).replace(Regex("\\s+"), " ")
                // Un texte trop court (scan, page presque vide) ne prouve rien
                sig[d.id] = Sig(hash(lib.file(d.id)), if (n.length >= 200) "${d.pages}|$n" else null, Recognize.payslip(d.name) ?: Recognize.payslip(n))
            }
            onProgress((i + 1f) / docs.size)
        }
        // On relie les documents qui ont le même fichier, le même texte ou le même mois de paie
        val group = docs.associate { it.id to it.id }.toMutableMap()
        fun root(x: String): String { var r = x; while (group[r] != r) r = group.getValue(r); return r }
        for (key in listOf<(Sig) -> Any?>({ it.hash }, { it.text }, { it.month }))
            docs.filter { d -> sig[d.id]?.let(key) != null }.groupBy { d -> key(sig.getValue(d.id)) }.values
                .forEach { l -> l.drop(1).forEach { group[root(it.id)] = root(l[0].id) } }
        return docs.groupBy { root(it.id) }.values.filter { it.size > 1 }.map { l ->
            // On garde de préférence le favori, puis le document classé, puis celui sans « (2) », puis le plus ancien
            val k = l.sortedWith(compareBy({ !it.fav }, { lib.folder(it.folder) == null }, { Regex("\\(\\d+\\)$").containsMatchIn(it.name) }, { it.added })).first()
            val ks = sig[k.id]
            DupGroup(k, l.filter { it.id != k.id }.map { d ->
                val s = sig[d.id]
                d to when { s?.hash == ks?.hash -> Same.File; s?.text != null && s.text == ks?.text -> Same.Text; else -> Same.Month }
            })
        }
    }
}

/** Résultat affiché ; seules les copies strictement identiques sont cochées d'avance. */
class DupState(val groups: List<DupGroup>) {
    val checked = mutableStateListOf<String>().apply { addAll(groups.flatMap { g -> g.others.filter { it.second == Same.File }.map { it.first.id } }) }

    /** On ne peut jamais cocher tous les documents d'un groupe : il en reste toujours un. */
    fun toggle(g: DupGroup, id: String): Boolean {
        if (checked.remove(id)) return true
        val all = g.others.map { it.first.id } + g.keep.id
        if (all.count { it !in checked } <= 1) return false
        return checked.add(id)
    }
}

@Composable
fun DuplicatesDialog(app: AppState, st: DupState, onDismiss: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    val n = st.checked.size
    KDialog("Doublons", onDismiss, buttons = {
        Pill("Fermer", onClick = onDismiss)
        Pill("Supprimer ($n)", primary = true, danger = true, enabled = n > 0) { confirm = true }
    }) {
        Text("Les documents cochés seront supprimés. Il en reste toujours un par groupe.", color = Muted, fontSize = 13.sp, lineHeight = 18.sp)
        st.groups.forEach { g ->
            Spacer(Modifier.height(12.dp))
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Navy2).padding(horizontal = 10.dp, vertical = 6.dp)) {
                (listOf(g.keep to null) + g.others).forEach { (d, why) ->
                    val on = d.id in st.checked
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { if (!st.toggle(g, d.id)) app.msg("Il faut en garder au moins un") }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).background(if (on) Red else Color.Transparent)
                                .border(2.dp, if (on) Red else Muted, RoundedCornerShape(7.dp)),
                            contentAlignment = Alignment.Center,
                        ) { if (on) Glyph(G.Trash, Color.White, 15.dp) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(d.name, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("${app.lib.folder(d.folder)?.name ?: "Non classé"} · ${fmtSize(d.size)} · ${fmtDate(d.added)}", color = Muted, fontSize = 12.sp)
                            Text(why?.label ?: "À garder", color = if (why == null) Green else if (why == Same.File) Red else Yellow, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        // Ouvre le document ; en revenant à l'accueil, cette fenêtre réapparaît avec les mêmes cases
                        IconBtn(G.Search, Yellow, 40) { app.screen = Screen.Viewer(d.id) }
                    }
                }
            }
        }
    }
    if (confirm) ConfirmDialog(
        if (n > 1) "Supprimer $n documents ?" else "Supprimer ce document ?",
        "Suppression définitive sur le téléphone. Rien n'est effacé sur ton Drive.", "Supprimer", onDismiss = { confirm = false },
    ) { confirm = false; val ids = st.checked.toList(); onDismiss(); app.delete(ids) }
}
