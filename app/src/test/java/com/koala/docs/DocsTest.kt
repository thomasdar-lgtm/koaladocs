package com.koala.docs

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DocsTest {
    private lateinit var ctx: Context
    private lateinit var dir: File

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        PdfOps.init(ctx)
        ctx.filesDir.deleteRecursively(); ctx.filesDir.mkdirs()
        dir = File(ctx.cacheDir, "t").apply { deleteRecursively(); mkdirs() }
    }

    /** PDF de test : chaque page a une largeur différente (200, 201…) pour reconnaître son origine. */
    private fun pdf(name: String, pages: Int, base: Int = 200, text: String? = null): File {
        val f = File(dir, "$name.pdf")
        PDDocument().use { d ->
            repeat(pages) { i ->
                val p = PDPage(PDRectangle((base + i).toFloat(), 400f))
                d.addPage(p)
                if (text != null) PDPageContentStream(d, p).use { s ->
                    s.beginText(); s.setFont(PDType1Font.HELVETICA, 12f); s.newLineAtOffset(20f, 200f); s.showText("$text $i"); s.endText()
                }
            }
            d.save(f)
        }
        return f
    }

    private fun widths(f: File) = PDDocument.load(f).use { d -> (0 until d.numberOfPages).map { d.getPage(it).mediaBox.width.toInt() } }
    private fun rotations(f: File) = PDDocument.load(f).use { d -> (0 until d.numberOfPages).map { d.getPage(it).rotation } }

    @Test
    fun fusionGardeLOrdre() {
        val out = File(dir, "m.pdf")
        PdfOps.merge(listOf(pdf("a", 2, 200), pdf("b", 3, 300)), out)
        assertEquals(listOf(200, 201, 300, 301, 302), widths(out))
    }

    @Test
    fun reorganiserTournerRetirer() {
        val src = pdf("a", 4)
        val out = File(dir, "r.pdf")
        PdfOps.rebuild(src, listOf(PageOp(3), PageOp(0, 90), PageOp(2, -90)), out)
        assertEquals(listOf(203, 200, 202), widths(out))
        assertEquals(listOf(0, 90, 270), rotations(out))
    }

    @Test
    fun plagesDePages() {
        assertEquals(listOf(0..2, 4..4, 6..9), PdfOps.parseRanges("1-3, 5, 7-", 10))
        assertEquals(listOf(0..1), PdfOps.parseRanges("-2", 10))
        assertNull(PdfOps.parseRanges("3-1", 10))
        assertNull(PdfOps.parseRanges("12", 10))
        assertNull(PdfOps.parseRanges("abc", 10))
        assertNull(PdfOps.parseRanges("", 10))
    }

    @Test
    fun decoupe() {
        val parts = PdfOps.split(pdf("a", 5), listOf(0..1, 2..2, 3..4), File(dir, "parts"))
        assertEquals(listOf(listOf(200, 201), listOf(202), listOf(203, 204)), parts.map { widths(it) })
    }

    @Test
    fun motDePasse() {
        val f = File(dir, "lock.pdf")
        PDDocument().use { d ->
            d.addPage(PDPage(PDRectangle(210f, 300f))); d.addPage(PDPage(PDRectangle(211f, 300f)))
            d.protect(StandardProtectionPolicy("proprio", "1234", AccessPermission()).apply { encryptionKeyLength = 128 })
            d.save(f)
        }
        assertEquals(Inspect.NeedPassword, PdfOps.inspect(f))
        assertNull(PdfOps.unlock(f, "faux", File(dir, "x.pdf")))
        val ok = File(dir, "ok.pdf")
        assertEquals(2, PdfOps.unlock(f, "1234", ok))
        val r = PdfOps.inspect(ok)
        assertTrue(r is Inspect.Ok && !r.restricted && r.pages == 2)
    }

    @Test
    fun pasUnPdf() {
        val f = File(dir, "faux.pdf").apply { writeText("bonjour") }
        assertEquals(Inspect.Invalid, PdfOps.inspect(f))
    }

    @Test
    fun texteExtrait() {
        val t = PdfOps.extractText(pdf("t", 2, text = "Facture EDF"))
        assertTrue(t, t.contains("Facture EDF 0") && t.contains("Facture EDF 1"))
    }

    @Test
    fun bibliothequeRechercheEtPersistance() {
        val lib = Library(ctx, "lib.json")
        assertEquals(6, lib.state.value.folders.size)
        val maison = lib.state.value.folders.first { it.name == "Maison" }
        val a = lib.add(pdf("a", 2), "Facture électricité.pdf", maison.id, 2, listOf("EDF"))
        val b = lib.add(pdf("b", 1), "Carte grise", null, 1)
        lib.saveText(b.id, "Certificat d'immatriculation GOLF")
        assertEquals("Facture électricité", a.name)
        assertTrue(lib.file(a.id).exists())

        // nom sans accent, mot-clé, nom du dossier, contenu
        assertEquals(listOf(a.id), lib.query(Filter.All, "electricite", Sort.Recent).map { it.doc.id })
        assertEquals(listOf(a.id), lib.query(Filter.All, "edf", Sort.Recent).map { it.doc.id })
        assertEquals(listOf(a.id), lib.query(Filter.All, "maison", Sort.Recent).map { it.doc.id })
        val hit = lib.query(Filter.All, "golf", Sort.Recent).single()
        assertTrue(hit.doc.id == b.id && hit.inText)
        assertEquals(listOf(b.id), lib.query(Filter.Unfiled, "", Sort.Recent).map { it.doc.id })
        assertEquals(listOf(b.id, a.id), lib.query(Filter.All, "", Sort.Name).map { it.doc.id })

        lib.update(b.id) { it.copy(fav = true) }
        lib.deleteFolder(maison.id)
        val again = Library(ctx, "lib.json")
        assertEquals(5, again.state.value.folders.size)
        assertEquals(null, again.doc(a.id)?.folder)
        assertTrue(again.doc(b.id)!!.fav)

        again.delete(listOf(a.id))
        assertTrue(!again.file(a.id).exists())
        assertEquals(1, Library(ctx, "lib.json").state.value.docs.size)
    }

    @Test
    fun restaurationSansDoublon() {
        val lib = Library(ctx, "lib.json")
        val a = lib.add(pdf("a", 1), "A", null, 1)
        val backup = lib.state.value.copy(docs = lib.state.value.docs + Doc(id = "zz", name = "B", pages = 1))
        val files = mapOf(a.id to pdf("a2", 1), "zz" to pdf("b", 1))
        assertEquals(1, lib.merge(backup, files))
        assertEquals(setOf("A", "B"), lib.state.value.docs.map { it.name }.toSet())
        assertEquals(0, lib.merge(backup, mapOf("zz" to pdf("b", 1))))
    }

    @Test
    fun deplacerLaSelection() {
        val l = listOf(1, 2, 3, 4, 5)
        assertEquals(listOf(2, 1, 4, 3, 5), moveSelected(l, { it == 2 || it == 4 }, -1))
        assertEquals(listOf(1, 3, 2, 5, 4), moveSelected(l, { it == 2 || it == 4 }, 1))
        assertEquals(listOf(1, 2, 3, 4, 5), moveSelected(l, { it == 1 || it == 2 }, -1))
        assertEquals(listOf(1, 2, 3, 4, 5), moveSelected(l, { it == 5 }, 1))
    }

    @Test
    fun bulletinDePaieReconnu() {
        val jan = Recognize.Period(1, 2025)
        assertEquals(jan, Recognize.payslip("bulletin-de-paie-du-01012025-au-31012025"))
        assertEquals(jan, Recognize.payslip("bulletin-de-paie-du-01012025-au-31012025 (1)"))
        assertEquals(jan, Recognize.payslip("Bulletin de paie\nPériode du 01/01/2025 au 31/01/2025"))
        assertEquals(Recognize.Period(12, 2026), Recognize.payslip("bulletin-de-paie-du-01122026-au-31122026"))
        assertNull(Recognize.payslip("releve-du-01012025-au-31012025"))
        assertNull(Recognize.payslip("bulletin-de-paie-du-01012025-au-31122025"))
        assertNull(Recognize.payslip("bulletin-de-paie"))
    }

    @Test
    fun bulletinDePaiePresaisi() {
        val lib = Library(ctx, "lib.json")
        val travail = lib.state.value.folders.first { it.name == "Travail" }.id
        val maison = lib.state.value.folders.first { it.name == "Maison" }.id
        val nom = "bulletin-de-paie-du-01012025-au-31012025"
        val f = pdf("p", 1)
        assertEquals(Recognize.Info("BSE 0125", travail, listOf("Bulletin de paie", "2025")), Recognize.suggest(lib, f, nom, null))
        assertEquals(maison, Recognize.suggest(lib, f, nom, maison).folder)
        // Nom quelconque : reconnu par le contenu de la première page
        val t = pdf("t", 1, text = "Bulletin de paie Periode du 01/02/2026 au 28/02/2026")
        assertEquals("BSE 0226", Recognize.suggest(lib, t, "document", null).name)
        // Autre document : rien ne change
        assertEquals(Recognize.Info("Facture", null, emptyList()), Recognize.suggest(lib, f, "Facture", null))
        // Déjà présent, et rangé ailleurs par l'utilisateur
        lib.add(pdf("q", 1), "BSE 0125", maison, 1)
        val again = Recognize.suggest(lib, f, nom, null)
        assertEquals("BSE 0125 (2)", again.name)
        assertEquals(maison, again.folder)
    }

    @Test
    fun renommerLesBulletinsExistants() {
        val lib = Library(ctx, "lib.json")
        val travail = lib.state.value.folders.first { it.name == "Travail" }.id
        val a = lib.add(pdf("a", 1), "bulletin-de-paie-du-01022025-au-28022025", travail, 1, listOf("Perso"))
        val b = lib.add(pdf("b", 1), "bulletin-de-paie-du-01012025-au-31012025", travail, 1)
        val c = lib.add(pdf("c", 1, text = "Bulletin de paie Periode du 01/01/2026 au 31/01/2026"), "BSE 0126", travail, 1)
        val d = lib.add(pdf("d", 1, text = "Bulletin de paie Periode du 01/01/2026 au 31/01/2026"), "Salaire", travail, 1)
        val e = lib.add(pdf("e", 1), "Contrat de travail", travail, 1)
        val plan = Recognize.plan(lib, lib.state.value.docs)
        assertEquals(listOf(b.id to "BSE 0125", a.id to "BSE 0225", d.id to "BSE 0126 (2)"), plan.map { it.id to it.to })
        assertEquals("Salaire", lib.doc(d.id)!!.name) // l'aperçu ne change rien
        Recognize.apply(lib, plan.filter { it.id != d.id })
        val r = lib.doc(a.id)!!
        assertEquals("BSE 0225", r.name)
        assertEquals(travail, r.folder)
        assertEquals(listOf("Perso", "Bulletin de paie", "2025"), r.tags)
        assertEquals(listOf("BSE 0126", "Salaire", "Contrat de travail"), listOf(c, d, e).map { lib.doc(it.id)!!.name })
    }

    @Test
    fun doublons() {
        val lib = Library(ctx, "lib.json")
        val travail = lib.state.value.folders.first { it.name == "Travail" }.id
        val src = pdf("x", 1, text = "Facture")
        fun copy(n: String) = src.copyTo(File(dir, n), overwrite = true)
        val copie = lib.add(copy("1.pdf"), "Facture (2)", null, 1)
        val garde = lib.add(copy("2.pdf"), "Facture", travail, 1)
        val m1 = lib.add(pdf("m1", 1, 200), "bulletin-de-paie-du-01012025-au-31012025", travail, 1)
        val m2 = lib.add(pdf("m2", 1, 300), "bulletin-de-paie-du-01012025-au-31012025 (1)", travail, 1)
        lib.add(pdf("m3", 1, 400), "bulletin-de-paie-du-01022025-au-28022025", travail, 1)
        // Deux scans sans texte, différents : pas des doublons
        lib.add(pdf("s1", 1, 500), "Scan A", null, 1); lib.add(pdf("s2", 1, 600), "Scan B", null, 1)
        val long = "Contrat de travail entre les parties ".repeat(8)
        val t1 = lib.add(pdf("t1", 1, 700, long), "Contrat", travail, 1)
        val t2 = lib.add(pdf("t2", 1, 710, long), "Contrat bis", travail, 1)

        val g = Duplicates.find(lib)
        assertEquals(
            setOf(Triple(garde.id, copie.id, Same.File), Triple(m1.id, m2.id, Same.Month), Triple(t1.id, t2.id, Same.Text)),
            g.map { Triple(it.keep.id, it.others.single().first.id, it.others.single().second) }.toSet(),
        )
        val st = DupState(g)
        assertEquals(listOf(copie.id), st.checked.toList()) // seule la copie identique est cochée
        val f = g.first { it.keep.id == garde.id }
        assertTrue(!st.toggle(f, garde.id)) // impossible de tout supprimer
        assertTrue(st.toggle(f, copie.id) && st.toggle(f, garde.id))
    }
}
