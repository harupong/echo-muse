//! js/frontend.js of chibi-runtime in Rust: sentences, finished, shorter, and layer 1 to the model's ids (rule devoice-v2).
const MORA_END: [&str; 12] = ["a", "i", "u", "e", "o", "A", "I", "U", "E", "O", "N", "cl"];
const VOICELESS: [&str; 15] = ["k", "s", "t", "h", "p", "f", "sh", "ch", "ts", "ky", "hy", "py", "fy", "ty", "kw"];
const FRICATIVES: [&str; 6] = ["s", "sh", "h", "f", "hy", "fy"];
const FINAL: [&str; 4] = ["_", "?", "!", "<eos>"];
const SPECIALS: [&str; 8] = ["<pad>", "<bos>", "<eos>", "<sp>", "<unk>", "_", "?", "!"];
const ENDS: &str = "。．！？!?…";
const OPENING: &str = "「『（(【〈《“‘";
const CLOSING: &str = "」』）)】〉》\"'”’";

struct Mora {
    onset: Vec<String>,
    end: usize,
    pitch: u8,
    after: String,
}

/// The vowels i and u that are whispered between voiceless consonants, in upper case.
fn devoice(symbols: &[String], stress: &[u8], phones: &dyn Fn(&str) -> bool) -> Vec<String> {
    let mut morae: Vec<Mora> = Vec::new();
    let mut onset = Vec::new();
    for (i, s) in symbols.iter().enumerate() {
        if matches!(s.as_str(), "<sp>" | "<eos>" | "_" | "?" | "!") {
            if let Some(last) = morae.last_mut() {
                if last.after.is_empty() || last.after == "<sp>" { last.after = s.clone(); }
            }
        } else if MORA_END.contains(&s.as_str()) {
            morae.push(Mora { onset: std::mem::take(&mut onset), end: i, pitch: stress[i], after: String::new() });
        } else if phones(s) {
            onset.push(s.clone());
        }
    }
    let mut done = vec![false; morae.len()];
    let has = |set: &[&str], s: Option<&String>| s.is_some_and(|s| set.contains(&s.as_str()));
    let candidate = |m: &Mora| matches!(symbols[m.end].as_str(), "i" | "u") && has(&VOICELESS, m.onset.last());
    let can_go = |k: usize| {
        let m = &morae[k];
        if FINAL.contains(&m.after.as_str()) || k + 1 == morae.len() {
            return m.onset.last().is_some_and(|s| s == "s") && symbols[m.end] == "u";
        }
        let next = &morae[k + 1];
        m.pitch != 3 && symbols[next.end] != "cl" && has(&VOICELESS, next.onset.first())
    };
    let mut k = 0;
    while k < morae.len() {
        if !candidate(&morae[k]) || (k > 0 && done[k - 1]) || !can_go(k) { k += 1; continue; }
        if k + 1 < morae.len() && !FINAL.contains(&morae[k].after.as_str()) && has(&FRICATIVES, morae[k + 1].onset.first())
            && candidate(&morae[k + 1]) && can_go(k + 1) {
            done[k + 1] = true;
            k += 2;
            continue;
        }
        done[k] = true;
        k += 1;
    }
    let mut out = symbols.to_vec();
    for (m, d) in morae.iter().zip(&done) {
        if *d { out[m.end] = out[m.end].to_uppercase(); }
    }
    out
}

/// Layer 1 -> the ids and pitch marks, or None if there is nothing to pronounce.
pub fn from_layer1(inventory: &[String], layer: &[String], pitch: &[u8], levels: usize) -> Option<(Vec<usize>, Vec<usize>)> {
    let id = |s: &str| inventory.iter().position(|v| v == s);
    let named: Vec<String> = layer.iter().map(|s| if id(s).is_some() { s.clone() } else { "<unk>".into() }).collect();
    let phones = |s: &str| !SPECIALS.contains(&s) && id(s).is_some();
    if !named.iter().any(|s| phones(s) || s == "<unk>") { return None; }
    let stress = pitch.iter().map(|&p| if levels != 4 && p == 3 { 2 } else { p as usize }).collect();
    Some((devoice(&named, pitch, &phones).iter().map(|s| id(s).unwrap()).collect(), stress))
}

/// The text's sentences that have something to say, each with its closing brackets.
pub fn sentences(text: &str) -> Vec<String> {
    let mut parts: Vec<String> = Vec::new();
    for line in text.split(['\r', '\n']).filter(|l| !l.is_empty()) {
        let chars: Vec<char> = line.split_whitespace().collect::<Vec<_>>().join(" ").chars().collect();
        let (mut current, mut depth, mut ended) = (String::new(), 0, false);
        for (i, &c) in chars.iter().enumerate() {
            if ended && (CLOSING.contains(c) || ENDS.contains(c)) {
                parts.last_mut().unwrap().push(c);
                continue;
            }
            ended = false;
            current.push(c);
            let point = c == '．' && i > 0 && i + 1 < chars.len() && chars[i - 1].is_numeric() && chars[i + 1].is_numeric();
            if OPENING.contains(c) { depth += 1; }
            else if CLOSING.contains(c) && depth > 0 { depth -= 1; }
            else if ENDS.contains(c) && depth == 0 && !point { parts.push(std::mem::take(&mut current)); ended = true; }
        }
        if !current.trim().is_empty() { parts.push(current); }
    }
    let spoken = |p: &str| p.chars().any(char::is_alphanumeric);
    let mut merged: Vec<String> = Vec::new();
    for p in parts {
        if !merged.is_empty() && !spoken(&p) { merged.last_mut().unwrap().push_str(&p); } else { merged.push(p); }
    }
    merged.into_iter().filter(|p| spoken(p)).map(|p| p.trim().to_string()).collect()
}

/// The text with 。 where it ends without punctuation: the models have seen no sentence that just stops.
pub fn finished(text: &str) -> String {
    let body = text.trim_end();
    let last = body.trim_end_matches(|c| CLOSING.contains(c)).chars().last();
    if body.is_empty() || last.is_some_and(|c| ENDS.contains(c) || "、，,".contains(c)) { text.into() } else { format!("{body}。") }
}

/// Pieces after 、 and the like, each of at least `least` characters.

/// Smaller pieces of a sentence too long for the model: after 、 and the like, else two halves.
pub fn shorter(text: &str) -> Vec<String> {
    let pieces: Vec<String> = text.split_inclusive(['、', '，', ',', '；', ';', '：', ':']).map(str::to_owned).collect();
    if pieces.len() > 1 {
        return pieces;
    }
    let chars: Vec<char> = text.chars().collect();
    if chars.len() < 2 {
        return Vec::new();
    }
    let (a, b) = chars.split_at(chars.len().div_ceil(2));
    vec![a.iter().collect(), b.iter().collect()]
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sentences_end_at_their_marks() {
        assert_eq!(sentences("はい。「そう。」ね！？\n…\n3．5度です"), ["はい。", "「そう。」ね！？…", "3．5度です"]);
        assert!(sentences("。、！").is_empty());
    }

    #[test]
    fn only_a_text_without_an_end_gets_one() {
        assert_eq!(finished("はい"), "はい。");
        assert_eq!(finished("はい、"), "はい、");
        assert_eq!(finished("「はい。」"), "「はい。」");
        assert_eq!(finished(""), "");
    }

    #[test]
    fn shorter_pieces_keep_the_whole_text() {
        assert_eq!(shorter("あ、い、う"), ["あ、", "い、", "う"]);
        assert_eq!(shorter("あいう"), ["あい", "う"]);
        assert!(shorter("あ").is_empty());
    }
}
