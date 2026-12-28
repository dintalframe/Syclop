package com.nuvio.tv.data.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.TestPreferencesStore
import com.nuvio.tv.core.debrid.DebridProviders
import com.nuvio.tv.core.debrid.RealDebridOAuthState
import com.nuvio.tv.core.profile.ProfileManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.spec.SecretKeySpec

class DebridCredentialStorageTest {
    private val cipher = DebridCredentialCipher { SecretKeySpec(ByteArray(32) { it.toByte() }, "AES") }

    @Test fun `playback reads every provider including blank accounts from one collection`() = runTest {
        val expected = DebridProviders.all().associate { it.id to if (it.id == DebridProviders.PREMIUMIZE_ID) "" else "owned-${it.id}" }
        val memory = CountingPreferences(encryptedCredentials(1, expected))
        val store = dataStore(memory)

        assertEquals(expected, store.playbackCredentialsForProfile(1))

        assertEquals(DebridProviders.all().map { it.id }.toSet(), expected.keys)
        assertEquals(1, memory.collections.get())
        assertEquals(0, memory.writes.get())
    }

    @Test fun `playback snapshots read subsequent changes fresh without migrating or saving`() = runTest {
        val key = stringPreferencesKey("real_debrid_api_key")
        val memory = CountingPreferences(mutablePreferencesOf(key to "owned-legacy-first"))
        val store = dataStore(memory)
        val first = store.playbackCredentialsForProfile(1)
        memory.updateData { it.toMutablePreferences().apply { this[key] = "owned-legacy-next" } }
        val next = store.playbackCredentialsForProfile(1)

        assertEquals("owned-legacy-first", first[DebridProviders.REAL_DEBRID_ID])
        assertEquals("owned-legacy-next", next[DebridProviders.REAL_DEBRID_ID])
        assertEquals(DebridProviders.all().size, next.size)
        assertTrue(next.filterKeys { it != DebridProviders.REAL_DEBRID_ID }.values.all { it.isEmpty() })
        assertEquals(2, memory.collections.get())
        assertEquals(1, memory.writes.get())
        assertEquals("owned-legacy-next", memory.memory.value[key])
    }

    @Test fun `playback credential snapshots use the requested profile and cipher binding`() = runTest {
        val first = DebridProviders.all().associate { it.id to "owned-first-${it.id}" }
        val second = DebridProviders.all().associate { it.id to "owned-second-${it.id}" }
        val firstStore = CountingPreferences(encryptedCredentials(1, first))
        val secondStore = CountingPreferences(encryptedCredentials(2, second))
        val factory = mockk<ProfileDataStoreFactory>()
        every { factory.get(1, "debrid_settings") } returns firstStore
        every { factory.get(2, "debrid_settings") } returns secondStore
        val profiles = mockk<ProfileManager>()
        every { profiles.activeProfileId } returns MutableStateFlow(1)
        every { profiles.activeProfileSelectionRevision } returns 0L
        val store = DebridSettingsDataStore(factory, profiles, cipher)

        assertEquals(second, store.playbackCredentialsForProfile(2))
        assertEquals(0, firstStore.collections.get())
        assertEquals(1, secondStore.collections.get())
        assertEquals(first, store.playbackCredentialsForProfile(1))
        assertEquals(1, firstStore.collections.get())
        assertEquals(1, secondStore.collections.get())
    }

    @Test fun `playback collection and credential decoding run off the caller thread`() = runTest {
        val caller = Thread.currentThread()
        val decodedOn = ConcurrentLinkedQueue<Thread>()
        val decodingCipher = DebridCredentialCipher {
            decodedOn += Thread.currentThread()
            SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
        }
        val expected = DebridProviders.all().associate { it.id to "owned-${it.id}" }
        val memory = CountingPreferences(encryptedCredentials(1, expected))

        assertEquals(expected, dataStore(memory, decodingCipher).playbackCredentialsForProfile(1))

        assertTrue(memory.collectedOn.isNotEmpty())
        assertTrue(memory.collectedOn.none { it === caller })
        assertEquals(expected.size, decodedOn.size)
        assertTrue(decodedOn.none { it === caller })
    }

