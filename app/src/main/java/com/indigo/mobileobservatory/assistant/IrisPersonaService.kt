package com.indigo.mobileobservatory.assistant

import android.content.Context
import com.indigo.mobileobservatory.BuildConfig
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object IrisPersonaService {
    internal suspend fun loadLocal(context: Context): IrisLocalPersona? =
        loadLocal(BuildConfig.IRIS_PERSONA_LOCAL_ENABLED) {
            withContext(Dispatchers.IO) { IrisPersonaVault.get(context).load() }
        }

    internal suspend fun loadLocal(enabled: Boolean, read: suspend () -> IrisLocalPersona?): IrisLocalPersona? {
        if (!enabled) return null
        return try {
            read() ?: throw IOException("Missing persona")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw IrisPersonaUnavailableException()
        }
    }
}
