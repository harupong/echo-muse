//! 24 kHz to 16 kHz: twice the rate, a low-pass at 48 kHz, and every third sample. The filter is a Kaiser-windowed sinc that
//! passes up to 6.6 kHz and is 60 dB down from 8 kHz, so nothing folds back into the speech band.
use std::f64::consts::PI;

/// Taps of each of the two phases; the delay is TAPS / 2 input samples, 1.33 ms.
const TAPS: usize = 64;
const CUTOFF_HZ: f64 = 7300.0;
const KAISER_BETA: f64 = 5.65;

pub struct Resampler {
    /// phases[p][k] multiplies the input sample k before the newest one the output reads.
    phases: [[f32; TAPS]; 2],
    /// The last TAPS - 1 input samples already read, and then those not read yet.
    held: Vec<f32>,
    /// The 48 kHz position of the next output, counted from the first sample not read yet.
    next: usize,
}

/// The modified Bessel function of order 0.
fn bessel(x: f64) -> f64 {
    let (mut sum, mut term) = (1.0, 1.0);
    for k in 1..40 {
        term *= (x / 2.0 / k as f64).powi(2);
        sum += term;
    }
    sum
}

impl Default for Resampler {
    fn default() -> Self {
        Self::new()
    }
}

impl Resampler {
    pub fn new() -> Resampler {
        let middle = TAPS as f64 - 0.5;
        let tap = |n: usize| {
            let t = n as f64 - middle;
            let x = 2.0 * PI * CUTOFF_HZ / 48000.0 * t;
            x.sin() / x * bessel(KAISER_BETA * (1.0 - (t / middle).powi(2)).max(0.0).sqrt())
        };
        let phases = std::array::from_fn(|p| {
            let taps: [f64; TAPS] = std::array::from_fn(|k| tap(2 * k + p));
            let sum: f64 = taps.iter().sum();
            taps.map(|v| (v / sum) as f32)
        });
        Resampler { phases, held: vec![0.0; TAPS - 1], next: 0 }
    }

    /// Reads `input` at 24 kHz and appends to `out`, in -1..1 at 16 kHz, every sample it completes. However the audio is cut
    /// into calls, the outputs are the same.
    pub fn feed(&mut self, input: &[i16], out: &mut Vec<f32>) {
        self.held.extend(input.iter().map(|&v| f32::from(v) / 32768.0));
        while self.next / 2 < input.len() {
            let newest = self.next / 2;
            let read = &self.held[newest..newest + TAPS];
            out.push(self.phases[self.next % 2].iter().zip(read.iter().rev()).map(|(a, b)| a * b).sum());
            self.next += 3;
        }
        self.next -= 2 * input.len();
        self.held.drain(..input.len());
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tone(hz: f64, count: usize) -> Vec<i16> {
        (0..count).map(|n| (16000.0 * (2.0 * PI * hz * n as f64 / 24000.0).sin()) as i16).collect()
    }

    fn level(hz: f64) -> f64 {
        let mut out = Vec::new();
        Resampler::new().feed(&tone(hz, 24000), &mut out);
        let steady = &out[200..];
        (steady.iter().map(|v| f64::from(*v).powi(2)).sum::<f64>() / steady.len() as f64).sqrt() / (16000.0 / 32768.0 / 2f64.sqrt())
    }

    #[test]
    fn a_second_gives_a_second() {
        let mut out = Vec::new();
        Resampler::new().feed(&tone(440.0, 24000), &mut out);
        assert_eq!(out.len(), 16000);
    }

    #[test]
    fn passes_speech_and_stops_what_would_fold() {
        for hz in [100.0, 1000.0, 4000.0, 6500.0] {
            assert!((level(hz) - 1.0).abs() < 0.01, "{hz} Hz came out at {}", level(hz));
        }
        for hz in [8100.0, 9000.0, 11000.0] {
            assert!(level(hz) < 0.0015, "{hz} Hz came out at {}", level(hz));
        }
    }

    #[test]
    fn a_tone_keeps_its_frequency_and_delay() {
        let mut out = Vec::new();
        Resampler::new().feed(&tone(1000.0, 24000), &mut out);
        let delay = (TAPS as f64 - 0.5) / 48000.0;
        for (n, v) in out.iter().enumerate().skip(200) {
            let want = 16000.0 / 32768.0 * (2.0 * PI * 1000.0 * (n as f64 / 16000.0 - delay)).sin();
            assert!((f64::from(*v) - want).abs() < 0.003, "sample {n}: {v}, not {want}");
        }
    }

    #[test]
    fn cuts_do_not_change_the_output() {
        let input = tone(700.0, 5000);
        let mut whole = Vec::new();
        Resampler::new().feed(&input, &mut whole);
        for size in [1, 2, 7, 960, 1021] {
            let (mut r, mut out) = (Resampler::new(), Vec::new());
            input.chunks(size).for_each(|c| r.feed(c, &mut out));
            assert_eq!(out, whole, "{size} samples at a time");
        }
    }
}
