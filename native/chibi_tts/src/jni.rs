//! The native methods of `jp.nuits.echomuse.tts.ChibiTtsNative`:
//!
//! ```kotlin
//! object ChibiTtsNative {
//!     init { System.loadLibrary("chibi_tts") }
//!     @JvmStatic external fun nativeCreate(yomiPath: String, ttsPath: String, wordsPath: String, threads: Int): Long
//!     @JvmStatic external fun nativeDestroy(handle: Long)
//!     @JvmStatic external fun nativeListVoices(ttsPath: String): String?
//!     @JvmStatic external fun nativeSynthesize(handle: Long, text: String, voice: String, speed: Float, gain: Float): ByteArray?
//!     @JvmStatic external fun nativeIsNeonEnabled(): Boolean
//! }
//! ```
//!
//! Calls with one handle must not overlap: the caller holds a lock over each, `nativeDestroy` included. No method throws;
//! errors go to logcat under the tag ChibiTts. The text that is spoken is never logged.
use std::panic::{AssertUnwindSafe, catch_unwind};

use jni_sys::{JNI_FALSE, JNI_TRUE, JNIEnv, jboolean, jbyteArray, jclass, jfloat, jint, jlong, jstring};

use crate::engine::{self, Engine};

fn log_error(message: &str) {
    #[cfg(target_os = "android")]
    {
        use std::ffi::{CString, c_char, c_int};
        #[link(name = "log")]
        unsafe extern "C" {
            fn __android_log_write(priority: c_int, tag: *const c_char, text: *const c_char) -> c_int;
        }
        const ERROR: c_int = 6;
        let text = CString::new(message.replace('\0', " ")).unwrap_or_default();
        unsafe { __android_log_write(ERROR, c"ChibiTts".as_ptr(), text.as_ptr()) };
    }
    #[cfg(not(target_os = "android"))]
    eprintln!("ChibiTts: {message}");
}

/// Runs `f`, turning a panic, which must not unwind into the JVM, into an error.
fn guarded<T>(f: impl FnOnce() -> Result<T, String>) -> Result<T, String> {
    catch_unwind(AssertUnwindSafe(f)).unwrap_or_else(|panic| {
        let text = panic.downcast_ref::<String>().map(String::as_str).or_else(|| panic.downcast_ref::<&str>().copied());
        Err(format!("panic: {}", text.unwrap_or("unknown")))
    })
}

/// A JNI function of the environment's table.
macro_rules! call {
    ($env:expr, $name:ident $(, $arg:expr)*) => {
        ((**$env).$name.expect(stringify!($name)))($env $(, $arg)*)
    };
}

/// The string's text; null reads as an empty one.
unsafe fn string(env: *mut JNIEnv, s: jstring) -> String {
    if s.is_null() {
        return String::new();
    }
    unsafe {
        let len = call!(env, GetStringLength, s);
        let mut units = vec![0u16; len as usize];
        call!(env, GetStringRegion, s, 0, len, units.as_mut_ptr());
        String::from_utf16_lossy(&units)
    }
}

/// Maps chibi-yomi's and chibi-tts's GGUF files and loads both models, some 0.3 s on the Echo Show 5. `words_path` is
/// chibi-yomi's words.tsv, or empty to leave English words to the model. `threads` is how many threads a synthesis uses, its
/// caller among them; the first handle of the process decides, and the threads it starts then stay, asleep between calls.
/// Returns the handle, or 0 on error.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_jp_nuits_echomuse_tts_ChibiTtsNative_nativeCreate(
    env: *mut JNIEnv, _class: jclass, yomi_path: jstring, tts_path: jstring, words_path: jstring, threads: jint) -> jlong {
    let made = guarded(|| {
        let (yomi, tts, words) = unsafe { (string(env, yomi_path), string(env, tts_path), string(env, words_path)) };
        let engine = Engine::open(&yomi, &tts, &words)?;
        chibi_core::par::set_threads(threads.clamp(1, 4) as usize);
        Ok(engine)
    });
    match made {
        Ok(engine) => Box::into_raw(Box::new(engine)) as usize as jlong,
        Err(e) => {
            log_error(&format!("nativeCreate: {e}"));
            0
        }
    }
}

