package com.wisetv.mobile.data

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The WiseTV backup file: playlists, favorites, hidden groups and channels, series rules and settings,
 * as JSON. The same format on Fire TV, Windows (`backupfile.js`) and the phone, so a file saved on one
 * can be restored on another. This file is the same in the Fire TV and phone apps: keep them in step.
 *
 * Logins (usernames, passwords, M3U links, guide links, the network folder) are only in the file when a
 * backup password was chosen, and then locked with it (PBKDF2-SHA256, AES-256-GCM). Everything else is
 * readable, so nothing that could hold a login may be written outside [Login] and [Network]. That is
 * why M3U channels are listed by name: their addresses often contain the login.
 */
object BackupFile {
    const val FORMAT = 1
    const val MAX_BYTES = 8 * 1024 * 1024
    private const val ITERATIONS = 200_000
    private const val MAX_ITERATIONS = 2_000_000

    /** A problem to show as it is. */
    open class Problem(message: String) : Exception(message)
    class WrongPassword : Problem("That isn't the password this backup was saved with.")

    /** A channel or title: by the provider's id when it has one that isn't an address, and by name. */
    data class Item(val id: String?, val name: String, val group: String, /** Which one, when several share the name and group. */ val nth: Int = 0)
    data class Title(val kind: String, val id: String?, val name: String, val group: String, val addedAt: Long)
    data class Rule(
        val title: String, val epgKey: String?, val channelName: String?, val skipRepeats: Boolean,
        val keepLast: Int, val padBefore: Int, val padAfter: Int, val enabled: Boolean,
    )

    /** What is only saved locked. [url] is the M3U link (an Xtream playlist has its address in the open). */
    data class Login(val username: String = "", val password: String = "", val url: String = "", val epgUrl: String = "", val userAgent: String = "")
    data class Network(val address: String, val user: String, val password: String)

    data class Playlist(
        val name: String,
        /** "xtream" or "m3u". */
        val type: String,
        /** Xtream: the server's address. M3U: only the name of the website, to tell playlists apart. */
        val address: String,
        /** The link of one of the free playlists WiseTV offers (no login in it). */
        val publicLink: String? = null,
        val active: Boolean = false,
        val epgShiftMinutes: Int = 0,
        /** Group ids that are switched off, by kind ("live", "movie", "series"). */
        val hiddenGroups: Map<String, List<String>> = emptyMap(),
        /** In the order they're shown. */
        val favorites: List<Item> = emptyList(),
        val hiddenChannels: List<Item> = emptyList(),
        val titles: List<Title> = emptyList(),
        /** null: made on a device that doesn't record. */
        val rules: List<Rule>? = null,
        val login: Login? = null,
    ) {
        val link: String? get() = publicLink ?: login?.url?.ifBlank { null }

        /** Can it be added without asking for anything? */
        val complete: Boolean get() = if (type == XTREAM) login != null && login.username.isNotBlank() else link != null
    }

    data class Backup(
        /** "Fire TV", "Windows" or "Phone". */
        val device: String,
        val appVersion: String,
        val created: Long,
        /** Settings that make sense on every device. */
        val shared: Map<String, String> = emptyMap(),
        /** Settings only used again on the same kind of device. */
        val own: Map<String, String> = emptyMap(),
        val playlists: List<Playlist> = emptyList(),
        val network: Network? = null,
        /** The locked part, until [unlock] has opened it. */
        val locked: Locked? = null,
    ) {
        val favoriteCount get() = playlists.sumOf { it.favorites.size + it.titles.size }
        val ruleCount get() = playlists.sumOf { it.rules?.size ?: 0 }
    }

    fun count(n: Int, what: String) = "$n $what${if (n == 1) "" else "s"}"

    /** What's in a backup, in one line: "2 playlists, 14 favorites, 3 series rules". */
    fun contents(b: Backup): String = listOfNotNull(
        count(b.playlists.size, "playlist"),
        count(b.favoriteCount, "favorite"),
        count(b.ruleCount, "series rule").takeIf { b.ruleCount > 0 },
    ).joinToString(", ")

    class Locked(val iterations: Int, val salt: ByteArray, val iv: ByteArray, val data: ByteArray)

    const val XTREAM = "xtream"
    const val M3U = "m3u"

    // ------------------------------------------------------------------------ writing

