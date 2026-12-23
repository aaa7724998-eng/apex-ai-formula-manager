package com.apexai.formulamanager

import com.apexai.formulamanager.storage.SaveRepository
import com.apexai.simcore.career.DefaultRosterFactory
import com.apexai.simcore.model.NamingOverridePack
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SaveRepositoryTest {

    @Test
    fun atomicSaveLoadAndSafRoundTripWorkCorrectly() {
        val dir = Files.createTempDirectory("apex-save-test").toFile()
        try {
            val repo = SaveRepository(dir)
            val original = DefaultRosterFactory.createNewCareer(seed = 123456L, defaultRaceLaps = 17, principalImpactMultiplier = 1.8f)

            val saveRes = repo.saveCareer(original)
            assertTrue(saveRes.isSuccess, "Atomic save failed: ${saveRes.exceptionOrNull()}")

            val loaded = repo.loadCareerOrNew()
            assertEquals(original.masterSeed, loaded.masterSeed)
            assertEquals(17, loaded.defaultRaceLaps)
            assertEquals(1.8f, loaded.principalImpactMultiplier)
            assertEquals(original.teams.size, loaded.teams.size)
            assertEquals(original.drivers.size, loaded.drivers.size)

            // SAF stream export -> import round-trip
            val baos = ByteArrayOutputStream()
            repo.exportCareerToStream(original, baos).getOrThrow()
            val imported = repo.importCareerFromStream(ByteArrayInputStream(baos.toByteArray())).getOrThrow()
            assertEquals(original.teams.map { it.id }, imported.teams.map { it.id })

            // Corrupted JSON must be rejected cleanly
            val bad = repo.decodeCareerJson("{ invalid json")
            assertTrue(bad.isFailure, "Corrupted JSON must fail decoding")

            // Naming override pack save/load
            val pack = NamingOverridePack(
                packId = "test_pack",
                displayName = "Test Pack",
                trackNames = mapOf("al_sakhir_gp" to "Custom Desert GP")
            )
            assertTrue(repo.saveNamingPack(pack).isSuccess)
            val loadedPack = repo.loadNamingPack()
            assertNotNull(loadedPack)
            assertEquals("Custom Desert GP", loadedPack.trackNames["al_sakhir_gp"])
        } finally {
            dir.deleteRecursively()
        }
    }
}
