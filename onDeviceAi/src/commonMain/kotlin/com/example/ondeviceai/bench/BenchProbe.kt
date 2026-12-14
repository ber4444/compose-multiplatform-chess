package com.example.ondeviceai.bench

import com.example.ondeviceai.AiRoutePolicyDecider

interface BenchProbe {
    fun onInitStart()
    fun onInitEnd()
    fun onGenerateStart()
    fun onFirstToken()
    fun onGenerateComplete(tokenCount: Int)
    fun onFallback(reason: AiRoutePolicyDecider.FallbackReason)
    /** The accumulated raw text handed to JSON parsing, before any validation. Default no-op so
     *  existing implementers don't need to change; the bench runners override it to capture what
     *  the model actually produced, since onFallback's reason string can't distinguish a JSON-parse
     *  failure from a post-parse validation rejection. */
    fun onRawOutput(text: String) {}
    /** Just before the orchestrator snapshots its context and asks the route policy for a decision.
     *  With [onRouteDecided] this brackets the routing cost inside a user's end-to-end wait, which
     *  `:evals:scoreDeviceRun` adds to the assessment time and time-to-first-text. Default no-op. */
    fun onRouteStart() {}
    /** The route policy has decided (on-device, cloud or fallback). Default no-op. */
    fun onRouteDecided() {}
    /** `MoveCoachResponseValidator` refused the model's answer; [reason] names the rule, just
     *  before [onFallback] reports the product-level `Validation` reason. Default no-op. The
     *  reason can quote a word of the answer (a piece name, a file), so a probe that sends it
     *  anywhere must reduce it to a fixed rule name first. */
    fun onValidationRejected(reason: String) {}
}

object NoOpBenchProbe : BenchProbe {
    override fun onInitStart() = Unit
    override fun onInitEnd() = Unit
    override fun onGenerateStart() = Unit
    override fun onFirstToken() = Unit
    override fun onGenerateComplete(tokenCount: Int) = Unit
    override fun onFallback(reason: AiRoutePolicyDecider.FallbackReason) = Unit
}
