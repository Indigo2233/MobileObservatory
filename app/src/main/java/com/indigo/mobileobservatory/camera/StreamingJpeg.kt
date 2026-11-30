package com.indigo.mobileobservatory.camera

import android.os.ParcelFileDescriptor
import androidx.annotation.Keep
import java.io.FileDescriptor

internal object StreamingJpeg {
    init { System.loadLibrary("demosaic_jni") }

    @Keep
    fun interface BandReader {
        @Keep fun read(firstRow: Int, pixels: IntArray)
    }

    fun write(file: FileDescriptor, width: Int, height: Int, bandRows: Int, reader: BandReader) {
        ParcelFileDescriptor.dup(file).use { fd ->
            check(encode(fd.fd, width, height, bandRows, reader)) { "JPEG encoding failed" }
        }
    }

    @Keep
    private external fun encode(fd: Int, width: Int, height: Int, bandRows: Int, reader: BandReader): Boolean
}
