use std::cell::{Cell, RefCell};
use std::fs::File;
use std::io::{self, BufWriter, Write};
use std::os::fd::BorrowedFd;

use jni::objects::{JIntArray, JObject, JValue};
use jni::sys::{jboolean, jint, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use jpeg_encoder::{rgb_to_ycbcr, Encoder, ImageBuffer, JpegColorType, SamplingFactor};

struct Rows<'jni, 'call> {
    width: u16,
    height: u16,
    band_rows: usize,
    failed: &'call Cell<bool>,
    state: RefCell<Band<'jni>>,
}

struct Band<'jni> {
    env: JNIEnv<'jni>,
    reader: JObject<'jni>,
    java_pixels: JIntArray<'jni>,
    pixels: Vec<jint>,
    first_row: Option<usize>,
}

impl ImageBuffer for Rows<'_, '_> {
    fn get_jpeg_color_type(&self) -> JpegColorType {
        JpegColorType::Ycbcr
    }

    fn width(&self) -> u16 {
        self.width
    }

    fn height(&self) -> u16 {
        self.height
    }

    fn fill_buffers(&self, y: u16, buffers: &mut [Vec<u8>; 4]) {
        let mut state = self.state.borrow_mut();
        let Band {
            env,
            reader,
            java_pixels,
            pixels,
            first_row,
        } = &mut *state;
        let width = usize::from(self.width);
        let row = usize::from(y);
        let start = row / self.band_rows * self.band_rows;
        if *first_row != Some(start) && !self.failed.get() {
            let count = width * self.band_rows.min(usize::from(self.height) - start);
            let copied = env
                .call_method(
                    reader,
                    "read",
                    "(I[I)V",
                    &[JValue::Int(start as jint), JValue::Object(java_pixels)],
                )
                .and_then(|_| env.get_int_array_region(java_pixels, 0, &mut pixels[..count]));
            self.failed.set(copied.is_err());
            *first_row = Some(start);
        }
        if self.failed.get() {
            for buffer in &mut buffers[..3] {
                buffer.resize(buffer.len() + width, 0);
            }
            return;
        }
        let offset = (row - start) * width;
        for &argb in &pixels[offset..offset + width] {
            let (luma, cb, cr) = rgb_to_ycbcr((argb >> 16) as u8, (argb >> 8) as u8, argb as u8);
            buffers[0].push(luma);
            buffers[1].push(cb);
            buffers[2].push(cr);
        }
    }
}

struct Output<'a> {
    writer: &'a mut BufWriter<File>,
    failed: &'a Cell<bool>,
}

impl Write for Output<'_> {
    fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
        if self.failed.get() {
            return Err(io::Error::other("JPEG band callback failed"));
        }
        self.writer.write(bytes)
    }

    fn flush(&mut self) -> io::Result<()> {
        self.writer.flush()
    }
}

#[no_mangle]
pub extern "system" fn Java_com_indigo_mobileobservatory_camera_StreamingJpeg_encode<'jni>(
    env: JNIEnv<'jni>,
    _this: JObject<'jni>,
    fd: jint,
    width: jint,
    height: jint,
    band_rows: jint,
    reader: JObject<'jni>,
) -> jboolean {
    if fd < 0
        || !(1..=20_000).contains(&width)
        || !(1..=20_000).contains(&height)
        || !(1..=64).contains(&band_rows)
        || reader.is_null()
    {
        return JNI_FALSE;
    }
    let len = width * band_rows.min(height);
    let Ok(java_pixels) = env.new_int_array(len) else {
        return JNI_FALSE;
    };
    // Kotlin keeps the ParcelFileDescriptor open for the duration of this synchronous call.
    let Ok(file) = (unsafe { BorrowedFd::borrow_raw(fd) }).try_clone_to_owned() else {
        return JNI_FALSE;
    };
    let failed = Cell::new(false);
    let rows = Rows {
        width: width as u16,
        height: height as u16,
        band_rows: band_rows as usize,
        failed: &failed,
        state: RefCell::new(Band {
            env,
            reader,
            java_pixels,
            pixels: vec![0; len as usize],
            first_row: None,
        }),
    };
    let mut writer = BufWriter::with_capacity(64 * 1024, File::from(file));
    let mut encoder = Encoder::new(
        Output {
            writer: &mut writer,
            failed: &failed,
        },
        95,
    );
    // Baseline interleaved encoding buffers only one MCU row in the encoder.
    encoder.set_sampling_factor(SamplingFactor::F_2_2);
    if encoder.encode_image(rows).is_ok() && !failed.get() && writer.flush().is_ok() {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}
