package dev.pointbridge.remote.net

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Claude mode (REMOTE.md): what the snapshot says, and the folder picker's own arithmetic. */
class SessionsTest {
    private val claudeState = """
        {"instance":"i1","mode":"claude","caps":["stopModes","limits","questions","claudeMode"],
         "project":{"name":"pointbridge","path":"/home/me/pointbridge"},
         "run":{"busy":true,"status":"Working","startedAt":10},
         "settings":{"theme":"pointbridge-dark","nativeDefault":true},
         "team":{"rootId":"b1","agents":[{"id":"s1","name":"Claude","provider":"claude","native":true}],"bubbles":[]},
         "sessions":[
           {"id":"s1","name":"Claude","dir":"","folder":"/home/me/pointbridge","model":"","effort":"","args":"",
            "createdAt":100,"status":"Working","doing":"Reading src/Team.java"},
           {"id":"s2","name":"Docs","dir":"/home/me/notes","folder":"/home/me/notes","model":"opus","effort":"high",
            "args":"--dangerously-skip-permissions","createdAt":200,"status":null,"doing":null},
           {"id":"","name":"broken"}],
         "chats":[]}
    """.trimIndent()

    private val snap = Parse.snapshot(JSONObject(claudeState))

    @Test
    fun readsModeAndSessions() {
        assertEquals("claude", snap.mode)
        assertTrue(snap.claudeMode)
        assertTrue(snap.modeCapable)
        // The id-less row is dropped rather than opening a chat key of "agent:".
        assertEquals(listOf("s1", "s2"), snap.sessions.map { it.id })
        val first = snap.sessions.first()
        assertEquals("Claude", first.name)
        assertEquals("/home/me/pointbridge", first.folder)
        assertTrue(first.followsProject)
        assertTrue(first.busy)
        assertEquals("Reading src/Team.java", first.doing)
        assertEquals("agent:s1", first.chatKey)
        val second = snap.session("s2")!!
        assertFalse(second.followsProject)
        assertFalse(second.busy)
        assertEquals("opus", second.model)
        assertEquals("high", second.effort)
        assertEquals("--dangerously-skip-permissions", second.args)
        assertEquals(200L, second.createdAt)
    }

    @Test
    fun anOlderDesktopIsATeam() {
        val old = Parse.snapshot(JSONObject("""{"instance":"i1","project":{"name":"p","path":"/p"},"run":{},"settings":{},"team":{},"chats":[]}"""))
        assertEquals("team", old.mode)
        assertFalse(old.claudeMode)
        assertFalse(old.modeCapable)
        assertTrue(old.sessions.isEmpty())
        // A desktop that knows sessions but not modes still means Team.
        val noCap = Parse.snapshot(JSONObject("""{"instance":"i1","caps":["stopModes"],"project":{},"run":{},"settings":{},"team":{},"chats":[],"sessions":[{"id":"s1","name":"Claude"}]}"""))
        assertFalse(noCap.modeCapable)
        assertEquals(1, noCap.sessions.size)
    }

    @Test
    fun newSessionAnswersAPlainStringId() {
        val made = Parse.result(JSONObject("""{"ok":true,"message":"Started Claude","data":"0b1e2f"}"""))
        assertEquals("0b1e2f", made.text)
        assertNull(made.data)
        // An object stays an object, and a blank or missing one never becomes a chat key.
        val obj = Parse.result(JSONObject("""{"ok":true,"data":{"id":"x"}}"""))
        assertNull(obj.text)
        assertEquals("x", obj.data!!.optString("id"))
        assertNull(Parse.result(JSONObject("""{"ok":true}""")).text)
        assertNull(Parse.result(JSONObject("""{"ok":true,"data":""}""")).text)
        val refused = Parse.result(JSONObject("""{"ok":false,"error":"This project isn't in Claude mode."}"""))
        assertFalse(refused.ok)
        assertEquals("This project isn't in Claude mode.", refused.error)
    }

