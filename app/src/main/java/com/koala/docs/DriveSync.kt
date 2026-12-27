package com.koala.docs

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Un élément du Drive (fichier ou dossier). */
data class DFile(val id: String, val name: String, val mime: String, val modified: String) {
    val isFolder get() = mime == FOLDER
    val isPdf get() = mime == "application/pdf" || name.lowercase().endsWith(".pdf")
    /** Document Google (Docs, Sheets, Slides) : converti en PDF au téléchargement. */
    val isGoogleDoc get() = mime in GOOGLE_DOCS

    companion object {
        const val FOLDER = "application/vnd.google-apps.folder"
        val GOOGLE_DOCS = setOf(
            "application/vnd.google-apps.document",
            "application/vnd.google-apps.spreadsheet",
            "application/vnd.google-apps.presentation",
        )
    }
}

interface DriveApi {
    /** Dossier « Koaladocs » à la racine du Drive (créé s'il n'existe pas). */
    fun root(): String
    fun children(folderId: String): List<DFile>
    /** Renvoie null si Google refuse (dossier créé à la main sans droit d'écriture pour l'appli). */
    fun createFolder(name: String, parent: String): String?
    fun download(f: DFile, dst: File)
    fun email(): String?
}

/** Accès au Drive par son API web, avec le jeton obtenu à la connexion Google. */
class RestDrive(private val token: String) : DriveApi {
    private val base = "https://www.googleapis.com/drive/v3"

    private fun open(url: String, method: String = "GET", body: String? = null): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 20_000; c.readTimeout = 60_000
        c.setRequestProperty("Authorization", "Bearer $token")
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        if (c.responseCode >= 400) {
            val err = runCatching { c.errorStream?.bufferedReader()?.readText() }.getOrNull().orEmpty()
            throw DriveError(c.responseCode, err.take(300))
        }
        return c
    }

    private fun json(url: String, method: String = "GET", body: String? = null) =
        JSONObject(open(url, method, body).inputStream.bufferedReader().use { it.readText() })

    private fun q(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun list(query: String): List<DFile> {
        val out = ArrayList<DFile>()
        var page: String? = null
        do {
            val o = json("$base/files?q=${q(query)}&spaces=drive&pageSize=1000&fields=${q("nextPageToken,files(id,name,mimeType,modifiedTime)")}" +
                (page?.let { "&pageToken=${q(it)}" } ?: ""))
            val a = o.optJSONArray("files") ?: JSONArray()
            for (i in 0 until a.length()) a.getJSONObject(i).let {
                out += DFile(it.getString("id"), it.getString("name"), it.getString("mimeType"), it.optString("modifiedTime"))
            }
            page = o.optString("nextPageToken").ifEmpty { null }
        } while (page != null)
        return out
    }

    override fun root(): String {
        list("name = 'Koaladocs' and mimeType = '${DFile.FOLDER}' and 'root' in parents and trashed = false")
            .firstOrNull()?.let { return it.id }
        return createFolder("Koaladocs", "root") ?: throw IOException("Impossible de créer le dossier Koaladocs")
    }

    override fun children(folderId: String) = list("'$folderId' in parents and trashed = false")

    override fun createFolder(name: String, parent: String): String? = try {
        val body = JSONObject().put("name", name).put("mimeType", DFile.FOLDER).put("parents", JSONArray().put(parent)).toString()
        json("$base/files?fields=id", "POST", body).getString("id")
    } catch (e: DriveError) {
        if (e.code == 403 || e.code == 404) null else throw e
    }

    override fun download(f: DFile, dst: File) {
        val url = if (f.isGoogleDoc) "$base/files/${f.id}/export?mimeType=application%2Fpdf" else "$base/files/${f.id}?alt=media"
        open(url).inputStream.use { i -> dst.outputStream().use { o -> i.copyTo(o) } }
    }

    override fun email(): String? = runCatching { json("$base/about?fields=user(emailAddress)").getJSONObject("user").getString("emailAddress") }.getOrNull()
}

class DriveError(val code: Int, msg: String) : IOException("Drive $code $msg")

/**
 * Synchronisation Drive → appli. Le Drive a un dossier « Koaladocs » avec un sous-dossier par dossier de l'appli.
 * Les PDF déposés (depuis le PC par exemple) arrivent dans le bon dossier ; un fichier modifié sur le Drive
 * remplace le document ; un document supprimé dans l'appli n'est pas ré-importé. Rien n'est jamais effacé du Drive.
 */
