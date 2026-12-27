package com.koala.docs

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Captures de contrôle des écrans (téléphone type S25), avec une bibliothèque d'exemple. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi")
class ScreenshotTest {
    private fun seed(): Library {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        PdfOps.init(ctx)
        ctx.filesDir.deleteRecursively(); ctx.filesDir.mkdirs()
        val lib = Library(ctx)
        val f = lib.state.value.folders.associateBy { it.name }
        val tmp = File(ctx.cacheDir, "seed").apply { mkdirs() }
        listOf(
            Triple("Facture EDF novembre", "Maison", 2), Triple("Carte grise Golf 5", "Voiture", 1),
            Triple("Relevé de compte octobre", "Banque", 4), Triple("Ordonnance", "Santé", 1),
            Triple("Bordereau Mondial Relay", "Vinted", 1), Triple("Notice autoradio", null, 18),
        ).forEachIndexed { i, (n, folder, pages) ->
            val src = File(tmp, "$i.pdf")
            PDDocument().use { d -> repeat(pages) { d.addPage(PDPage(PDRectangle.A4)) }; d.save(src) }
            val doc = lib.add(src, n, folder?.let { f[it]?.id }, pages, if (i == 0) listOf("EDF", "électricité") else emptyList())
            if (i == 1) lib.update(doc.id) { it.copy(fav = true) }
        }
        return lib
    }

    private fun shoot(name: String, setup: (MainActivity) -> Unit = {}) {
        val sc = ActivityScenario.launch(MainActivity::class.java)
        sc.onActivity { setup(it) }
        repeat(10) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(150) }
        sc.onActivity { a ->
            val v = a.window.decorView
            val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(bmp))
            // Les fenêtres de dialogue sont dans leur propre fenêtre : on les dessine par-dessus
            val dir = File("build/shots").apply { mkdirs() }
            org.robolectric.shadows.ShadowDialog.getLatestDialog()?.window?.decorView?.let { d ->
                if (d.width > 0) {
                    val db = Bitmap.createBitmap(d.width, d.height, Bitmap.Config.ARGB_8888)
                    d.draw(Canvas(db))
                    File(dir, "$name-fenetre.png").outputStream().use { db.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
            }
            File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        sc.close()
    }

    @Test
    fun accueil() { seed(); shoot("1-accueil") }

    @Test
    fun accueilVide() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        ctx.filesDir.deleteRecursively(); ctx.filesDir.mkdirs()
        shoot("2-vide")
    }

    @Test
    fun dossier() { val lib = seed(); shoot("3-dossier") { it.app.filter = Filter.In(lib.state.value.folders.first { f -> f.name == "Maison" }.id); it.app.folderOpen = true } }

    @Test
    fun pages() { val lib = seed(); shoot("4-pages") { it.app.screen = Screen.Pages(lib.state.value.docs.last().id) } }

    @Test
    fun lecteur() { val lib = seed(); shoot("5-lecteur") { it.app.screen = Screen.Viewer(lib.state.value.docs.first().id) } }

    private fun secure() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        shadowOf(ctx.getSystemService(android.app.KeyguardManager::class.java)).setIsDeviceSecure(true)
    }

    @Test
    fun verrouille() {
        seed(); secure()
        LockState(ApplicationProvider.getApplicationContext()).change(true)
        shoot("6-verrou") { org.junit.Assert.assertTrue(it.app.lock.locked) }
    }

    @Test
    fun reglages() {
        seed(); secure()
        shoot("7-fond") { it.app.settings = true }
    }

    @Test
    fun delaiDeVerrouillage() {
        val l = LockState(ApplicationProvider.getApplicationContext())
        l.left(1_000); l.back(500_000)
        org.junit.Assert.assertFalse(l.locked) // option désactivée
        l.change(true)
        org.junit.Assert.assertFalse(l.locked)
        l.left(1_000); l.back(31_000)
        org.junit.Assert.assertFalse(l.locked)
        l.left(1_000); l.back(61_000)
        org.junit.Assert.assertTrue(l.locked)
        l.unlock()
        org.junit.Assert.assertFalse(l.locked)
        org.junit.Assert.assertTrue(LockState(ApplicationProvider.getApplicationContext()).locked) // nouveau lancement
    }

    @Test
    fun renommer() {
        seed()
        shoot("8-fond") { it.app.renames = (1..3).map { m -> Recognize.Rename("$m", "bulletin-de-paie-du-010${m}2025-au-280${m}2025", "BSE 0${m}25", 2025) } }
    }

    @Test
    fun doublons() {
        val d = seed().state.value.docs
        shoot("9-fond") { it.app.dups = DupState(listOf(DupGroup(d[0], listOf(d[1] to Same.File)), DupGroup(d[2], listOf(d[3] to Same.Month)))) }
    }

    @Test
    fun supprimerFermeLesDoublons() {
        val d = seed().state.value.docs
        val sc = ActivityScenario.launch(MainActivity::class.java)
        sc.onActivity {
            it.app.dups = DupState(listOf(DupGroup(d[0], listOf(d[1] to Same.File))))
            it.app.delete(listOf(d[0].id))
            org.junit.Assert.assertNull(it.app.dups)
        }
        sc.close()
    }
}
