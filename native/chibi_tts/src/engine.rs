//! Both models, loaded together, and the way from a text to its samples.
use chibi_core::gguf;
use chibi_tts::model::{Model as Tts, Options};
use chibi_yomi::layer1::layer1;
use chibi_yomi::model::Model as Yomi;
use chibi_yomi::words::Words;

use crate::frontend;
use crate::mapping::Mapping;

/// The rate the calls play at. A voice model of another rate would be spoken at the wrong pitch, so it is refused.
pub const SAMPLE_RATE: f32 = 24_000.0;

/// Left free of max_tokens, as js/tts.mjs does.
const SPARE_TOKENS: usize = 12;

/// Characters of a sentence, some 20 s; max_frames is 32 s of speech.
const LONGEST: usize = 120;

pub struct Engine {
    // The models borrow from the files, so they are dropped, in this order, before them.
    yomi: Yomi<'static>,
    tts: Tts<'static>,
    words: Words,
    _files: [Mapping; 2],
}

/// The mapping's bytes, for a model that is kept no longer than the mapping.
unsafe fn kept(file: &Mapping) -> &'static [u8] {
    unsafe { std::slice::from_raw_parts(file.bytes().as_ptr(), file.bytes().len()) }
}

fn checked(tts: &Tts) -> Result<(), String> {
    if tts.config.sample_rate != SAMPLE_RATE {
        return Err(format!("the voice model speaks at {} Hz, not {SAMPLE_RATE}", tts.config.sample_rate));
    }
    if tts.config.voices.is_empty() {
        return Err("the voice model has no voices".into());
    }
    Ok(())
}

/// The names of the voices in a chibi-tts file, which is loaded and dropped for it.
pub fn voices(tts_path: &str) -> Result<Vec<String>, String> {
    let file = Mapping::open(tts_path)?;
    let tts = Tts::new(&gguf::read(file.bytes())?)?;
    checked(&tts)?;
    Ok(tts.config.voices.clone())
}

impl Engine {
    /// `words_path` is chibi-yomi's dictionary of English words; empty for none.
    pub fn open(yomi_path: &str, tts_path: &str, words_path: &str) -> Result<Engine, String> {
        let files = [Mapping::open(yomi_path)?, Mapping::open(tts_path)?];
        let yomi = Yomi::new(&gguf::read(unsafe { kept(&files[0]) })?)?;
        let tts = Tts::new(&gguf::read(unsafe { kept(&files[1]) })?)?;
        checked(&tts)?;
        let mut words = Words::default();
        if !words_path.is_empty() {
            words.load(&std::fs::read_to_string(words_path).map_err(|e| format!("{words_path}: {e}"))?)?;
        }
        Ok(Engine { yomi, tts, words, _files: files })
    }

    /// The voice of that name, else the first.
    pub fn voice(&self, name: &str) -> usize {
        self.tts.config.voices.iter().position(|v| v == name).unwrap_or(0)
    }

    /// The samples of an NFKC text, about -1 to 1; none if there is nothing to pronounce.
    pub fn speak(&self, text: &str, voice: usize, speed: f32) -> Result<Vec<f32>, String> {
        let mut audio = Vec::new();
        for sentence in frontend::sentences(&frontend::finished(text)) {
            self.sentence(&sentence, voice, speed, &mut audio)?;
        }
        Ok(audio)
    }

    fn sentence(&self, sentence: &str, voice: usize, speed: f32, audio: &mut Vec<f32>) -> Result<(), String> {
        if sentence.chars().count() > LONGEST {
            return self.parts(sentence, voice, speed, audio);
        }
        let text = self.words.substitute(sentence);
        let read = self.yomi.read(&text)?;
        // What it cannot take is the text's doing: a script without readings, such as Hangul, or a lone ー.
        let Ok(layer) = layer1(&text, &read.tokens, &read.long) else {
            return Ok(());
        };
        let config = &self.tts.config;
        let Some((ids, stress)) = frontend::from_layer1(&config.symbols, &layer.symbols, &layer.pitch, config.pitch_values) else {
            return Ok(());
        };
        if ids.len() > config.max_tokens - SPARE_TOKENS {
            return self.parts(sentence, voice, speed, audio);
        }
        let options = Options { voice, speed, pitch_shift: 0.0, pitch_range: 1.0, seed: 0 };
        audio.extend(self.tts.synthesize(&ids, &stress, &options, None, None)?.audio);
        Ok(())
    }

    fn parts(&self, sentence: &str, voice: usize, speed: f32, audio: &mut Vec<f32>) -> Result<(), String> {
        frontend::shorter(sentence).iter().try_for_each(|part| self.sentence(part, voice, speed, audio))
    }
}

/// 16-bit little-endian samples of `audio` times `gain`; what is then beyond full scale is clipped.
pub fn pcm16(audio: &[f32], gain: f32) -> Vec<u8> {
    audio.iter().flat_map(|v| (((v * gain).clamp(-1.0, 1.0) * 32767.0).round() as i16).to_le_bytes()).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pcm_is_scaled_clipped_and_little_endian() {
        assert_eq!(pcm16(&[0.0, 1.0, -1.0, 2.0, -2.0, f32::NAN], 0.5), [0, 0, 0, 64, 0, 192, 255, 127, 1, 128, 0, 0]);
    }
}