    @Test
    fun `credentials are authenticated encrypted and bound to profile and service`() {
        val secret = "this-is-a-private-account-token"
        val encoded = cipher.encrypt(secret, 1, "realdebrid")
        assertFalse(encoded.contains(secret))
        assertTrue(cipher.isEncrypted(encoded))
        assertEquals(secret, cipher.decrypt(encoded, 1, "realdebrid"))
        assertEquals("", cipher.decrypt(encoded, 2, "realdebrid"))
        assertEquals("", cipher.decrypt(encoded, 1, "alldebrid"))
        assertNotEquals(encoded, cipher.encrypt(secret, 1, "realdebrid"))
        assertEquals("", cipher.decrypt(encoded.dropLast(2) + "xx", 1, "realdebrid"))
    }

    @Test
    fun `legacy credentials migrate without losing Torbox Premiumize or Real Debrid`() = runTest {
        val torbox = stringPreferencesKey("torbox_api_key")
        val premiumize = stringPreferencesKey("premiumize_api_key")
        val realDebrid = stringPreferencesKey("real_debrid_api_key")
        val memory = TestPreferencesStore(mutablePreferencesOf(torbox to "tb-token", premiumize to "pm-token", realDebrid to "rd-token"))
        val store = dataStore(memory)
        val settings = store.settings.first()
        assertEquals("tb-token", settings.torboxApiKey)
        assertEquals("pm-token", settings.premiumizeApiKey)
        assertEquals("rd-token", settings.realDebridApiKey)
        val saved = memory.data.first()
        listOf(torbox, premiumize, realDebrid).forEach { assertTrue(cipher.isEncrypted(saved[it].orEmpty())) }
        assertFalse(saved.toString().contains("rd-token"))
        assertEquals("rd-token", store.settings.first().realDebridApiKey)
    }

    @Test
    fun `manual AllDebrid key save is encrypted and clearing does not remove another account`() = runTest {
        val memory = TestPreferencesStore()
        val store = dataStore(memory)
        store.setProviderApiKey(DebridProviders.REAL_DEBRID_ID, "rd-token")
        store.setProviderApiKey(DebridProviders.ALL_DEBRID_ID, "ad-token")
        assertEquals("ad-token", store.settings.first().allDebridApiKey)
        assertFalse(memory.data.first().toString().contains("ad-token"))
        store.setProviderApiKey(DebridProviders.ALL_DEBRID_ID, "")
        val settings = store.settings.first()
        assertEquals("rd-token", settings.realDebridApiKey)
        assertEquals("", settings.allDebridApiKey)
        assertTrue(settings.enabled)
        store.setProviderApiKey(DebridProviders.REAL_DEBRID_ID, "")
        assertFalse(store.settings.first().canResolvePlayableLinks)
    }

    @Test
    fun `saved disabled flag cannot turn off resolving for a connected service`() = runTest {
        val memory = TestPreferencesStore(mutablePreferencesOf(booleanPreferencesKey("debrid_enabled") to false))
        val store = dataStore(memory)
        assertFalse(store.settings.first().canResolvePlayableLinks)
        store.setProviderApiKey(DebridProviders.REAL_DEBRID_ID, "rd-token")
        assertTrue(store.settings.first().canResolvePlayableLinks)
        store.setProviderApiKey(DebridProviders.ALL_DEBRID_ID, "ad-token")
        store.setPreferredResolverProviderId(DebridProviders.ALL_DEBRID_ID)
        assertTrue(store.settings.first().canResolvePlayableLinks)
        store.setProviderApiKey(DebridProviders.ALL_DEBRID_ID, "")
        assertTrue(store.settings.first().canResolvePlayableLinks)
        store.setProviderApiKey(DebridProviders.REAL_DEBRID_ID, "")
        assertFalse(store.settings.first().canResolvePlayableLinks)
    }

