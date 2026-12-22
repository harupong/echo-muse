//! Kana wake-word listening for echo-muse: chibi-asr's streaming encoder and kana CTC head behind a small JNI interface
//! (`jni.rs`, whose comments are the contract with Kotlin's ChibiWakeWordNative).
pub mod ctc;
pub mod engine;
mod jni;
pub mod mapping;
pub mod resample;

// Without RUSTC_BOOTSTRAP=1 and the CPU flags, chibi-core silently builds its scalar code, several times too slow.
#[cfg(all(target_os = "android", target_arch = "arm"))]
const _: () = assert!(chibi_core::NEON, "built without the NEON kernels: use scripts/build_chibi_wakeword.py");
