//! The engine on the real model and clips, which stay out of Git: CHIBI_ASR_MODEL is chibi-asr-int4.gguf and CHIBI_ASR_AUDIO
//! the folder of 16 kHz mono 16-bit clips. scripts/build_chibi_wakeword.py --test runs these when it finds both.
use std::path::Path;

use chibi_core::ops::log_softmax;
use chibi_wakeword::engine::Engine;

fn from_env(name: &str) -> String {
    std::env::var(name).unwrap_or_else(|_| panic!("set {name}"))
}

fn engine(rounded: bool) -> Engine {
    Engine::open(&from_env("CHIBI_ASR_MODEL"), rounded).unwrap()
}

/// The clip between 0.8 s of silence, since the model often misses a word that nothing comes before, and a second of it, so
/// that the clip's last chunk is completed.
fn clip(name: &str) -> Vec<i16> {
    let b = std::fs::read(Path::new(&from_env("CHIBI_ASR_AUDIO")).join(name)).unwrap();
    let data = b.windows(4).position(|w| w == b"data").unwrap() + 8;
    let speech = b[data..].chunks_exact(2).map(|s| i16::from_le_bytes([s[0], s[1]]));
    std::iter::repeat_n(0, 12800).chain(speech).chain([0; 16000]).collect()
}

/// Feeds the clip 640 samples at a time: the whole text, and the best score.
fn hear(engine: &mut Engine, pcm: &[i16]) -> (String, f32) {
    let (mut kana, mut best) = (String::new(), 0f32);
    for heard in pcm.chunks(640).filter_map(|c| engine.feed16k(c)) {
        kana += &heard.kana;
        best = best.max(heard.score.unwrap());
    }
    (kana, best)
}

#[test]
#[ignore = "needs the model and the clips"]
fn hears_the_wake_word_and_not_its_neighbour() {
    for rounded in [false, true] {
        let mut e = engine(rounded);
        assert!(e.set_target("キナコ"));
        for (name, is_target) in [("kinako.wav", true), ("kinako_timer.wav", true), ("kinoko_neg.wav", false), ("ohayo_neg.wav", false)] {
            let (kana, score) = hear(&mut e, &clip(name));
            println!("rounded {rounded} {name}: [{kana}] {score:.6}");
            assert_eq!(kana.contains("キナコ"), is_target, "{name}: {kana}");
            assert_eq!(score > 0.5, is_target, "{name}: {score}");
            e.reset();
        }
    }
}

/// Wherever the word falls against the chunks, it is heard and scored.
#[test]
#[ignore = "needs the model and the clips"]
fn a_word_across_two_chunks_still_scores() {
    let mut e = engine(true);
    e.set_target("キナコ");
    for shift in (0..10240).step_by(1280) {
        let pcm: Vec<i16> = std::iter::repeat_n(0, shift).chain(clip("kinako.wav")).collect();
        let (kana, score) = hear(&mut e, &pcm);
        println!("shift {shift}: [{kana}] {score:.6}");
        assert!(score > 0.5, "shift {shift}: {kana} {score}");
        e.reset();
    }
}

#[test]
#[ignore = "needs the model and the clips"]
fn hears_through_the_24k_resampler() {
    let mut e = engine(true);
    e.set_target("キナコ");
    let at16 = clip("kinako_timer.wav");
    let at24: Vec<i16> = (0..(at16.len() - 1) * 3 / 2).map(|n| {
        let (i, f) = (n * 2 / 3, (n * 2 % 3) as f32 / 3.0);
        (f32::from(at16[i]) * (1.0 - f) + f32::from(at16[i + 1]) * f) as i16
    }).collect();
    let heard: Vec<_> = at24.chunks(960).filter_map(|c| e.feed24k(c)).collect();
    let kana: String = heard.iter().map(|h| h.kana.as_str()).collect();
    let score = heard.iter().filter_map(|h| h.score).fold(0.0, f32::max);
    println!("[{kana}] {score:.6}");
    assert!(kana.contains("キナコ") && score > 0.5);
}

/// A minute without a reset gives what `stream`, whose positions and audio grow from the start, gives on the same audio.
#[test]
#[ignore = "needs the model and the clips"]
fn a_long_stream_matches_the_reference_one() {
    let e = engine(false);
    let m = e.model();
    let one: Vec<f32> = ["kinako_timer.wav", "kinoko_neg.wav", "ohayo_neg.wav"].iter()
        .flat_map(|n| clip(n)).map(|v| f32::from(v) / 32768.0).collect();
    let pcm: Vec<f32> = one.iter().copied().cycle().take(60 * 16000).collect();
    let (reads, advances) = m.live_span();
    let mut want = Vec::new();
    m.stream_kana_with(&pcm, &|| 0.0, &mut |x| {
        let rows = x.len() / m.c.d;
        if rows == m.c.chunk {
            let mut lp = m.kana_logits(x, rows);
            lp.chunks_exact_mut(m.c.n_tokens).for_each(log_softmax);
            want.push(lp);
        }
    });
    let mut live = m.live();
    let mut worst = 0f32;
    for (k, want) in want.iter().enumerate() {
        let got = m.live_chunk(&mut live, &pcm[k * advances..][..reads]);
        if k <= m.c.left {
            assert!(got == *want, "chunk {k}");
        }
        worst = got.iter().zip(want).fold(worst, |w, (a, b)| w.max((a.exp() - b.exp()).abs()));
    }
    println!("{} chunks, largest difference of a probability {worst:e}", want.len());
    assert!(want.len() > 90 && worst < 1e-2);
}

/// Of several spellings the one that fits best counts, and one the model cannot write leaves no score.
#[test]
#[ignore = "needs the model and the clips"]
fn the_best_of_several_spellings_counts() {
    let mut e = engine(false);
    let pcm = clip("kinako.wav");
    e.set_target("キナコ");
    let (_, alone) = hear(&mut e, &pcm);
    e.reset();
    assert!(e.set_target("ゾウサン,キナコ"));
    let (_, both) = hear(&mut e, &pcm);
    assert!(both >= alone - 1e-6, "{both} {alone}");
    assert!(!e.set_target("キナコ,Q"));
}

#[test]
#[ignore = "needs the model and the clips"]
fn a_reset_forgets() {
    let mut e = engine(true);
    e.set_target("キナコ");
    let pcm = clip("kinako_timer.wav");
    let first = hear(&mut e, &pcm);
    e.reset();
    assert_eq!(hear(&mut e, &pcm), first);
}

#[test]
fn a_file_that_is_no_model_is_an_error() {
    assert!(Engine::open(concat!(env!("CARGO_MANIFEST_DIR"), "/Cargo.toml"), true).is_err());
}
