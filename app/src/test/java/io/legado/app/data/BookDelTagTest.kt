package io.legado.app.data

import io.legado.app.data.entities.Book
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookDelTagTest {
    @Test
    fun rubyAndHeadingTagsToggleIndependently() {
        val book = Book()
        assertFalse(book.getDelTag(Book.rubyTag))
        book.addDelTag(Book.rubyTag)
        assertTrue(book.getDelTag(Book.rubyTag))
        assertFalse(book.getDelTag(Book.hTag))

        book.addDelTag(Book.hTag)
        assertTrue(book.getDelTag(Book.rubyTag))
        assertTrue(book.getDelTag(Book.hTag))
        book.removeDelTag(Book.rubyTag)
        assertFalse(book.getDelTag(Book.rubyTag))
        assertTrue(book.getDelTag(Book.hTag))
        book.removeDelTag(Book.hTag)
        assertFalse(book.getDelTag(Book.hTag))
    }
}
