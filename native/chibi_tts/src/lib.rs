//! Japanese speech for echo-muse: chibi-yomi (text to readings and pitch accent) and chibi-tts (those to audio) behind a
//! small JNI interface (`jni.rs`, whose comments are the contract with Kotlin's ChibiTtsNative).
pub mod engine;
pub mod frontend;
mod jni;
#[path = "../../chibi_wakeword/src/mapping.rs"]
pub mod mapping;

/// Whether the 32-bit NEON kernels are in this build.
pub const NEON: bool = cfg!(all(target_arch = "arm", target_feature = "neon", target_feature = "vfp4"));

// Without RUSTC_BOOTSTRAP=1 and the CPU flags, chibi-core silently builds its scalar code, several times too slow.
#[cfg(all(target_os = "android", target_arch = "arm"))]
const _: () = assert!(NEON, "built without the NEON kernels: use scripts/build_chibi_tts.py");