class DriveSync(private val lib: Library, private val stateFile: File, private val work: File) {
    class Report(var added: Int = 0, var updated: Int = 0, var failed: Int = 0, val newDocs: MutableList<String> = ArrayList())

    private class Rec(val mod: String, val docId: String?)

    private fun load(): Pair<MutableMap<String, Rec>, String?> {
        val o = runCatching { JSONObject(stateFile.readText()) }.getOrNull() ?: return HashMap<String, Rec>() to null
        val f = o.optJSONObject("files") ?: JSONObject()
        val m = HashMap<String, Rec>()
        f.keys().forEach { k -> f.getJSONObject(k).let { m[k] = Rec(it.optString("mod"), it.optString("doc").ifEmpty { null }) } }
        return m to o.optString("root").ifEmpty { null }
    }

    private fun save(m: Map<String, Rec>, root: String) {
        val f = JSONObject()
        m.forEach { (k, r) -> f.put(k, JSONObject().put("mod", r.mod).put("doc", r.docId ?: "")) }
        val tmp = File(stateFile.path + ".tmp")
        tmp.writeText(JSONObject().put("root", root).put("files", f).toString())
        if (!tmp.renameTo(stateFile)) { stateFile.writeText(tmp.readText()); tmp.delete() }
    }

    fun forget() { stateFile.delete() }

    /** `prepare` vérifie un PDF téléchargé (et enlève sa protection) : renvoie le fichier prêt et son nombre de pages. */
    suspend fun run(api: DriveApi, prepare: suspend (File, String) -> Pair<File, Int>?): Report {
        val rep = Report()
        val (recs, _) = load()
        val root = api.root()
        val inRoot = api.children(root)

        // Dossiers : un sous-dossier Drive par dossier de l'appli, et inversement
        val driveFolders = inRoot.filter { it.isFolder }.toMutableList()
        val byName = driveFolders.associateBy { norm(it.name) }.toMutableMap()
        for (f in lib.state.value.folders) {
            if (norm(f.name) !in byName) api.createFolder(f.name, root)?.let { id ->
                val d = DFile(id, f.name, DFile.FOLDER, ""); driveFolders += d; byName[norm(f.name)] = d
            }
        }
        val target = HashMap<String, String?>() // dossier Drive → dossier de l'appli
        for (d in driveFolders) {
            val app = lib.state.value.folders.firstOrNull { norm(it.name) == norm(d.name) }
                ?: lib.addFolder(d.name.take(30), FolderColors[lib.state.value.folders.size % FolderColors.size])
            target[d.id] = app.id
        }

        // Fichiers : à la racine → « Non classés », dans un sous-dossier → ce dossier
        val files = inRoot.filter { !it.isFolder }.map { it to null as String? } +
            driveFolders.flatMap { d -> api.children(d.id).filter { !it.isFolder }.map { it to target[d.id] } }

        work.mkdirs()
        for ((f, folder) in files) {
            if (!f.isPdf && !f.isGoogleDoc) continue
            val rec = recs[f.id]
            if (rec != null && rec.mod == f.modified) continue
            if (rec != null && (rec.docId == null || lib.doc(rec.docId) == null)) {
                // supprimé dans l'appli : on ne le ré-importe pas
                recs[f.id] = Rec(f.modified, null); continue
            }
            try {
                val tmp = File.createTempFile("drive", ".pdf", work)
                api.download(f, tmp)
                val name = Library.cleanName(f.name)
                val ready = prepare(tmp, name)
                if (ready == null) { tmp.delete(); rep.failed++; continue }
                val (file, pages) = ready
                if (rec?.docId != null) {
                    lib.replace(rec.docId, file, pages)
                    recs[f.id] = Rec(f.modified, rec.docId); rep.updated++
                } else {
                    val d = Recognize.suggest(lib, file, name, folder).let { lib.add(file, it.name, it.folder, pages, it.tags) }
                    recs[f.id] = Rec(f.modified, d.id); rep.added++; rep.newDocs += d.id
                }
            } catch (e: DriveError) {
                throw e
            } catch (e: Exception) {
                rep.failed++
            }
            save(recs, root)
        }
        save(recs, root)
        return rep
    }
}
