package dev.pointbridge.remote.net

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JobsTest {
    private fun msg(seq: Long, author: String, at: Long, kind: String = "TEXT") = Message(seq, author, author, kind, at, "m$seq")
    private fun job(key: String, startedAt: Long, working: List<String> = emptyList(), queued: List<String> = emptyList(), id: String = "j1") =
        Job(id, key, "Tidy up", false, startedAt, working, queued)
    private fun turn(key: String, agent: String, startedAt: Long) = ProcessSummary("p-$agent-$startedAt", agent, key, "chat", "", startedAt, 0, "running", 0, 0, true)

    @Test
    fun parsesJobsAndConcurrency() {
        val snap = Parse.snapshot(JSONObject("""{"run":{"busy":true,"status":"Running 2 jobs","startedAt":10,"isolated":false,
            "jobs":[{"id":"j3","key":"agent:ui","title":"Round the corners","team":false,"startedAt":100,"working":["ui"],"queued":[]},
                    {"id":"j4","key":"bubble:b1","title":"Settings page","team":true,"startedAt":200,"working":[],"queued":["lead"]}]},
            "team":{"agents":[{"id":"lead","name":"Lead","routes":true},{"id":"ui","name":"UI"}],"bubbles":[{"id":"b1","members":["lead","ui"],"parents":[]}]}}"""))
        assertTrue(snap.run.concurrent)
        assertEquals(listOf("j3", "j4"), snap.run.jobs.map { it.id })
        assertFalse(snap.run.jobs[0].waiting)
        assertTrue(snap.run.jobs[1].waiting)
        assertTrue(snap.run.jobs[1].team)
        assertTrue(snap.team.agent("lead")!!.routes)
        assertFalse(snap.team.agent("ui")!!.routes)
        assertTrue(snap.team.routerSeat("lead"))
        assertFalse(snap.team.routerSeat("ui"))
        assertTrue(Jobs.working(snap.run.jobs, "ui"))
        assertTrue(Jobs.queued(snap.run.jobs, "lead"))
        assertFalse(Jobs.working(snap.run.jobs, "lead"))
    }

    @Test
    fun olderDesktopHasNoJobs() {
        val snap = Parse.snapshot(JSONObject("""{"run":{"busy":true,"status":"Running","startedAt":10}}"""))
        assertFalse(snap.run.concurrent)
        assertTrue(snap.run.jobs.isEmpty())
    }

    @Test
    fun chatBusyFromJobsOrTurns() {
        val jobs = listOf(job("bubble:b1", 100, working = listOf("lead")))
        assertTrue(Jobs.inChat(jobs, emptyList(), "bubble:b1"))
        assertFalse(Jobs.inChat(jobs, emptyList(), "agent:ui"))
        // A turn posting in another chat (a one-agent team reporting up) counts there too.
        assertTrue(Jobs.inChat(jobs, listOf(turn("agent:ui", "ui", 150)), "agent:ui"))
    }

    @Test
    fun waitingJobMarksMessagesUntilTheTurnStarts() {
        val key = "agent:ui"
        val messages = listOf(msg(0, "ui", 10), msg(1, "user", 1000), msg(2, "system", 1001, "SYSTEM"), msg(3, "user", 1500))
        val waiting = listOf(job(key, 1000, queued = listOf("ui")))
        // Both follow-ups wait; the system note about the busy agent doesn't count as an answer.
        assertEquals(setOf(1L, 3L), Jobs.queuedMessages(messages, waiting, emptyList(), key, null, 0))
        // The agent's turn starts after them: picked up.
        val running = listOf(job(key, 1000, working = listOf("ui")))
        assertEquals(emptySet<Long>(), Jobs.queuedMessages(messages, running, listOf(turn(key, "ui", 2000)), key, null, 0))
        // An older message from before the waiting job isn't queued.
        val old = listOf(msg(0, "user", 10), msg(1, "ui", 20), msg(2, "user", 5000))
        assertEquals(setOf(2L), Jobs.queuedMessages(old, listOf(job(key, 5000, queued = listOf("ui"))), emptyList(), key, null, 0))
    }

    @Test
    fun queuedAnswerCountsBeforeTheSnapshotCatchesUp() {
        val key = "bubble:b1"
        val messages = listOf(msg(4, "lead", 10), msg(5, "user", 900))
        val send = QueuedSend(afterSeq = 4, at = 50_000)
        assertEquals(setOf(5L), Jobs.queuedMessages(messages, emptyList(), emptyList(), key, send, 51_000))
        // Past the grace period only the snapshot decides.
        assertEquals(emptySet<Long>(), Jobs.queuedMessages(messages, emptyList(), emptyList(), key, send, 50_000 + Jobs.SEND_GRACE_MS + 1))
        // A reply after it ends the wait at once.
        val answered = messages + msg(6, "lead", 950)
        assertEquals(emptySet<Long>(), Jobs.queuedMessages(answered, emptyList(), emptyList(), key, send, 51_000))
        // A job of another chat doesn't mark anything here.
        assertEquals(emptySet<Long>(), Jobs.queuedMessages(messages, listOf(job("agent:ui", 0, queued = listOf("ui"))), emptyList(), key, null, 51_000))
    }

    @Test
    fun describesWhoWorks() {
        val names = { id: String -> mapOf("ui" to "UI", "lead" to "Lead")[id] ?: id }
        assertEquals("UI working", Jobs.who(job("k", 0, working = listOf("ui")), names))
        assertEquals("Waiting for Lead", Jobs.who(job("k", 0, queued = listOf("lead")), names))
        assertEquals("UI working  then Lead", Jobs.who(job("k", 0, working = listOf("ui"), queued = listOf("lead")), names))
    }
}
