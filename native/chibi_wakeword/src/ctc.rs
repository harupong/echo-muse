//! What is read out of the kana CTC head: the greedy text, and how well a given word fits.

/// The blank's id in chibi-asr's kana tokens.
pub const BLANK: usize = 0;

/// The greedy CTC text across calls: a token is given once, at the first frame of its run.
#[derive(Default)]
pub struct Greedy {
    last: usize,
}

impl Greedy {
    /// Reads log-probabilities [frames, v] and appends the tokens that start in them.
    pub fn read(&mut self, lp: &[f32], v: usize, out: &mut Vec<usize>) {
        for row in lp.chunks_exact(v) {
            let best = row.iter().enumerate().fold(0, |b, (i, p)| if *p > row[b] { i } else { b });
            if best != BLANK && best != self.last {
                out.push(best);
            }
            self.last = best;
        }
    }
}

/// `text` as token ids, or None when it has a character that is no token of the model.
pub fn tokenize(text: &str, tokens: &[String]) -> Option<Vec<usize>> {
    text.chars().map(|c| tokens.iter().position(|t| t.chars().eq([c]))).collect()
}

/// How well `target` fits somewhere in the log-probabilities [frames, v], 0 to 1: the probability of the best CTC path that
/// starts on its first token at any frame and ends on its last token within the last `fresh` frames, to the power of
/// 1 / the number of tokens. That is the geometric mean over the tokens, so words of different lengths compare.
pub fn spot(lp: &[f32], v: usize, target: &[usize], fresh: usize) -> f32 {
    if target.is_empty() {
        return 0.0;
    }
    // States 2k are the tokens and 2k + 1 the blanks between them.
    let states = 2 * target.len() - 1;
    let mut path = vec![f32::NEG_INFINITY; states];
    let mut next = path.clone();
    let mut best = f32::NEG_INFINITY;
    let frames = lp.len() / v;
    for (f, row) in lp.chunks_exact(v).enumerate() {
        for s in 0..states {
            let mut from = path[s];
            if s == 0 {
                from = 0.0; // Starting here is never worse than having started before.
            } else {
                from = from.max(path[s - 1]);
                if s % 2 == 0 && target[s / 2] != target[s / 2 - 1] {
                    from = from.max(path[s - 2]);
                }
            }
            next[s] = from + row[if s % 2 == 0 { target[s / 2] } else { BLANK }];
        }
        std::mem::swap(&mut path, &mut next);
        if f + fresh >= frames {
            best = best.max(path[states - 1]);
        }
    }
    (best / target.len() as f32).exp()
}

#[cfg(test)]
mod tests {
    use super::*;

    const V: usize = 4;

    /// Frames whose best token has probability `p` and the others share the rest.
    fn frames(best: &[(usize, f32)]) -> Vec<f32> {
        best.iter().flat_map(|&(b, p)| (0..V).map(move |i| if i == b { p } else { (1.0 - p) / (V - 1) as f32 }.ln())).collect()
    }

    fn close(got: f32, want: f32) {
        assert!((got - want).abs() < 1e-5, "{got}, not {want}");
    }

    #[test]
    fn greedy_joins_runs_across_calls() {
        let lp = frames(&[(0, 0.9), (1, 0.9), (1, 0.9), (2, 0.9), (0, 0.9), (2, 0.9), (2, 0.9), (0, 0.9)]);
        for cut in 0..=8 {
            let (mut g, mut out) = (Greedy::default(), Vec::new());
            g.read(&lp[..cut * V], V, &mut out);
            g.read(&lp[cut * V..], V, &mut out);
            assert_eq!(out, [1, 2, 2], "cut at {cut}");
        }
    }

    #[test]
    fn tokenize_wants_every_character() {
        let tokens: Vec<String> = ["<blank>", "_", "キ", "ナ", "コ"].map(String::from).to_vec();
        assert_eq!(tokenize("キナコ", &tokens), Some(vec![2, 3, 4]));
        assert_eq!(tokenize("", &tokens), Some(vec![]));
        assert_eq!(tokenize("きなこ", &tokens), None);
        assert_eq!(tokenize("<blank>", &tokens), None);
    }

    #[test]
    fn spot_is_the_geometric_mean_over_the_tokens() {
        let lp = frames(&[(3, 0.7), (1, 0.8), (2, 0.5), (3, 0.9), (0, 0.9)]);
        close(spot(&lp, V, &[1, 2, 3], 5), (0.8f32 * 0.5 * 0.9).powf(1.0 / 3.0));
        close(spot(&lp, V, &[2], 5), 0.5);
        // A blank within the word is on its path.
        let lp = frames(&[(1, 0.8), (0, 0.6), (2, 0.5)]);
        close(spot(&lp, V, &[1, 2], 3), (0.8f32 * 0.6 * 0.5).sqrt());
    }

    #[test]
    fn spot_wants_a_blank_between_equal_tokens() {
        let run = frames(&[(1, 0.9), (1, 0.9), (1, 0.9)]);
        let split = frames(&[(1, 0.9), (0, 0.9), (1, 0.9)]);
        close(spot(&split, V, &[1, 1], 3), 0.9f32.powf(1.5));
        assert!(spot(&run, V, &[1, 1], 3) < 0.2);
        assert!(spot(&run[..2 * V], V, &[1, 1], 2) == 0.0);
    }

    #[test]
    fn spot_counts_a_word_only_where_it_ends() {
        let lp = frames(&[(0, 0.97), (1, 0.97), (2, 0.97), (0, 0.97), (0, 0.97)]);
        assert!(spot(&lp, V, &[1, 2], 3) > 0.9);
        assert!(spot(&lp, V, &[1, 2], 2) < 0.2);
        assert_eq!(spot(&lp, V, &[], 5), 0.0);
        assert_eq!(spot(&[], V, &[1], 5), 0.0);
    }
}