    /** The file's text. Logins are locked with [password], or left out when it's blank. */
    fun write(b: Backup, password: String?, random: SecureRandom = SecureRandom()): String {
        val o = JsonObject()
        o.addProperty("wisetvBackup", FORMAT)
        o.addProperty("device", b.device)
        o.addProperty("appVersion", b.appVersion)
        o.addProperty("created", b.created)
        o.add("settings", JsonObject().apply {
            add("shared", strings(b.shared))
            add("own", strings(b.own))
        })
        o.add("playlists", JsonArray().apply { b.playlists.forEach { add(playlistJson(it)) } })
        if (!password.isNullOrBlank()) o.add("logins", lock(loginsJson(b).toString(), password, random))
        return o.toString()
    }

    private fun strings(m: Map<String, String>) = JsonObject().apply { m.forEach { (k, v) -> addProperty(k, v) } }

    private fun playlistJson(p: Playlist) = JsonObject().apply {
        addProperty("name", p.name)
        addProperty("type", p.type)
        addProperty("address", p.address)
        p.publicLink?.let { addProperty("publicLink", it) }
        if (p.active) addProperty("active", true)
        if (p.epgShiftMinutes != 0) addProperty("epgShiftMinutes", p.epgShiftMinutes)
        add("hiddenGroups", JsonObject().apply {
            p.hiddenGroups.forEach { (kind, ids) -> add(kind, JsonArray().apply { ids.forEach { add(it) } }) }
        })
        add("favorites", JsonArray().apply { p.favorites.forEach { add(itemJson(it)) } })
        add("hiddenChannels", JsonArray().apply { p.hiddenChannels.forEach { add(itemJson(it)) } })
        add("titles", JsonArray().apply {
            p.titles.forEach { t ->
                add(JsonObject().apply {
                    addProperty("kind", t.kind)
                    t.id?.let { addProperty("id", it) }
                    addProperty("name", t.name)
                    addProperty("group", t.group)
                    addProperty("addedAt", t.addedAt)
                })
            }
        })
        p.rules?.let { rules ->
            add("rules", JsonArray().apply {
                rules.forEach { r ->
                    add(JsonObject().apply {
                        addProperty("title", r.title)
                        r.epgKey?.let { addProperty("epgKey", it) }
                        r.channelName?.let { addProperty("channelName", it) }
                        addProperty("skipRepeats", r.skipRepeats)
                        addProperty("keepLast", r.keepLast)
                        addProperty("padBefore", r.padBefore)
                        addProperty("padAfter", r.padAfter)
                        addProperty("enabled", r.enabled)
                    })
                }
            })
        }
    }

    private fun itemJson(i: Item) = JsonObject().apply {
        i.id?.let { addProperty("id", it) }
        addProperty("name", i.name)
        addProperty("group", i.group)
        if (i.nth > 0) addProperty("nth", i.nth)
    }

    private fun loginsJson(b: Backup) = JsonObject().apply {
        add("playlists", JsonArray().apply {
            b.playlists.forEach { p ->
                val l = p.login ?: Login()
                add(JsonObject().apply {
                    addProperty("username", l.username)
                    addProperty("password", l.password)
                    addProperty("url", l.url)
                    addProperty("epgUrl", l.epgUrl)
                    addProperty("userAgent", l.userAgent)
                })
            }
        })
        b.network?.let { n ->
            add("network", JsonObject().apply {
                addProperty("address", n.address)
                addProperty("user", n.user)
                addProperty("password", n.password)
            })
        }
    }

    // ------------------------------------------------------------------------ reading

    /** Reads a backup file. Throws [Problem] with a message to show when it isn't one WiseTV can use. */
    fun read(text: String): Backup {
        val notOne = "That isn't a WiseTV backup file."
        val o = try {
            JsonParser.parseString(text.trimStart('\uFEFF')).asJsonObject
        } catch (e: Exception) {
            throw Problem(notOne)
        }
        val format = o.int("wisetvBackup") ?: throw Problem(notOne)
        if (format > FORMAT) throw Problem("This backup was made by a newer version of WiseTV. Update WiseTV on this device, then try again.")
        try {
            val settings = o.obj("settings")
            return Backup(
                device = o.str("device").orEmpty(),
                appVersion = o.str("appVersion").orEmpty(),
                created = o.long("created") ?: 0,
                shared = stringMap(settings?.obj("shared")),
                own = stringMap(settings?.obj("own")),
                playlists = o.list("playlists").map { readPlaylist(it.asJsonObject) },
                locked = o.obj("logins")?.let { readLocked(it) },
            )
        } catch (e: Problem) {
            throw e
        } catch (e: Exception) {
            throw Problem("This backup file is damaged and can't be read.")
        }
    }

