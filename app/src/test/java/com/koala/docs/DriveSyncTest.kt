package com.koala.docs

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Faux Drive en mémoire : dossiers et fichiers PDF (le nombre de pages sert à reconnaître le contenu). */
private class FakeDrive(private val dir: File) : DriveApi {
    val items = LinkedHashMap<String, Triple<DFile, String, Int>>() // id → (fichier, parent, pages)
    private var n = 0
    var rootCreated = 0

    override fun root(): String =
        items.values.firstOrNull { it.first.name == "Koaladocs" && it.second == "root" }?.first?.id
            ?: createFolder("Koaladocs", "root")!!.also { rootCreated++ }

    override fun children(folderId: String) = items.values.filter { it.second == folderId }.map { it.first }

    override fun createFolder(name: String, parent: String): String {
        val id = "d${n++}"
        items[id] = Triple(DFile(id, name, DFile.FOLDER, ""), parent, 0)
        return id
    }

    fun put(name: String, parent: String, pages: Int, mod: String = "1"): String {
        val id = "f${n++}"
        items[id] = Triple(DFile(id, name, "application/pdf", mod), parent, pages)
        return id
    }

    fun touch(id: String, pages: Int, mod: String) {
        val (f, p, _) = items.getValue(id); items[id] = Triple(f.copy(modified = mod), p, pages)
    }

    fun folder(name: String) = items.values.first { it.first.isFolder && it.first.name == name }.first.id

    override fun download(f: DFile, dst: File) {
        PDDocument().use { d -> repeat(items.getValue(f.id).third) { d.addPage(PDPage(PDRectangle.A4)) }; d.save(dst) }
    }

    override fun email() = "test@gmail.com"
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DriveSyncTest {
    private lateinit var ctx: Context

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        PdfOps.init(ctx)
        ctx.filesDir.deleteRecursively(); ctx.filesDir.mkdirs()
    }

    private val prepare: suspend (File, String) -> Pair<File, Int>? = { f, _ ->
        (PdfOps.inspect(f) as? Inspect.Ok)?.let { f to it.pages }
    }

    @Test
    fun synchroCompleteSansDoublon() = runBlocking {
        val lib = Library(ctx)
        val drive = FakeDrive(ctx.cacheDir)
        val sync = DriveSync(lib, File(ctx.filesDir, "drive.json"), File(ctx.cacheDir, "w"))

        // 1re synchro : dossier Koaladocs + un sous-dossier par dossier de l'appli
        assertEquals(0, sync.run(drive, prepare).added)
        assertEquals(1, drive.rootCreated)
        val root = drive.root()
        assertEquals(lib.state.value.folders.map { it.name }.toSet(), drive.children(root).map { it.name }.toSet())

        // Fichiers déposés depuis le PC
        val banque = lib.state.value.folders.first { it.name == "Banque" }
        val a = drive.put("Relevé novembre.pdf", drive.folder("Banque"), 3)
        drive.put("Notice.pdf", root, 1)
        drive.put("photo.jpg", root, 1).let { id -> drive.items[id] = drive.items.getValue(id).let { Triple(it.first.copy(mime = "image/jpeg"), it.second, 1) } }
        val perso = drive.createFolder("Impôts", root)
        drive.put("Avis 2026.pdf", perso, 2)

        val r = sync.run(drive, prepare)
        assertEquals(3, r.added)
        val docs = lib.state.value.docs.associateBy { it.name }
        assertEquals(banque.id, docs.getValue("Relevé novembre").folder)
        assertEquals(3, docs.getValue("Relevé novembre").pages)
        assertEquals(null, docs.getValue("Notice").folder)
        val impots = lib.state.value.folders.first { it.name == "Impôts" }
        assertEquals(impots.id, docs.getValue("Avis 2026").folder)

        // Rien de nouveau : pas de doublon
        assertEquals(0, sync.run(drive, prepare).added)
        assertEquals(3, lib.state.value.docs.size)

        // Modifié sur le Drive : le document est remplacé
        drive.touch(a, 5, "2")
        val u = sync.run(drive, prepare)
        assertEquals(1, u.updated)
        assertEquals(5, lib.state.value.docs.first { it.name == "Relevé novembre" }.pages)

        // Supprimé dans l'appli : pas ré-importé, même s'il change sur le Drive
        lib.delete(listOf(docs.getValue("Notice").id))
        assertEquals(0, sync.run(drive, prepare).added)
        drive.touch(a, 6, "3")
        lib.delete(listOf(lib.state.value.docs.first { it.name == "Relevé novembre" }.id))
        val z = sync.run(drive, prepare)
        assertTrue(z.added == 0 && z.updated == 0)
        assertEquals(1, lib.state.value.docs.size)
    }
}