    @Test
    fun readsAFolderListing() {
        val folders = Parse.folders(JSONObject("""
            {"path":"/home/me/Projects","parent":"/home/me","project":"/home/me/pointbridge","home":"/home/me",
             "entries":[{"name":"pointbridge","path":"/home/me/Projects/pointbridge"},{"name":"nothing"}]}
        """.trimIndent()))
        assertEquals("/home/me/Projects", folders.path)
        assertEquals("/home/me", folders.parent)
        assertEquals("/home/me", folders.home)
        assertEquals("/home/me/pointbridge", folders.project)
        // A path-less entry is nothing to walk into.
        assertEquals(listOf("pointbridge"), folders.entries.map { it.name })
        val root = Parse.folders(JSONObject("""{"path":"/","entries":[]}"""))
        assertNull(root.parent)
        assertNull(root.home)
    }

    @Test
    fun ordersRunningSessionsFirst() {
        val stopped = { id: String, at: Long -> ClaudeSession(id, id, "", "/p", "", "", "", at, null, null) }
        val running = ClaudeSession("b", "b", "", "/p", "", "", "", 1, null, null, terminal = "3", running = true)
        val order = Sessions.ordered(listOf(stopped("old", 1), stopped("new", 9), running))
        assertEquals(listOf("b", "new", "old"), order.map { it.id })
    }

    @Test
    fun shortensPathsAgainstHome() {
        assertEquals("~", Sessions.short("/home/me", "/home/me"))
        assertEquals("~/Projects/x", Sessions.short("/home/me/Projects/x", "/home/me"))
        assertEquals("/etc/nginx", Sessions.short("/etc/nginx", "/home/me"))
        // A home that only looks like a prefix isn't one.
        assertEquals("/home/meta/x", Sessions.short("/home/meta/x", "/home/me"))
        assertEquals("/home/me/x", Sessions.short("/home/me/x", null))
        assertEquals("/a/b", Sessions.short("/a/b/", null))
    }

    @Test
    fun walksTheTrail() {
        assertEquals(listOf("~" to "/home/me", "a" to "/home/me/a", "b" to "/home/me/a/b"),
            Sessions.crumbs("/home/me/a/b", "/home/me").map { it.name to it.path })
        assertEquals(listOf("~" to "/home/me"), Sessions.crumbs("/home/me", "/home/me").map { it.name to it.path })
        assertEquals(listOf("/" to "/", "etc" to "/etc"), Sessions.crumbs("/etc", "/home/me").map { it.name to it.path })
        assertEquals(listOf("/" to "/"), Sessions.crumbs("/", null).map { it.name to it.path })
        assertTrue(Sessions.crumbs("not a path", null).isEmpty())
    }

    @Test
    fun longFoldersKeepTheirEnd() {
        // Short enough to read whole.
        assertEquals("~/notes", Sessions.trail("/home/me/notes", "/home/me"))
        assertEquals("/etc/nginx", Sessions.trail("/etc/nginx", "/home/me"))
        // Too long: the middle goes, never the end, which is the folder being named.
        assertEquals("~/…/pointbridge/android", Sessions.trail("/home/me/Projects/pointbridge/pointbridge/android", "/home/me"))
        assertEquals("/…/services/current", Sessions.trail("/var/lib/something/services/current", "/home/me"))
        // Nothing to leave out, however long.
        assertEquals("/averyveryverylongsinglefoldername", Sessions.trail("/averyveryverylongsinglefoldername", null))
    }

    @Test
    fun parentAndLeaf() {
        assertEquals("/home/me", Sessions.parentOf("/home/me/a"))
        assertEquals("/", Sessions.parentOf("/home"))
        assertNull(Sessions.parentOf("/"))
        assertEquals("a", Sessions.leaf("/home/me/a"))
        assertEquals("/", Sessions.leaf("/"))
    }

