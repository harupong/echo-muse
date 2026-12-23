//! On the real models: CHIBI_TTS_MODELS is a folder with the two GGUF files and words.tsv.
use std::path::PathBuf;

use chibi_tts_jni::engine::{Engine, voices};

fn path(name: &str) -> String {
    let folder = PathBuf::from(std::env::var("CHIBI_TTS_MODELS").expect("CHIBI_TTS_MODELS"));
    folder.join(name).to_str().unwrap().to_owned()
}

fn engine() -> Engine {
    Engine::open(&path("chibi-yomi-int4.gguf"), &path("chibi-tts-int4.gguf"), &path("words.tsv")).unwrap()
}

#[test]
#[ignore = "needs CHIBI_TTS_MODELS"]
fn the_file_names_its_voices() {
    assert_eq!(voices(&path("chibi-tts-int4.gguf")).unwrap(), ["yamato", "mio"]);
    assert!(voices(&path("chibi-yomi-int4.gguf")).is_err());
    assert!(voices(&path("words.tsv")).is_err());
}

#[test]
#[ignore = "needs CHIBI_TTS_MODELS"]
fn speech_has_a_likely_length_and_voices_differ() {
    let engine = engine();
    let text = "明日の東京は、午前中は晴れて、午後から少し雲が増えそうです。";
    let yamato = engine.speak(text, engine.voice("yamato"), 1.0).unwrap();
    let seconds = yamato.len() as f32 / 24_000.0;
    assert!((3.0..8.0).contains(&seconds), "{seconds} s");
    assert!(yamato.iter().all(|v| v.is_finite()) && yamato.iter().any(|v| v.abs() > 0.1));
    assert_ne!(yamato, engine.speak(text, engine.voice("mio"), 1.0).unwrap());
    assert_eq!(yamato, engine.speak(text, engine.voice("nobody"), 1.0).unwrap());
    assert!(engine.speak(text, 0, 2.0).unwrap().len() < yamato.len() * 3 / 4);
}

#[test]
#[ignore = "needs CHIBI_TTS_MODELS"]
fn odd_texts_are_spoken_or_silent_but_no_error() {
    let engine = engine();
    for text in ["", "。", "、", "...", " ", "()"] {
        assert!(engine.speak(text, 0, 1.0).unwrap().is_empty(), "{text}");
    }
    for text in ["うん", "えっと、", "WiFi", "Good morning", "23.5℃", "10:30", "안녕", "ッ", "ー", "100km/hです", "A", "😀はい", "〜", "1,234円"] {
        let audio = engine.speak(text, 0, 1.0).unwrap_or_else(|e| panic!("{text}: {e}"));
        println!("{text}: {:.2} s", audio.len() as f32 / 24_000.0);
    }
    // Longer than either model takes at once.
    let audio = engine.speak(&"あいうえお".repeat(90), 0, 1.0).unwrap();
    assert!(audio.len() > 24_000 * 30);
}
