package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.TodoHistoryEntry
import com.example.data.TodoStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TodoStoreTest {

    private lateinit var context: Context

    // Two "widgets" (the ids the launcher would give them)
    private val w1 = 101
    private val w2 = 102

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        TodoStore.init(context)
        // TodoStore is a singleton, so start every test from an empty state
        TodoStore.onWidgetDeleted(context, w1)
        TodoStore.onWidgetDeleted(context, w2)
        TodoStore.clearHistory(context)
    }

    private fun openTitles(widget: Int) = TodoStore.snapshot(context, widget).active.map { it.title }
    private fun doneTitles(widget: Int) = TodoStore.snapshot(context, widget).done.map { it.title }
    private fun idOf(widget: Int, title: String) =
        TodoStore.snapshot(context, widget).let { (it.active + it.done).first { t -> t.title == title }.id }

    private fun historyOf(title: String) = TodoStore.history.value.first { it.title == title }

    @Test
    fun `new tasks go to the top of the open list and blank ones are ignored`() {
        assertTrue(TodoStore.add(context, w1, "first"))
        assertTrue(TodoStore.add(context, w1, "  second   task  "))
        assertFalse(TodoStore.add(context, w1, "   "))

        assertEquals(listOf("second task", "first"), openTitles(w1))
        assertTrue(doneTitles(w1).isEmpty())
    }

    @Test
    fun `every widget has its own tasks`() {
        TodoStore.add(context, w1, "only on one")
        assertEquals(listOf("only on one"), openTitles(w1))
        // a freshly added second widget starts empty instead of copying the first one
        assertTrue(openTitles(w2).isEmpty())

        TodoStore.add(context, w2, "only on two")
        assertEquals(listOf("only on one"), openTitles(w1))
        assertEquals(listOf("only on two"), openTitles(w2))

        // completing finds the right widget by itself
        TodoStore.complete(context, idOf(w2, "only on two"))
        assertEquals(listOf("only on one"), openTitles(w1))
        assertTrue(openTitles(w2).isEmpty())
        assertEquals(listOf("only on two"), doneTitles(w2))
        assertTrue(doneTitles(w1).isEmpty())
    }

    @Test
    fun `completing a task moves it to the completed list`() {
        TodoStore.add(context, w1, "buy parts")
        TodoStore.add(context, w1, "solder board")

        val finished = TodoStore.complete(context, idOf(w1, "buy parts"))

        assertNotNull(finished)
        assertTrue(finished!!.completedAt > 0L)
        assertEquals(listOf("solder board"), openTitles(w1))
        assertEquals(listOf("buy parts"), doneTitles(w1))
    }

    @Test
    fun `completing the same task twice does nothing the second time`() {
        TodoStore.add(context, w1, "once")
        val id = idOf(w1, "once")

        assertNotNull(TodoStore.complete(context, id))
        assertNull(TodoStore.complete(context, id))
        assertEquals(1, TodoStore.snapshot(context, w1).done.size)
    }

    @Test
    fun `rename changes the text of open and completed tasks and ignores blank text`() {
        TodoStore.add(context, w1, "old open")
        TodoStore.add(context, w1, "old done")
        val openId = idOf(w1, "old open")
        val doneId = idOf(w1, "old done")
        TodoStore.complete(context, doneId)

        assertTrue(TodoStore.rename(context, openId, "  new   open "))
        assertTrue(TodoStore.rename(context, doneId, "new done"))
        assertFalse(TodoStore.rename(context, openId, "   "))
        assertFalse(TodoStore.rename(context, openId, "new open")) // unchanged

        assertEquals("new open", TodoStore.find(context, openId)?.title)
        assertEquals("new done", TodoStore.find(context, doneId)?.title)
        assertTrue(TodoStore.find(context, doneId)!!.completedAt > 0L)
        // the history follows the new text
        assertEquals("new open", TodoStore.history.value.first { it.id == openId }.title)
    }

    @Test
    fun `restore sends a completed task back to the open list`() {
        TodoStore.add(context, w1, "undo me")
        val id = idOf(w1, "undo me")
        TodoStore.complete(context, id)

        TodoStore.restore(context, id)

        assertEquals(listOf("undo me"), openTitles(w1))
        assertEquals(0L, TodoStore.snapshot(context, w1).active.single().completedAt)
        assertTrue(doneTitles(w1).isEmpty())
        assertEquals(TodoHistoryEntry.Status.OPEN, historyOf("undo me").status)
    }

    @Test
    fun `heading is kept per widget and blank text removes it`() {
        TodoStore.setHeading(context, w1, "  Speaker   build ")
        assertEquals("Speaker build", TodoStore.heading(context, w1))
        assertEquals("", TodoStore.heading(context, w2))

        TodoStore.setHeading(context, w1, "   ")
        assertEquals("", TodoStore.heading(context, w1))
    }

    @Test
    fun `history remembers open done and deleted tasks`() {
        TodoStore.setHeading(context, w1, "Work")
        TodoStore.add(context, w1, "stays open")
        TodoStore.add(context, w1, "gets done")
        TodoStore.add(context, w1, "gets deleted")

        TodoStore.complete(context, idOf(w1, "gets done"))
        TodoStore.delete(context, idOf(w1, "gets deleted"))

        assertEquals(TodoHistoryEntry.Status.OPEN, historyOf("stays open").status)
        assertEquals(TodoHistoryEntry.Status.DONE, historyOf("gets done").status)
        assertEquals(TodoHistoryEntry.Status.DELETED, historyOf("gets deleted").status)
        assertEquals("Work", historyOf("stays open").heading)

        // gone from the widget, still in the history
        assertEquals(listOf("stays open"), openTitles(w1))
        assertTrue(doneTitles(w1).size == 1)
        assertEquals(3, TodoStore.history.value.size)
    }

    @Test
    fun `removing a widget keeps its open tasks in the history as deleted`() {
        TodoStore.add(context, w1, "left behind")
        TodoStore.add(context, w1, "finished before")
        TodoStore.complete(context, idOf(w1, "finished before"))

        TodoStore.onWidgetDeleted(context, w1)

        assertTrue(openTitles(w1).isEmpty())
        assertTrue(doneTitles(w1).isEmpty())
        assertEquals(TodoHistoryEntry.Status.DELETED, historyOf("left behind").status)
        assertEquals(TodoHistoryEntry.Status.DONE, historyOf("finished before").status)
    }

    @Test
    fun `clearing the history keeps tasks that are still on a widget`() {
        TodoStore.add(context, w1, "still here")
        TodoStore.add(context, w1, "removed")
        TodoStore.delete(context, idOf(w1, "removed"))

        TodoStore.clearHistory(context)

        assertEquals(listOf("still here"), TodoStore.history.value.map { it.title })
    }
}
