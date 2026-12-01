package com.indigo.mobileobservatory.stacking

/** Check acquisition geometry before constructing calibration metadata or allocating pixels. */
internal object LiveStackAdmission {
    fun outputFitsPixelLimit(width: Int, height: Int, softwareBin: Int): Boolean =
        softwareBin in 1..4 && width >= softwareBin && height >= softwareBin &&
            (width / softwareBin).toLong() * (height / softwareBin) <= LinearImage.MAX_PIXELS

    fun issue(key: StackSessionKey, budget: Long, calibrationBytes: Long = 0, calibrated: Boolean = false,
              systemBudget: Long = Long.MAX_VALUE): String? {
        if (key.width < 1 || key.height < 1 || key.softwareBin !in 1..4 || key.hardwareBin < 1 ||
            key.width / key.softwareBin < 12 || key.height / key.softwareBin < 12) return "processing_size"
        val pixels = key.width.toLong() * key.height
        // The raw packet is copied once. Tiles are calibrated/demosaiced before Bin;
        // only the output needs a full-resolution scientific image allocation.
        if (!outputFitsPixelLimit(key.width, key.height, key.softwareBin)) return "processing_size"
        if (pixels > LiveStackSession.MAX_INPUT_BYTES / key.format.bytesPerPixel) return "input_budget"
        if (key.format.isBayer && key.hardwareBin % 2 == 0 && !key.pixelTraits.bayerPatternAtOutput) return "bayer_hardware_bin"
        return if (!LiveStackMemory.workingSet(key, calibrationBytes, calibrated).fits(budget, systemBudget)) "memory_budget" else null
    }

    fun workingBytes(key: StackSessionKey, calibrationBytes: Long, calibrated: Boolean): Long {
        return LiveStackMemory.workingBytes(key, calibrationBytes, calibrated)
    }

    fun recommendHardwareBin(key: StackSessionKey, sensorWidth: Int, sensorHeight: Int,
                             supported: List<Int>, budget: Long, systemBudget: Long = Long.MAX_VALUE): Int? = supported.distinct().sorted().firstOrNull { bin ->
        bin > key.hardwareBin && sensorWidth / bin > 0 && sensorHeight / bin > 0 &&
            issue(key.copy(width = sensorWidth / bin, height = sensorHeight / bin,
                hardwareBin = bin, softwareBin = 1), budget, systemBudget = systemBudget) == null
    }
}
