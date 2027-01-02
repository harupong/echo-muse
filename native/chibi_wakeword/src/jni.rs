//! The native methods of `jp.nuits.echomuse.wakeword.ChibiWakeWordNative`:
//!
//! ```kotlin
//! object ChibiWakeWordNative {
//!     init { System.loadLibrary("chibi_wakeword") }
//!     @JvmStatic external fun nativeCreate(modelPath: String, useRounded: Boolean): Long
//!     @JvmStatic external fun nativeDestroy(handle: Long)
//!     @JvmStatic external fun nativeReset(handle: Long)
//!     @JvmStatic external fun nativeFeed24k(handle: Long, pcm24k: ShortArray, offset: Int, count: Int, targetKana: String): String?
//!     @JvmStatic external fun nativeIsNeonEnabled(): Boolean
//! }
//! ```
//!
//! Calls with one handle must not overlap: the caller holds a lock over each, `nativeDestroy` included. No method throws;
//! errors go to logcat under the tag ChibiWakeWord.
use std::panic::{AssertUnwindSafe, catch_unwind};

use jni_sys::{JNI_FALSE, JNI_TRUE, JNIEnv, jboolean, jclass, jint, jlong, jshortArray, jstring};

use crate::engine::{Engine, Heard};

struct Handle {
    engine: Engine,
    /// A feed panicked and left the state half written: only a reset makes it usable again.
    broken: bool,
}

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
        unsafe { __android_log_write(ERROR, c"ChibiWakeWord".as_ptr(), text.as_ptr()) };
    }
    #[cfg(not(target_os = "android"))]
    eprintln!("ChibiWakeWord: {message}");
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

/// `<kana>\t<score>`, or an empty string when no chunk was read. The score is empty without a target.
fn result_text(heard: Option<Heard>) -> String {
    heard.map_or(String::new(), |h| format!("{}\t{}", h.kana, h.score.map_or(String::new(), |s| format!("{s:.6}"))))
}

/// Loads chibi-asr's GGUF file. `use_rounded` takes the encoder's 8-bit-input kernels, about twice as fast as the exact
/// ones on NEON. Returns the handle, or 0 on error.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_jp_nuits_echomuse_wakeword_ChibiWakeWordNative_nativeCreate(
    env: *mut JNIEnv, _class: jclass, model_path: jstring, use_rounded: jboolean) -> jlong {
    let made = guarded(|| Engine::open(&unsafe { string(env, model_path) }, use_rounded != JNI_FALSE));
    match made {
        Ok(engine) => Box::into_raw(Box::new(Handle { engine, broken: false })) as usize as jlong,
        Err(e) => {
            log_error(&format!("nativeCreate: {e}"));
            0
        }
    }
}

/// Frees the handle and unmaps the model. 0 does nothing.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_jp_nuits_echomuse_wakeword_ChibiWakeWordNative_nativeDestroy(
    _env: *mut JNIEnv, _class: jclass, handle: jlong) {
    if handle != 0 {
        let freed = guarded(|| {
            drop(unsafe { Box::from_raw(handle as usize as *mut Handle) });
            Ok(())
        });
        if let Err(e) = freed {
            log_error(&format!("nativeDestroy: {e}"));
        }
    }
}

/// Forgets all audio and context; the model stays loaded. For after a detection or a break in the audio, not for silence.
/// 0 does nothing.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_jp_nuits_echomuse_wakeword_ChibiWakeWordNative_nativeReset(
    _env: *mut JNIEnv, _class: jclass, handle: jlong) {
    let Some(h) = (unsafe { (handle as usize as *mut Handle).as_mut() }) else { return };
    let reset = guarded(|| {
        h.engine.reset();
        Ok(())
    });
    h.broken = reset.is_err();
    if let Err(e) = reset {
        log_error(&format!("nativeReset: {e}"));
    }
}

