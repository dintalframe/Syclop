package com.nuvio.tv.core.mediafacts

import com.nuvio.tv.data.local.DebridSettingsDataStore
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Test

class SelectedSourceFactsServiceTest {
    @Test fun `capture ownership before dispatch and recheck it away from the handoff thread`() = runBlocking {
        val caller = Thread.currentThread()
        val settings = mockk<DebridSettingsDataStore>()
        val capturedOn = AtomicReference<Thread>()
        val recheckedOn = AtomicReference<Thread>()
        every { settings.activeProfileSelectionRevision } answers { capturedOn.compareAndSet(null, Thread.currentThread()); 1L }
        every { settings.activeCredentialRevision } returns 1L
        every { settings.activeProfileId } answers {
            recheckedOn.set(Thread.currentThread())
            MutableStateFlow(2) // A different viewer is active by the time the probe starts.
        }
        val result = SelectedSourceFactsService(settings).inspect(
            "https://fixture.invalid/owned.mp4", 1, MutableStateFlow(7L), 7L)

        assertNull(result)
        assertEquals(caller, capturedOn.get())
        assertNotSame(caller, requireNotNull(recheckedOn.get()))
    }
}