    private fun readPlaylist(o: JsonObject) = Playlist(
        name = o.str("name").orEmpty(),
        type = if (o.str("type") == M3U) M3U else XTREAM,
        address = o.str("address").orEmpty(),
        publicLink = o.str("publicLink"),
        active = o.bool("active") ?: false,
        epgShiftMinutes = (o.int("epgShiftMinutes") ?: 0).coerceIn(-720, 720),
        hiddenGroups = o.obj("hiddenGroups")?.entrySet()?.associate { (k, v) -> k to v.asJsonArray.map { it.asString } }.orEmpty(),
        favorites = o.list("favorites").map { readItem(it.asJsonObject) },
        hiddenChannels = o.list("hiddenChannels").map { readItem(it.asJsonObject) },
        titles = o.list("titles").map { e ->
            val t = e.asJsonObject
            Title(t.str("kind").orEmpty(), t.str("id"), t.str("name").orEmpty(), t.str("group").orEmpty(), t.long("addedAt") ?: 0)
        }.filter { it.kind == "movie" || it.kind == "series" },
        rules = if (!o.has("rules")) null else o.list("rules").map { e ->
            val r = e.asJsonObject
            Rule(
                title = r.str("title").orEmpty(),
                epgKey = r.str("epgKey"),
                channelName = r.str("channelName"),
                skipRepeats = r.bool("skipRepeats") ?: true,
                keepLast = (r.int("keepLast") ?: 5).coerceIn(0, 1000),
                padBefore = (r.int("padBefore") ?: 1).coerceIn(0, 120),
                padAfter = (r.int("padAfter") ?: 5).coerceIn(0, 120),
                enabled = r.bool("enabled") ?: true,
            )
        }.filter { it.title.isNotBlank() },
    )

    private fun readItem(o: JsonObject) = Item(o.str("id"), o.str("name").orEmpty(), o.str("group").orEmpty(), o.int("nth") ?: 0)

    private fun readLocked(o: JsonObject): Locked {
        if (o.str("lock") != LOCK) throw Problem("This backup was made by a newer version of WiseTV. Update WiseTV on this device, then try again.")
        val iterations = o.int("iterations") ?: 0
        if (iterations !in 1..MAX_ITERATIONS) throw Problem("This backup file is damaged and can't be read.")
        return Locked(iterations, unhex(o.str("salt")!!), unhex(o.str("iv")!!), unhex(o.str("data")!!))
    }

    private fun JsonObject.value(k: String): JsonElement? = get(k)?.takeIf { !it.isJsonNull }
    private fun JsonObject.str(k: String): String? = value(k)?.asString
    private fun JsonObject.int(k: String): Int? = runCatching { value(k)?.asInt }.getOrNull()
    private fun JsonObject.long(k: String): Long? = runCatching { value(k)?.asLong }.getOrNull()
    private fun JsonObject.bool(k: String): Boolean? = value(k)?.asBoolean
    private fun JsonObject.obj(k: String): JsonObject? = value(k)?.asJsonObject
    private fun JsonObject.list(k: String): List<JsonElement> = value(k)?.asJsonArray?.toList().orEmpty()
    private fun stringMap(o: JsonObject?): Map<String, String> = o?.entrySet()?.associate { (k, v) -> k to v.asString }.orEmpty()

    // ------------------------------------------------------------------------ the locked part

    private const val LOCK = "PBKDF2-SHA256/AES-256-GCM"

