package app.luvbox

import org.junit.Assert.assertEquals
import org.junit.Test

class NoticesTest {
    @Test
    fun wrappedLinesBecomeOneParagraph() {
        val text = "Permission is hereby granted,\n  free of charge, to any person\nobtaining a copy.\n\n" +
            "THE SOFTWARE IS PROVIDED \"AS IS\".\n"
        assertEquals(
            listOf(
                "Permission is hereby granted, free of charge, to any person obtaining a copy.",
                "THE SOFTWARE IS PROVIDED \"AS IS\"."
            ),
            Notices.paragraphs(text)
        )
    }

    @Test
    fun listItemsAndCopyrightLinesStayOnTheirOwnLines() {
        val text = "Conditions:\n1. Keep the notice\n   in the copies.\n2) Do not use the name.\n- one\n* two\n• three\n" +
            "(a) four\nCopyright (c) 2020 One\nCopyright (c) 2021 Two"
        assertEquals(
            listOf(
                "Conditions:\n1. Keep the notice in the copies.\n2) Do not use the name.\n- one\n* two\n• three\n" +
                    "(a) four\nCopyright (c) 2020 One\nCopyright (c) 2021 Two"
            ),
            Notices.paragraphs(text)
        )
    }

    @Test
    fun underlinesAndTableRowsKeepTheirLines() {
        val text = "A. HISTORY OF THE SOFTWARE\n==========================\n\n" +
            "    Release         Derived     Year        Owner\n" +
            "    0.9.0 thru 1.2  1991-1995   CWI         yes\n" +
            "    1.3 thru 1.5.2  1.2         1995-1999   CNRI\n" +
            "Footnotes:\n-----------\n"
        assertEquals(
            listOf(
                "A. HISTORY OF THE SOFTWARE\n==========================",
                "Release         Derived     Year        Owner\n0.9.0 thru 1.2  1991-1995   CWI         yes\n" +
                    "1.3 thru 1.5.2  1.2         1995-1999   CNRI\nFootnotes:\n-----------"
            ),
            Notices.paragraphs(text)
        )
    }

    @Test
    fun aTitleLineStaysAlone() {
        val text = "Our list.\n\n\n==== Python ====\n\nPython license text\ngoes here."
        assertEquals(
            listOf("Our list.", "==== Python ====", "Python license text goes here."),
            Notices.paragraphs(text)
        )
    }
}
