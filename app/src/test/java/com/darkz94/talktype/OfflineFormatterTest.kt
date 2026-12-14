package com.darkz94.talktype

import org.junit.Assert.assertEquals
import org.junit.Test

class OfflineFormatterTest {
    @Test fun removesFillerAndPunctuatesQuestion() {
        assertEquals("Can I call you?", OfflineFormatter.clean("um can i call you", Tone.CLEAN))
    }
    @Test fun preservesShortPoliteMessage() {
        assertEquals("Thank you.", OfflineFormatter.clean("thank you", Tone.CLEAN))
    }
}
