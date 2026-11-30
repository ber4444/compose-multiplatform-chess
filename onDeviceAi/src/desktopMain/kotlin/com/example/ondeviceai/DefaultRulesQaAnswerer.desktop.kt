package com.example.ondeviceai

/**
 * Desktop has no rules model, but it has the bundled rulebook, and answering from that costs
 * nothing, so the Rules screen answers here exactly as it does on the web: the best-matching rule
 * and its source. Before this the answerer was `null` and desktop was the only platform whose Rules
 * screen reported itself unavailable. `AppRoot` offers no local vendor to a
 * [RetrievalOnlyRulesQaAnswerer], so the answer is never badged as model-written even when
 * `probeAvailableLocalVendors()` reports LiteRT-LM.
 */
actual fun defaultRulesQaAnswerer(lookupTool: RuleLookupTool): RulesQaAnswerer? =
    RetrievalOnlyRulesQaAnswerer(lookupTool)
