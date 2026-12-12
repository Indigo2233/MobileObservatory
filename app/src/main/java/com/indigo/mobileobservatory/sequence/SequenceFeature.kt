package com.indigo.mobileobservatory.sequence

import com.indigo.mobileobservatory.BuildConfig

/**
 * Build-time switch for the advanced sequencer.
 *
 * The sequencer is enabled in standard debug and release builds. Performance
 * builds explicitly pass `sequenceEnabled=false`.
 *
 * UI code must read this flag rather than the Gradle property directly.
 */
object SequenceFeature {
    val ENABLED: Boolean = BuildConfig.SEQUENCE_ENABLED
}