/// Takes `count` samples of 24 kHz mono 16-bit audio from `offset` on, any number of them at a time, and resamples them to
/// 16 kHz. The first chunk is read once 685 ms have come in since creation or reset, and one more every 640 ms after it;
/// the call that completes a chunk runs the encoder and takes some 200 ms on the Echo Show 5, so this belongs on a thread
/// that is not the microphone's. A word that nothing comes before is often missed: feed at least 0.4 s of the audio before it.
/// A word is only read once its chunk is full: go on feeding for 0.7 s after speech ends.
///
/// Returns `""` when no chunk was completed; else `"<kana>\t<score>"`, where the kana (katakana, `_` between words) are those
/// that began in this chunk, so a word may come in two calls, and the score, 0 to 1 with 6 decimals, is how well
/// `target_kana` fits where it ends in this chunk (`ctc::spot`); it may have begun in the chunk before. The score is empty
/// when the target is, or when it has a character that is not among the model's katakana. `target_kana` may hold several
/// spellings with commas between them: the best score of them counts. Returns null on error: a bad
/// argument, or a failed inference, after which every call gives null until nativeReset.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_jp_nuits_echomuse_wakeword_ChibiWakeWordNative_nativeFeed24k(
    env: *mut JNIEnv, _class: jclass, handle: jlong, pcm24k: jshortArray, offset: jint, count: jint, target_kana: jstring) -> jstring {
    let Some(h) = (unsafe { (handle as usize as *mut Handle).as_mut() }) else {
        log_error("nativeFeed24k: the handle is 0");
        return std::ptr::null_mut();
    };
    if h.broken {
        return std::ptr::null_mut();
    }
    let audio = || {
        if pcm24k.is_null() {
            return Err("the audio is null".to_owned());
        }
        let len = unsafe { call!(env, GetArrayLength, pcm24k) };
        if offset < 0 || count < 0 || offset > len - count {
            return Err(format!("{count} samples from {offset} on are not within the {len} given"));
        }
        let mut pcm = vec![0i16; count as usize];
        unsafe { call!(env, GetShortArrayRegion, pcm24k, offset, count, pcm.as_mut_ptr()) };
        Ok((pcm, unsafe { string(env, target_kana) }))
    };
    let fed = guarded(audio).and_then(|(pcm, target)| {
        if target != h.engine.target() && !h.engine.set_target(&target) {
            log_error(&format!("nativeFeed24k: {target} has characters the model has no kana for, so it gets no score"));
        }
        let heard = guarded(|| Ok(result_text(h.engine.feed24k(&pcm))));
        h.broken = heard.is_err();
        heard
    });
    match fed {
        Ok(text) => {
            let units: Vec<u16> = text.encode_utf16().collect();
            unsafe { call!(env, NewString, units.as_ptr(), units.len() as jint) }
        }
        Err(e) => {
            log_error(&format!("nativeFeed24k: {e}"));
            std::ptr::null_mut()
        }
    }
}

/// Whether this library was built with the 32-bit NEON kernels, the rounded ones among them.
#[unsafe(no_mangle)]
pub extern "system" fn Java_jp_nuits_echomuse_wakeword_ChibiWakeWordNative_nativeIsNeonEnabled(
    _env: *mut JNIEnv, _class: jclass) -> jboolean {
    if chibi_core::NEON { JNI_TRUE } else { JNI_FALSE }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn result_text_tells_nothing_read_from_nothing_heard() {
        assert_eq!(result_text(None), "");
        assert_eq!(result_text(Some(Heard { kana: String::new(), score: None })), "\t");
        assert_eq!(result_text(Some(Heard { kana: "キナコ".into(), score: Some(0.75) })), "キナコ\t0.750000");
    }

    #[test]
    fn a_panic_becomes_an_error() {
        assert_eq!(guarded(|| -> Result<(), String> { panic!("no {}", 1) }), Err("panic: no 1".into()));
        assert_eq!(guarded(|| Ok(3)), Ok(3));
    }

    #[test]
    fn a_zero_handle_is_safe() {
        let (env, null) = (std::ptr::null_mut(), std::ptr::null_mut());
        unsafe {
            Java_jp_nuits_echomuse_wakeword_ChibiWakeWordNative_nativeDestroy(env, null, 0);
            Java_jp_nuits_echomuse_wakeword_ChibiWakeWordNative_nativeReset(env, null, 0);
            assert!(Java_jp_nuits_echomuse_wakeword_ChibiWakeWordNative_nativeFeed24k(env, null, 0, null, 0, 0, null).is_null());
        }
    }
}