/// Frees the handle and unmaps the models. 0 does nothing.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_jp_nuits_echomuse_tts_ChibiTtsNative_nativeDestroy(
    _env: *mut JNIEnv, _class: jclass, handle: jlong) {
    if handle != 0 {
        let freed = guarded(|| {
            drop(unsafe { Box::from_raw(handle as usize as *mut Engine) });
            Ok(())
        });
        if let Err(e) = freed {
            log_error(&format!("nativeDestroy: {e}"));
        }
    }
}

/// The names of the voices in a chibi-tts GGUF file, in its order and one a line, without a handle. This loads the file as
/// nativeCreate does, so names mean that it can be spoken with. Returns null if it cannot.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_jp_nuits_echomuse_tts_ChibiTtsNative_nativeListVoices(
    env: *mut JNIEnv, _class: jclass, tts_path: jstring) -> jstring {
    match guarded(|| engine::voices(&unsafe { string(env, tts_path) })) {
        Ok(names) => {
            let units: Vec<u16> = names.join("\n").encode_utf16().collect();
            unsafe { call!(env, NewString, units.as_ptr(), units.len() as jint) }
        }
        Err(e) => {
            log_error(&format!("nativeListVoices: {e}"));
            std::ptr::null_mut()
        }
    }
}

/// Speech for `text`, which must be NFKC-normalized Japanese; it is split into sentences by itself. `voice` is a name of
/// nativeListVoices, or anything else for the first; `speed` is 0.25 to 4. Returns 24 kHz mono 16-bit little-endian samples,
/// scaled by `gain` and clipped to full scale; empty if the text has nothing to pronounce, and null on error. Takes about a
/// fifth of the speech's length on the Echo Show 5 with two threads.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_jp_nuits_echomuse_tts_ChibiTtsNative_nativeSynthesize(
    env: *mut JNIEnv, _class: jclass, handle: jlong, text: jstring, voice: jstring, speed: jfloat, gain: jfloat) -> jbyteArray {
    let Some(engine) = (unsafe { (handle as usize as *const Engine).as_ref() }) else {
        log_error("nativeSynthesize: the handle is 0");
        return std::ptr::null_mut();
    };
    let spoken = guarded(|| {
        let (text, voice) = unsafe { (string(env, text), string(env, voice)) };
        Ok(engine::pcm16(&engine.speak(&text, engine.voice(&voice), speed)?, gain))
    });
    match spoken {
        Ok(pcm) => unsafe {
            let array = call!(env, NewByteArray, pcm.len() as jint);
            // Null with an OutOfMemoryError pending, which Kotlin then sees.
            if !array.is_null() {
                call!(env, SetByteArrayRegion, array, 0, pcm.len() as jint, pcm.as_ptr().cast());
            }
            array
        },
        Err(e) => {
            log_error(&format!("nativeSynthesize: {e}"));
            std::ptr::null_mut()
        }
    }
}

/// Whether this library was built with the 32-bit NEON kernels.
#[unsafe(no_mangle)]
pub extern "system" fn Java_jp_nuits_echomuse_tts_ChibiTtsNative_nativeIsNeonEnabled(_env: *mut JNIEnv, _class: jclass) -> jboolean {
    if crate::NEON { JNI_TRUE } else { JNI_FALSE }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_panic_becomes_an_error() {
        assert_eq!(guarded(|| -> Result<(), String> { panic!("no {}", 1) }), Err("panic: no 1".into()));
        assert_eq!(guarded(|| Ok(3)), Ok(3));
    }

    #[test]
    fn a_zero_handle_is_safe() {
        let (env, null) = (std::ptr::null_mut(), std::ptr::null_mut());
        unsafe {
            Java_jp_nuits_echomuse_tts_ChibiTtsNative_nativeDestroy(env, null, 0);
            assert!(Java_jp_nuits_echomuse_tts_ChibiTtsNative_nativeSynthesize(env, null, 0, null, null, 1.0, 1.0).is_null());
        }
    }
}
