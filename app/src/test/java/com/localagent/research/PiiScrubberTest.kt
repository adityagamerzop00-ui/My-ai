package com.localagent.research

import com.localagent.research.PiiScrubber.Kind
import org.junit.Assert.*
import org.junit.Test

class PiiScrubberTest {
    private val s = PiiScrubber { mapOf("Rahul Sharma" to Kind.PERSON, "Rahul" to Kind.PERSON, "Civil Lines" to Kind.PLACE) }

    @Test fun phoneAndEmail() {
        val r = s.scrub("send 98765 43210 and a@b.com the notes")
        assertFalse(r.text.contains("98765")); assertFalse(r.text.contains("a@b.com"))
        assertEquals("send 98765 43210 and a@b.com the notes", r.restore(r.text))
    }
    @Test fun aadhaarAndPan() {
        val r = s.scrub("is 1234 5678 9012 linked to ABCDE1234F")
        assertTrue(r.text.contains("[ID_1]")); assertTrue(r.text.contains("[ID_2]"))
    }
    @Test fun cardOnlyWhenLuhnValid() {
        assertTrue(s.scrub("4111 1111 1111 1111").text.contains("[CARD_1]"))
    }
    @Test fun upi() = assertTrue(s.scrub("pay rahul.s@okhdfc").text.contains("[UPI_1]"))
    @Test fun longestNameFirst() {
        val r = s.scrub("restaurants near Rahul Sharma house in Civil Lines")
        assertEquals("restaurants near [PERSON_1] house in [PLACE_1]", r.text)
    }
    @Test fun policyBlocksOwnData() {
        val q = "read my messages"
        assertTrue(EgressPolicy.check(q, s.scrub(q)) is EgressPolicy.Verdict.Block)
    }
    @Test fun commonWordsAreNotMaskedAsNames() {
        // 0.6.3 phone-log fix: a contact named "Can" must not turn "you can edit..." into
        // "you [PERSON_1] edit..." in logs. Real names still mask.
        val c = PiiScrubber { mapOf("Can" to Kind.PERSON, "Rahul" to Kind.PERSON) }
        val out = c.scrub("you can call rahul").text
        assertTrue(out.contains("can"))
        assertTrue(out.contains("[PERSON_1]"))
        assertFalse(out.contains("rahul"))
    }
    @Test fun namesWithStraySpacesStillProtected() {
        // Contacts DB names can carry stray spaces ("Can "): trim before the stoplist check.
        val c = PiiScrubber { mapOf("Can " to Kind.PERSON, "Rahul" to Kind.PERSON) }
        val out = c.scrub("you can call rahul").text
        assertTrue(out.contains("can"))
        assertFalse(out.contains("rahul"))
    }
    @Test fun policyAllowsPublic() {
        val q = "who won the 2011 cricket world cup"
        assertEquals(EgressPolicy.Verdict.Allow, EgressPolicy.check(q, s.scrub(q)))
    }
}