    @Test
    fun typeAheadPutsPrefixesFirst() {
        val entries = listOf(Folder("android", "/p/android"), Folder("src", "/p/src"), Folder("assets", "/p/assets"), Folder("sandbox", "/p/sandbox"))
        assertEquals(listOf("src", "sandbox", "assets"), Sessions.filter(entries, "s").map { it.name })
        assertEquals(4, Sessions.filter(entries, "  ").size)
        // Typing a path searches on the last part only; "sandbox" holds "and" too, and comes after the prefix match.
        assertEquals(listOf("android", "sandbox"), Sessions.filter(entries, "/home/me/and").map { it.name })
        assertTrue(Sessions.filter(entries, "zzz").isEmpty())
    }

    @Test
    fun resolvesWhatWasTyped() {
        assertEquals("/home/me/Projects", Sessions.resolve("~/Projects", "/tmp", "/home/me"))
        assertEquals("/home/me", Sessions.resolve("~", "/tmp", "/home/me"))
        assertEquals("/etc/nginx", Sessions.resolve("/etc/nginx/", "/tmp", "/home/me"))
        assertEquals("/tmp/work", Sessions.resolve("work", "/tmp", "/home/me"))
        assertEquals("/tmp/a/b", Sessions.resolve(" a/b ", "/tmp", null))
        // Walking up, and out of nowhere.
        assertEquals("/home", Sessions.resolve("../..", "/home/me/a", null))
        assertEquals("/", Sessions.resolve("../../../..", "/home/me", null))
        assertNull(Sessions.resolve("", "/tmp", null))
        assertNull(Sessions.resolve("~/x", "/tmp", null))
        assertNull(Sessions.resolve("x", "relative", null))
    }

    @Test
    fun remembersFoldersNewestFirst() {
        var recents = Sessions.remember(emptyList(), "/home/me/a")
        recents = Sessions.remember(recents, "/home/me/b")
        recents = Sessions.remember(recents, "/home/me/a/")
        assertEquals(listOf("/home/me/a", "/home/me/b"), recents)
        val many = (1..9).fold(emptyList<String>()) { acc, i -> Sessions.remember(acc, "/f$i") }
        assertEquals(Sessions.RECENTS, many.size)
        assertEquals("/f9", many.first())
        // Nothing usable leaves the list alone.
        assertEquals(many, Sessions.remember(many, "nonsense"))
    }

    @Test
    fun rowsSayWhatTheCliDecides() {
        val follows = ClaudeSession("s1", "Claude", "", "/home/me/pointbridge", "", "", "", 1, null, null)
        assertEquals(Sessions.CLI_DEFAULT, Sessions.modelLabel(follows.model))
        assertEquals("opus", Sessions.modelLabel(" opus "))
        assertEquals("~/pointbridge", Sessions.folderLabel(follows, "/home/me"))
        // A session with no command of its own runs Claude Code itself; the row says so rather than naming a model.
        assertEquals("${Sessions.DEFAULT_COMMAND}   follows the project", Sessions.detail(follows))
        assertEquals("~/pointbridge   ${Sessions.DEFAULT_COMMAND}   follows the project", Sessions.subtitle(follows, "/home/me"))
        val deep = follows.copy(dir = "/home/me/Projects/pointbridge/pointbridge/android", folder = "/home/me/Projects/pointbridge/pointbridge/android")
        assertEquals("~/…/pointbridge/android", Sessions.folderLabel(deep, "/home/me"))
        assertEquals(Sessions.DEFAULT_COMMAND, Sessions.detail(deep))
        val picked = ClaudeSession("s2", "Docs", "/home/me/notes", "/home/me/notes", "opus", "", "", 1, null, null,
            command = "claude --resume 3f9c", terminal = "4", running = true)
        assertEquals("~/notes", Sessions.folderLabel(picked, "/home/me"))
        assertEquals("claude --resume 3f9c", Sessions.detail(picked))
        assertEquals("~/notes   claude --resume 3f9c", Sessions.subtitle(picked, "/home/me"))
        assertEquals("running", Sessions.stateLine(picked))
        assertEquals("not running", Sessions.stateLine(picked.copy(running = false)))
    }
}