    @Test
    fun `OAuth client secret and rotated credentials are encrypted together and manual replacement clears them`() = runTest {
        val memory = TestPreferencesStore()
        val store = dataStore(memory)
        val state = RealDebridOAuthState("user-client", "user-client-secret", "access-secret", "refresh-secret", 50_000L)
        assertTrue(store.setProviderApiKeyForProfile(1, DebridProviders.REAL_DEBRID_ID, state.accessToken, "", state))
        assertEquals(state, store.realDebridOAuth(1))
        val persisted = memory.value.toString()
        listOf(state.clientId, state.clientSecret, state.accessToken, state.refreshToken).forEach { assertFalse(persisted.contains(it)) }
        assertFalse(store.setProviderApiKeyForProfile(1, DebridProviders.REAL_DEBRID_ID, "late-key", "wrong-old-key"))
        assertEquals(state, store.realDebridOAuth(1))
        store.setProviderApiKey(DebridProviders.REAL_DEBRID_ID, "manual-new")
        assertNull(store.realDebridOAuth(1))
        assertEquals("manual-new", store.settings.first().realDebridApiKey)
    }

    @Test
    fun `late validation cannot save into a switched profile`() = runTest {
        val memory = TestPreferencesStore()
        val factory = mockk<ProfileDataStoreFactory>()
        every { factory.get(1, "debrid_settings") } returns memory
        val profiles = mockk<ProfileManager>()
        val active = MutableStateFlow(1)
        every { profiles.activeProfileId } returns active
        every { profiles.activeProfileSelectionRevision } returns 0L
        val store = DebridSettingsDataStore(factory, profiles, cipher)
        active.value = 2
        assertFalse(store.setProviderApiKeyForProfile(1, DebridProviders.ALL_DEBRID_ID, "late-key"))
        assertTrue(memory.value.asMap().isEmpty())
    }

    @Test
    fun `keystore failure never falls back to saving plaintext`() = runTest {
        val memory = TestPreferencesStore()
        val factory = mockk<ProfileDataStoreFactory>()
        every { factory.get(1, "debrid_settings") } returns memory
        val profiles = mockk<ProfileManager>()
        every { profiles.activeProfileId } returns MutableStateFlow(1)
        every { profiles.activeProfileSelectionRevision } returns 0L
        val brokenCipher = DebridCredentialCipher { throw IllegalStateException("Keystore unavailable") }
        val store = DebridSettingsDataStore(factory, profiles, brokenCipher)
        try {
            store.setProviderApiKey(DebridProviders.ALL_DEBRID_ID, "do-not-save-this")
            fail("Expected secure storage failure")
        } catch (_: IllegalStateException) {
            assertFalse(memory.value.toString().contains("do-not-save-this"))
            assertTrue(memory.value.asMap().isEmpty())
        }
    }

    private fun encryptedCredentials(profileId: Int, values: Map<String, String>): Preferences = mutablePreferencesOf().apply {
        values.forEach { (provider, value) ->
            val key = when (provider) {
                DebridProviders.TORBOX_ID -> "torbox_api_key"
                DebridProviders.PREMIUMIZE_ID -> "premiumize_api_key"
                DebridProviders.REAL_DEBRID_ID -> "real_debrid_api_key"
                DebridProviders.ALL_DEBRID_ID -> "all_debrid_api_key"
                else -> error("Unexpected fixture provider.")
            }
            this[stringPreferencesKey(key)] = cipher.encrypt(value, profileId, provider)
        }
    }

    private class CountingPreferences(initial: Preferences) : DataStore<Preferences> {
        val memory = TestPreferencesStore(initial)
        val collections = AtomicInteger()
        val writes = AtomicInteger()
        val collectedOn = ConcurrentLinkedQueue<Thread>()
        override val data = flow {
            collections.incrementAndGet()
            collectedOn += Thread.currentThread()
            emit(memory.value)
        }
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
            writes.incrementAndGet()
            return memory.updateData(transform)
        }
    }

    private fun dataStore(memory: DataStore<Preferences>, decodingCipher: DebridCredentialCipher = cipher): DebridSettingsDataStore {
        val factory = mockk<ProfileDataStoreFactory>()
        every { factory.get(1, "debrid_settings") } returns memory
        val profiles = mockk<ProfileManager>()
        every { profiles.activeProfileId } returns MutableStateFlow(1)
        every { profiles.activeProfileSelectionRevision } returns 0L
        return DebridSettingsDataStore(factory, profiles, decodingCipher)
    }
}
