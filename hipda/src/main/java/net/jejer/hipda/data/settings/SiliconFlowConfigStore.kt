package net.jejer.hipda.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import net.jejer.hipda.data.security.AeadProvider
import net.jejer.hipda.feature.threaddetail.ocr.SiliconFlowConfig

/** Encrypted store for the user's SiliconFlow API key and editable OCR/translation model IDs. */
interface SiliconFlowConfigStore {
    val config: Flow<SiliconFlowConfig>
    suspend fun save(config: SiliconFlowConfig)
}

internal object SiliconFlowConfigSerializer : Serializer<SiliconFlowConfig> {
    private val json = Json { ignoreUnknownKeys = true }
    override val defaultValue: SiliconFlowConfig = SiliconFlowConfig()

    override suspend fun readFrom(input: InputStream): SiliconFlowConfig = try {
        val text = input.readBytes().toString(Charsets.UTF_8)
        if (text.isBlank()) defaultValue
        else {
            val root = json.parseToJsonElement(text).jsonObject
            SiliconFlowConfig(
                apiKey = root["apiKey"]?.jsonPrimitive?.content.orEmpty(),
                ocrModel = root["ocrModel"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                    ?: SiliconFlowConfig.DEFAULT_OCR_MODEL,
                translateModel = root["translateModel"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                    ?: SiliconFlowConfig.DEFAULT_TRANSLATE_MODEL,
                ocrSpaceKey = root["ocrSpaceKey"]?.jsonPrimitive?.content.orEmpty(),
            )
        }
    } catch (_: Exception) {
        defaultValue
    }

    override suspend fun writeTo(t: SiliconFlowConfig, output: OutputStream) {
        val text = buildJsonObject {
            put("apiKey", t.apiKey)
            put("ocrModel", t.ocrModel.ifBlank { SiliconFlowConfig.DEFAULT_OCR_MODEL })
            put("translateModel", t.translateModel.ifBlank { SiliconFlowConfig.DEFAULT_TRANSLATE_MODEL })
            put("ocrSpaceKey", t.ocrSpaceKey.trim())
        }.toString()
        output.write(text.toByteArray(Charsets.UTF_8))
    }
}

private class DataStoreSiliconFlowConfigStore(
    private val dataStore: DataStore<SiliconFlowConfig>,
) : SiliconFlowConfigStore {
    override val config: Flow<SiliconFlowConfig> = dataStore.data
        .catch { emit(SiliconFlowConfig()) }

    override suspend fun save(config: SiliconFlowConfig) {
        dataStore.updateData { config }
    }
}

internal fun createSiliconFlowConfigStore(
    context: Context,
    aeadProvider: AeadProvider,
): SiliconFlowConfigStore {
    val logicalName = "siliconflow_ocr"
    return DataStoreSiliconFlowConfigStore(
        DataStoreFactory.create(
            serializer = aeadProvider.wrapSerializer(
                logicalName = logicalName,
                wrappedSerializer = SiliconFlowConfigSerializer,
            ),
            corruptionHandler = ReplaceFileCorruptionHandler { SiliconFlowConfig() },
            scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
            produceFile = { context.dataStoreFile(aeadProvider.encryptedFileName(logicalName)) },
        ),
    )
}
