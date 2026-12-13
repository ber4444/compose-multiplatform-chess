package com.example.myapplication

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The note under Settings → AI features names only what the build has: a web user must not read
 * about a Chat screen they cannot open, and a desktop user about a rules model there is none of.
 */
class AiFeaturesNoteTest {

    @Test
    fun phonesNameEverySurfaceAndBothConsequences() {
        assertEquals(
            "Covers the move coach, opening explanations, position chat and model-written rules answers. " +
                "When off, nothing is sent to the coach server and rules answers come straight from the rulebook. " +
                "Your opponent and hints are not affected.",
            aiFeaturesNote(cloudFeatures = true, rulesModel = true),
        )
    }

    @Test
    fun desktopHasTheCloudPairButNoRulesModel() {
        assertEquals(
            "Covers the move coach, opening explanations and position chat. " +
                "When off, nothing is sent to the coach server. " +
                "Your opponent and hints are not affected.",
            aiFeaturesNote(cloudFeatures = true, rulesModel = false),
        )
    }

    @Test
    fun webNamesOnlyTheCoach() {
        assertEquals(
            "Covers the move coach. Your opponent and hints are not affected.",
            aiFeaturesNote(cloudFeatures = false, rulesModel = false),
        )
    }
}
