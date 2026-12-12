package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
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

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        TodoStore.init(context)
        // TodoStore is a singleton, so start every test from an empty state
        TodoStore.active.value.toList().forEach { TodoStore.delete(context, it.id) }
        TodoStore.clearDone(context)
    }

    @Test
    fun `new tasks go to the top of the open list and blank ones are ignored`() {
        assertTrue(TodoStore.add(context, "first"))
        assertTrue(TodoStore.add(context, "  second   task  "))
        assertFalse(TodoStore.add(context, "   "))

        assertEquals(listOf("second task", "first"), TodoStore.active.value.map { it.title })
        assertTrue(TodoStore.done.value.isEmpty())
    }

    @Test
    fun `completing a task moves it to the completed list`() {
        TodoStore.add(context, "buy parts")
        TodoStore.add(context, "solder board")
        val id = TodoStore.active.value.first { it.title == "buy parts" }.id

        val finished = TodoStore.complete(context, id)

        assertNotNull(finished)
        assertTrue(finished!!.completedAt > 0L)
        assertEquals(listOf("solder board"), TodoStore.active.value.map { it.title })
        assertEquals(listOf("buy parts"), TodoStore.done.value.map { it.title })
    }

    @Test
    fun `completing the same task twice does nothing the second time`() {
        TodoStore.add(context, "once")
        val id = TodoStore.active.value.single().id

        assertNotNull(TodoStore.complete(context, id))
        assertNull(TodoStore.complete(context, id))
        assertEquals(1, TodoStore.done.value.size)
    }

    @Test
    fun `completed tasks are kept in their own list below the open ones`() {
        TodoStore.add(context, "a")
        TodoStore.add(context, "b")
        val idA = TodoStore.active.value.first { it.title == "a" }.id

        TodoStore.complete(context, idA)
        TodoStore.add(context, "c") // added later, still an open task

        val (open, done) = TodoStore.snapshot(context)
        assertEquals(listOf("c", "b"), open.map { it.title })
        assertEquals(listOf("a"), done.map { it.title })
    }

    @Test
    fun `rename changes the text of open and completed tasks and ignores blank text`() {
        TodoStore.add(context, "old open")
        TodoStore.add(context, "old done")
        val openId = TodoStore.active.value.first { it.title == "old open" }.id
        val doneId = TodoStore.active.value.first { it.title == "old done" }.id
        TodoStore.complete(context, doneId)

        assertTrue(TodoStore.rename(context, openId, "  new   open "))
        assertTrue(TodoStore.rename(context, doneId, "new done"))
        assertFalse(TodoStore.rename(context, openId, "   "))
        assertFalse(TodoStore.rename(context, openId, "new open")) // unchanged

        assertEquals("new open", TodoStore.find(context, openId)?.title)
        assertEquals("new done", TodoStore.find(context, doneId)?.title)
        assertTrue(TodoStore.find(context, doneId)!!.completedAt > 0L)
    }

    @Test
    fun `restore sends a completed task back to the open list`() {
        TodoStore.add(context, "undo me")
        val id = TodoStore.active.value.single().id
        TodoStore.complete(context, id)

        TodoStore.restore(context, id)

        assertEquals(listOf("undo me"), TodoStore.active.value.map { it.title })
        assertEquals(0L, TodoStore.active.value.single().completedAt)
        assertTrue(TodoStore.done.value.isEmpty())
    }

    @Test
    fun `delete and clearDone remove tasks`() {
        TodoStore.add(context, "x")
        TodoStore.add(context, "y")
        TodoStore.add(context, "z")
        val ids = TodoStore.active.value.associate { it.title to it.id }
        TodoStore.complete(context, ids.getValue("x"))
        TodoStore.complete(context, ids.getValue("y"))

        TodoStore.delete(context, ids.getValue("z"))
        assertTrue(TodoStore.active.value.isEmpty())

        TodoStore.clearDone(context)
        assertTrue(TodoStore.done.value.isEmpty())
    }
}
