package com.apexai.formulamanager.storage

import com.apexai.simcore.career.CareerState
import com.apexai.simcore.career.DefaultRosterFactory
import com.apexai.simcore.model.NamingOverridePack
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Atomic JSON persistence (write temp -> fsync -> atomic rename) using kotlinx.serialization.
 * Zero KSP, zero Room, zero Gson — completely R8-safe and supports SAF Export/Import.
 */
class SaveRepository(private val storageDir: File) {
    private val json = Json {
        prettyPrint = false
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val saveFile: File get() = File(storageDir, "career_save.json")
    private val saveTempFile: File get() = File(storageDir, "career_save.json.tmp")
    private val namingPackFile: File get() = File(storageDir, "active_naming_pack.json")
    private val namingPackTempFile: File get() = File(storageDir, "active_naming_pack.json.tmp")

    init {
        if (!storageDir.exists()) storageDir.mkdirs()
    }

    fun saveCareer(state: CareerState): Result<Unit> = runCatching {
        val encoded = json.encodeToString(CareerState.serializer(), state)
        writeAtomic(saveTempFile, saveFile, encoded)
    }

    fun loadCareerOrNew(): CareerState {
        return runCatching {
            if (!saveFile.exists()) return DefaultRosterFactory.createNewCareer()
            val text = saveFile.readText(Charsets.UTF_8)
            val decoded = json.decodeFromString(CareerState.serializer(), text)
            if (decoded.teams.size < 2 || decoded.drivers.size < 2 || decoded.hasNonFiniteValues()) {
                DefaultRosterFactory.createNewCareer()
            } else {
                decoded
            }
        }.getOrElse {
            DefaultRosterFactory.createNewCareer()
        }
    }

    fun encodeCareerJson(state: CareerState): String =
        json.encodeToString(CareerState.serializer(), state)

    fun decodeCareerJson(rawJson: String): Result<CareerState> = runCatching {
        val decoded = json.decodeFromString(CareerState.serializer(), rawJson)
        require(decoded.teams.isNotEmpty()) { "Save JSON has no teams" }
        require(decoded.drivers.size >= 2) { "Save JSON must contain at least 2 drivers" }
        require(!decoded.hasNonFiniteValues()) { "Save JSON contains NaN/Infinity values" }
        decoded
    }

    fun exportCareerToStream(state: CareerState, output: OutputStream): Result<Unit> = runCatching {
        output.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write(encodeCareerJson(state))
            writer.flush()
        }
    }

    fun importCareerFromStream(input: InputStream): Result<CareerState> = runCatching {
        val raw = input.bufferedReader(Charsets.UTF_8).use { it.readText() }
        decodeCareerJson(raw).getOrThrow()
    }

    fun saveNamingPack(pack: NamingOverridePack): Result<Unit> = runCatching {
        val encoded = json.encodeToString(NamingOverridePack.serializer(), pack)
        writeAtomic(namingPackTempFile, namingPackFile, encoded)
    }

    fun loadNamingPack(): NamingOverridePack? = runCatching {
        if (!namingPackFile.exists()) return null
        json.decodeFromString(NamingOverridePack.serializer(), namingPackFile.readText(Charsets.UTF_8))
    }.getOrNull()

    fun clearNamingPack() {
        runCatching { if (namingPackFile.exists()) namingPackFile.delete() }
    }

    fun decodeNamingPackJson(rawJson: String): Result<NamingOverridePack> = runCatching {
        json.decodeFromString(NamingOverridePack.serializer(), rawJson)
    }

    fun encodeNamingPackJson(pack: NamingOverridePack): String =
        json.encodeToString(NamingOverridePack.serializer(), pack)

    private fun writeAtomic(tempFile: File, targetFile: File, content: String) {
        if (!storageDir.exists()) storageDir.mkdirs()
        FileOutputStream(tempFile).use { fos ->
            fos.write(content.toByteArray(Charsets.UTF_8))
            fos.flush()
            fos.fd.sync()
        }
        try {
            Files.move(
                tempFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: Exception) {
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
        }
    }
}
