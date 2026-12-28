package com.nuvio.tv.domain.model

import kotlinx.coroutines.CancellationException

/** The captured viewer or source configuration no longer owns these rows or playback targets. */
class SourceConfigurationChangedException : CancellationException("The active viewer or source configuration changed.")