    private fun lock(text: String, password: String, random: SecureRandom): JsonObject {
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key(password, salt, ITERATIONS), GCMParameterSpec(128, iv))
        val data = c.doFinal(text.toByteArray(Charsets.UTF_8))
        return JsonObject().apply {
            addProperty("lock", LOCK)
            addProperty("iterations", ITERATIONS)
            addProperty("salt", hex(salt))
            addProperty("iv", hex(iv))
            addProperty("data", hex(data))
        }
    }

    /** Opens the locked part and puts each login with its playlist. Takes a second or two on a Fire Stick. */
    fun unlock(b: Backup, password: String): Backup {
        val l = b.locked ?: return b
        val text = try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(password, l.salt, l.iterations), GCMParameterSpec(128, l.iv))
            String(c.doFinal(l.data), Charsets.UTF_8)
        } catch (e: GeneralSecurityException) {
            throw WrongPassword()
        }
        val o = JsonParser.parseString(text).asJsonObject
        val logins = o.list("playlists").map { e ->
            val p = e.asJsonObject
            Login(p.str("username").orEmpty(), p.str("password").orEmpty(), p.str("url").orEmpty(), p.str("epgUrl").orEmpty(), p.str("userAgent").orEmpty())
        }
        return b.copy(
            playlists = b.playlists.mapIndexed { i, p -> p.copy(login = logins.getOrNull(i)) },
            network = o.obj("network")?.let { Network(it.str("address").orEmpty(), it.str("user").orEmpty(), it.str("password").orEmpty()) },
            locked = null,
        )
    }

    /** PBKDF2 with HMAC-SHA256, written out because Android before 8 (older Fire TVs) doesn't have it. */
    private fun key(password: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(Normalizer.normalize(password.trim(), Normalizer.Form.NFC).toByteArray(Charsets.UTF_8), "HmacSHA256"))
        mac.update(salt)
        val u = mac.doFinal(byteArrayOf(0, 0, 0, 1))
        val out = u.copyOf()
        repeat(iterations - 1) {
            mac.update(u)
            mac.doFinal(u, 0)
            for (i in out.indices) out[i] = (out[i].toInt() xor u[i].toInt()).toByte()
        }
        return SecretKeySpec(out, "AES")
    }

    private fun hex(b: ByteArray): String = buildString(b.size * 2) { b.forEach { append("%02x".format(it)) } }
    private fun unhex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    // ------------------------------------------------------------------------ matching

    /** A playlist already on this device. */
    data class Known(val id: Long, val name: String, val type: String, val url: String, val username: String)

    /** The playlist on this device that [p] is a backup of, if it's here. */
    fun sameAs(p: Playlist, here: List<Known>): Known? {
        val ofType = here.filter { it.type == p.type }
        if (p.type == XTREAM) {
            val sameServer = ofType.filter { place(server(it.url)) == place(p.address) }
            val user = p.login?.username?.ifBlank { null }
            return if (user != null) sameServer.firstOrNull { it.username == user }
            else sameServer.firstOrNull { it.name == p.name } ?: sameServer.singleOrNull()
        }
        val link = p.link
        return if (link != null) ofType.firstOrNull { it.url == link }
        else ofType.firstOrNull { it.name == p.name && site(it.url) == p.address }
    }

    private fun place(url: String) = url.trim().lowercase().removePrefix("http://").removePrefix("https://").trimEnd('/')

    /** The website an M3U link is on, without the rest of the link (which can hold a login). */
    fun site(url: String): String = runCatching { java.net.URI(url.trim()).host }.getOrNull()?.lowercase().orEmpty()

    /** An Xtream server's address as it may be saved in the open: without a login someone put in front of it. */
    fun server(url: String): String = url.replace(Regex("//[^/@]*@"), "//")

    /** Lists [chosen] (a subset of [all], which is in the playlist's own order) the way the file does. */
    fun <T> items(all: List<T>, chosen: List<T>, id: (T) -> String?, name: (T) -> String, group: (T) -> String): List<Item> {
        val wanted = chosen.map { name(it) to group(it) }.toHashSet()
        val seen = HashMap<Pair<String, String>, ArrayList<T>>()
        for (c in all) {
            val k = name(c) to group(c)
            if (k in wanted) seen.getOrPut(k) { ArrayList() } += c
        }
        return chosen.map { c ->
            Item(id(c), name(c), group(c), (seen[name(c) to group(c)]?.indexOf(c) ?: 0).coerceAtLeast(0))
        }
    }

    /**
     * Finds each of [items] in a playlist's current list: by the provider's id, or else the same name
     * in the same group, or else just the same name. null where it isn't there anymore.
     */
    fun <T : Any> find(items: List<Item>, all: List<T>, id: (T) -> String?, name: (T) -> String, group: (T) -> String): List<T?> {
        if (items.isEmpty()) return emptyList()
        val ids = items.mapNotNull { it.id }.toHashSet()
        val names = items.map { it.name }.toHashSet()
        val byId = HashMap<String, T>()
        val byName = HashMap<String, ArrayList<T>>()
        for (c in all) {
            id(c)?.let { if (it in ids && it !in byId) byId[it] = c }
            if (name(c) in names) byName.getOrPut(name(c)) { ArrayList() } += c
        }
        val used = HashSet<T>()
        return items.map { i ->
            val same = byName[i.name].orEmpty()
            val inGroup = same.filter { group(it) == i.group }
            val hit = i.id?.let { byId[it] } ?: inGroup.getOrNull(i.nth) ?: inGroup.firstOrNull { it !in used } ?: same.firstOrNull { it !in used }
            hit?.takeIf { used.add(it) }
        }
    }
}
