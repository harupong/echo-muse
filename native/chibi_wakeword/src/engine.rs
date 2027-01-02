//! A model file, and one microphone's audio being read by it chunk by chunk.
use chibi_asr::live::Live;
use chibi_asr::model::Model;
use chibi_core::gguf;

use crate::ctc::{BLANK, Greedy, spot, tokenize};
use crate::mapping::Mapping;
use crate::resample::Resampler;

/// What the chunks read by one call gave.
pub struct Heard {
    /// The kana whose first frame lies in them, `_` between words; often empty.
    pub kana: String,
    /// The best `spot` of the target over them; None without a target.
    pub score: Option<f32>,
}

/// What has been heard so far.
struct State {
    resampler: Resampler,
    /// 16 kHz audio from the next chunk's first sample on.
    pending: Vec<f32>,
    live: Live,
    greedy: Greedy,
    /// The log-probabilities of the chunk before the next one, for a target that straddles the two; empty at the start.
    before: Vec<f32>,
}

impl State {
    fn new(model: &Model) -> State {
        State { resampler: Resampler::new(), pending: Vec::new(), live: model.live(), greedy: Greedy::default(), before: Vec::new() }
    }
}

pub struct Engine {
    state: State,
    /// The word as set, and the tokens of each of its spellings.
    target: (String, Option<Vec<Vec<usize>>>),
    // Declared before the file it reads its weights from, and so dropped before it.
    model: Model<'static>,
    _file: Mapping,
}

impl Engine {
    /// Maps the GGUF file at `path`. It must not change while the engine lives: replace a model by renaming a new file over
    /// it, never by writing into it.
    pub fn open(path: &str, rounded: bool) -> Result<Engine, String> {
        let file = Mapping::open(path)?;
        // The mapping stays at its address when `file` moves, and outlives `model` in Engine.
        let bytes: &'static [u8] = unsafe { std::slice::from_raw_parts(file.bytes().as_ptr(), file.bytes().len()) };
        let mut model = Model::new(&gguf::read(bytes)?)?;
        if model.tokens.get(BLANK).map(String::as_str) != Some("<blank>") {
            return Err("the first kana token is not <blank>".into());
        }
        if rounded {
            model.round_encoder_inputs();
        }
        Ok(Engine { state: State::new(&model), target: (String::new(), Some(Vec::new())), model, _file: file })
    }

    pub fn model(&self) -> &Model<'static> {
        &self.model
    }

    /// Forgets everything heard; the model stays loaded.
    pub fn reset(&mut self) {
        self.state = State::new(&self.model);
    }

    /// Sets the word `feed` scores, empty for none: one spelling, or several with commas between them, of which the one that
    /// fits best gives the score. False when one has a character the model has no token for: the word then gets no score.
    pub fn set_target(&mut self, target: &str) -> bool {
        if self.target.0 != target {
            self.target = (target.to_owned(), target.split(',').filter(|t| !t.is_empty()).map(|t| tokenize(t, &self.model.tokens)).collect());
        }
        self.target.1.is_some()
    }

    pub fn target(&self) -> &str {
        &self.target.0
    }

    /// Takes 24 kHz audio, and reads the chunks it completes; None when it completes none.
    pub fn feed24k(&mut self, pcm: &[i16]) -> Option<Heard> {
        self.state.resampler.feed(pcm, &mut self.state.pending);
        self.read()
    }

    /// `feed24k` for audio already at 16 kHz.
    pub fn feed16k(&mut self, pcm: &[i16]) -> Option<Heard> {
        self.state.pending.extend(pcm.iter().map(|&v| f32::from(v) / 32768.0));
        self.read()
    }

    fn read(&mut self) -> Option<Heard> {
        let (model, state) = (&self.model, &mut self.state);
        let (reads, advances) = model.live_span();
        let v = model.c.n_tokens;
        let target = self.target.1.as_deref().filter(|t| !t.is_empty());
        let mut heard: Option<Heard> = None;
        while state.pending.len() >= reads {
            let lp = model.live_chunk(&mut state.live, &state.pending[..reads]);
            state.pending.drain(..advances);
            let heard = heard.get_or_insert(Heard { kana: String::new(), score: None });
            let mut ids = Vec::new();
            state.greedy.read(&lp, v, &mut ids);
            heard.kana.extend(ids.iter().map(|&id| model.tokens[id].as_str()));
            let fresh = lp.len() / v;
            let mut both = std::mem::take(&mut state.before);
            both.extend_from_slice(&lp);
            if let Some(target) = target {
                let score = target.iter().map(|t| spot(&both, v, t, fresh)).fold(0.0, f32::max);
                heard.score = Some(heard.score.map_or(score, |s| s.max(score)));
            }
            state.before = lp;
        }
        heard
    }
}
