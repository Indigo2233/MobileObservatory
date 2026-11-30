package com.indigo.mobileobservatory.camera.qhyccd

internal const val QHY600_BOOTLOADER_PID = 0xC600
internal const val QHY600_RUNTIME_PID = 0xC601

internal fun isQhyRuntimeProduct(pid: Int, knownLoaded: Boolean): Boolean =
    pid != QHY600_BOOTLOADER_PID && (knownLoaded || (pid and 0xF000) == 0xC000 || (pid and 0xF000) == 0xD000)

internal fun isQhyFirmwareSuccessor(bootPid: Int, candidatePid: Int, newlyAttached: Boolean, loaded: Boolean): Boolean =
    newlyAttached && loaded && (bootPid != QHY600_BOOTLOADER_PID || candidatePid == QHY600_RUNTIME_PID)
