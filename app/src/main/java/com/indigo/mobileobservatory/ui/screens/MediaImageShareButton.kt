package com.indigo.mobileobservatory.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.indigo.mobileobservatory.R
import com.indigo.mobileobservatory.media.SolarPngGallery
import com.indigo.mobileobservatory.media.writeMediaSharePreview
import com.indigo.mobileobservatory.media.writeOriginalMediaZip
import com.indigo.mobileobservatory.ui.theme.ObservatoryTheme
import kotlinx.coroutines.*
import java.io.File

@Composable
internal fun MediaImageShareButton(file: File, preview: Bitmap?, enabled: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val shareFiles = rememberMediaShareLauncher {
        Toast.makeText(context, R.string.media_share_failed, Toast.LENGTH_LONG).show()
    }
    var expanded by remember { mutableStateOf(false) }
    var preparing by remember { mutableStateOf(false) }
    val solarPng = remember(context, file) { SolarPngGallery.isSolarPng(context, file) }
    val solveLog = remember(file) {
        com.indigo.mobileobservatory.astrometry.SolveFailureArchive.logFor(file).takeIf { it.isFile }
    }
    fun share(files: List<File>) {
        shareFiles(files)
    }
    fun saveToGallery() {
        preparing = true
        scope.launch {
            val message = try {
                withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    SolarPngGallery.save(context, file) { job.ensureActive() }
                }
                R.string.solar_gallery_saved
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                R.string.solar_gallery_failed
            } finally {
                preparing = false
            }
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }
    val galleryPermission = if (solarPng && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) saveToGallery()
            else Toast.makeText(context, R.string.solar_gallery_failed, Toast.LENGTH_LONG).show()
        }
    } else null
    Box {
        TextButton(onClick = { expanded = true }, enabled = enabled && !preparing,
            modifier = Modifier.testTag("media-image-share")) {
            Icon(Icons.Default.Share, null, tint = ObservatoryTheme.colors.onImage)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.media_batch_share), color = ObservatoryTheme.colors.onImage)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.media_share_preview)) }, enabled = preview != null,
                onClick = {
                    expanded = false
                    val bitmap = preview ?: return@DropdownMenuItem
                    preparing = true
                    scope.launch {
                        try {
                            val job = currentCoroutineContext()
                            val output = withContext(Dispatchers.IO) { writeMediaSharePreview(context, file, bitmap) { job.ensureActive() } }
                            share(listOf(output))
                        } catch (cancelled: CancellationException) { throw cancelled
                        } catch (_: OutOfMemoryError) { Toast.makeText(context, R.string.media_edit_memory, Toast.LENGTH_LONG).show()
                        } catch (_: Exception) { Toast.makeText(context, R.string.media_share_failed, Toast.LENGTH_LONG).show()
                        } finally { preparing = false }
                    }
                })
            DropdownMenuItem(text = { Text(stringResource(R.string.media_share_original)) },
                onClick = { expanded = false; share(listOf(file)) })
            if (solarPng) {
                DropdownMenuItem(text = { Text(stringResource(R.string.media_share_original_zip)) }, onClick = {
                    expanded = false
                    preparing = true
                    scope.launch {
                        try {
                            val archive = withContext(Dispatchers.IO) {
                                val job = currentCoroutineContext()
                                writeOriginalMediaZip(context, file) { job.ensureActive() }
                            }
                            share(listOf(archive))
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            Toast.makeText(context, R.string.media_share_failed, Toast.LENGTH_LONG).show()
                        } finally {
                            preparing = false
                        }
                    }
                })
                DropdownMenuItem(text = { Text(stringResource(R.string.solar_gallery_save)) }, onClick = {
                    expanded = false
                    if (galleryPermission != null &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        galleryPermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    } else {
                        saveToGallery()
                    }
                })
            }
            if (solveLog != null) DropdownMenuItem(text = { Text(stringResource(R.string.media_share_solve_diagnostics)) },
                onClick = { expanded = false; share(listOf(file, solveLog)) })
            Text(stringResource(R.string.media_share_preview_hint), style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.widthIn(max = 280.dp).padding(12.dp))
        }
        if (preparing) CircularProgressIndicator(Modifier.size(24.dp))
    }
}
