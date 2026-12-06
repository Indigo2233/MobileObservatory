use mjsolex::{ColorMode, Error, SerReader};
use std::io::{Read, Seek};

const PHASES: usize = 7;
const MARGIN: usize = 8;

#[derive(Clone, Copy, Debug, PartialEq)]
pub(super) enum Issue {
    Clipped = 1,
    LowSignal,
    Unstable,
    TooFew,
}

type Edges = Result<(f64, f64), Issue>;

// Work in the spatial coordinate only. Each column is already integrated over
// wavelength by MJSol'Ex; a moving spectral line is never a mount error signal.
fn edges(columns: &[f64], height: usize) -> Edges {
    if columns.len() < 2 * MARGIN + 8 {
        return Err(Issue::TooFew);
    }
    // Ignore isolated hot pixels when choosing the contrast scale.
    let median3 = |v: &[f64]| v[0].min(v[1]).max(v[0].max(v[1]).min(v[2]));
    let peak = columns.windows(3).map(median3).fold(0_f64, f64::max);
    let threshold = (peak * 0.20).max(height as f64 * 256.0);
    let mut bright = columns.iter().enumerate().filter(|&(_, &x)| x > threshold);
    let (first, _) = bright.next().ok_or(Issue::LowSignal)?;
    let (last, _) = bright.next_back().ok_or(Issue::LowSignal)?;
    if first < MARGIN || columns.len() - 1 - last < MARGIN {
        return Err(Issue::Clipped);
    }
    if last - first + 1 < 8 {
        return Err(Issue::LowSignal);
    }
    // Clouds or multiple disjoint patches can produce a credible midpoint from
    // unrelated edges. Refuse a split chord instead of bridging the gap.
    let mut gap = 0;
    for &x in &columns[first..=last] {
        gap = if x <= threshold { gap + 1 } else { 0 };
        if gap >= 3 {
            return Err(Issue::Unstable);
        }
    }
    let crossing = |a: usize, b: usize| {
        a as f64 + (b as f64 - a as f64) * (threshold - columns[a]) / (columns[b] - columns[a])
    };
    Ok((crossing(first - 1, first), crossing(last, last + 1)))
}

pub(super) fn live_chord<R: Read + Seek>(mut reader: SerReader<R>) -> Result<Edges, Error> {
    let header = reader.header();
    let mut columns = vec![0.; header.width];
    reader.mono_column_sums(0, &mut columns)?;
    let mut levels = columns.clone();
    let lower_tail = levels.len() / 20;
    let (_, background, _) = levels.select_nth_unstable_by(lower_tail, f64::total_cmp);
    for column in &mut columns {
        *column -= *background;
    }
    Ok(edges(&columns, header.height))
}

fn consensus(samples: [Edges; 3]) -> Edges {
    let [(a, b), (c, d), (e, f)] = [samples[0]?, samples[1]?, samples[2]?];
    let mut centers = [(a + b) * 0.5, (c + d) * 0.5, (e + f) * 0.5];
    centers.sort_by(f64::total_cmp);
    if centers[2] - centers[0] > 2.0 {
        return Err(Issue::Unstable);
    }
    let mut left = [a, c, e];
    let mut right = [b, d, f];
    left.sort_by(f64::total_cmp);
    right.sort_by(f64::total_cmp);
    Ok((left[1], right[1]))
}

pub(super) fn profile<R: Read + Seek>(
    mut reader: SerReader<R>,
    first: u32,
    end: u32,
    mut progress: impl FnMut(f32) -> bool,
) -> Result<[Edges; PHASES], Error> {
    let header = reader.header();
    if header.color != ColorMode::Mono || header.trimmed || first >= end || end > header.frames {
        return Err(Error::InvalidSer(
            "invalid monochrome solar sweep or disk frame interval",
        ));
    }
    // Require distinct blank frames and nonoverlapping three-frame samples.
    let length = end - first;
    if first < 3 || length < 31 {
        return Ok([Err(Issue::TooFew); PHASES]);
    }
    let mut blank = vec![0.; header.width];
    let mut columns = vec![0.; header.width];
    for frame in [0, first / 2, first - 1] {
        if !progress(0.) {
            return Err(Error::Cancelled);
        }
        reader.mono_column_sums(frame, &mut columns)?;
        for (sum, value) in blank.iter_mut().zip(&columns) {
            *sum += value / 3.0;
        }
    }
    let mut result = [Err(Issue::TooFew); PHASES];
    for (phase, slot) in result.iter_mut().enumerate() {
        // Compare only 20–80% of the measured disk crossing. The short chord
        // around first/last contact is especially vulnerable to timing jitter.
        let frame = first + ((u64::from(length - 1) * (phase as u64 + 2)) / 10) as u32;
        let mut samples = [Err(Issue::LowSignal); 3];
        for (index, sample) in samples.iter_mut().enumerate() {
            if !progress((3 * phase + index) as f32 / (3 * PHASES) as f32) {
                return Err(Error::Cancelled);
            }
            reader.mono_column_sums(frame - 1 + index as u32, &mut columns)?;
            for (value, level) in columns.iter_mut().zip(&blank) {
                *value -= level;
            }
            *sample = edges(&columns, header.height);
        }
        *slot = consensus(samples);
    }
    if !progress(1.0) {
        return Err(Error::Cancelled);
    }
    Ok(result)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;

    // Time-dependent chord width and a tilted slit; a displacement translates
    // both edges. Move the absorption line independently in the wavelength axis.
    fn sweep(offset: isize, line_row: usize) -> SerReader<Cursor<Vec<u8>>> {
        let (width, height, frames) = (100, 8, 80);
        let mut bytes = vec![0; 178];
        bytes[..14].copy_from_slice(b"LUCAM-RECORDER");
        for (at, n) in [
            (22, 1_u32),
            (26, width),
            (30, height),
            (34, 8),
            (38, frames),
        ] {
            bytes[at..at + 4].copy_from_slice(&n.to_le_bytes());
        }
        for frame in 0..frames as isize {
            let half = 24 - (40 - frame).abs() / 2;
            let center = 44 + (frame - 10) / 6 + offset;
            for row in 0..height as usize {
                for x in 0..width as isize {
                    let lit = (10..70).contains(&frame) && (x - center).abs() <= half;
                    bytes.push(
                        14 + if lit {
                            if row == line_row { 15 } else { 130 }
                        } else {
                            0
                        },
                    );
                }
            }
        }
        SerReader::open(Cursor::new(bytes)).unwrap()
    }

    #[test]
    fn detects_spatial_translation_independently_of_chord_growth_and_line_shift() {
        let reference = profile(sweep(0, 1), 10, 70, |_| true).unwrap();
        let translated = profile(sweep(-4, 5), 10, 70, |_| true).unwrap();
        for (trial, actual) in reference.into_iter().zip(translated) {
            let (a, b) = trial.unwrap();
            let (c, d) = actual.unwrap();
            assert!((a - c - 4.).abs() < 1e-8 && (b - d - 4.).abs() < 1e-8);
        }
    }

    #[test]
    fn rejects_partial_disk_split_illumination_noise_and_motion_during_a_sample() {
        let mut columns = [0.; 64];
        columns[8..50].fill(5000.);
        assert!(edges(&columns, 8).is_ok());
        columns[24..30].fill(0.);
        assert_eq!(edges(&columns, 8), Err(Issue::Unstable));
        columns[..50].fill(5000.);
        assert_eq!(edges(&columns, 8), Err(Issue::Clipped));
        columns.fill(0.);
        columns[10] = 1e6;
        assert_eq!(edges(&columns, 8), Err(Issue::LowSignal));
        assert_eq!(
            consensus([Ok((10., 30.)), Ok((11., 31.)), Ok((14., 34.))]),
            Err(Issue::Unstable)
        );
    }

    #[test]
    fn rejects_short_sweeps_and_honors_cancel() {
        assert_eq!(
            profile(sweep(0, 0), 10, 18, |_| true).unwrap(),
            [Err(Issue::TooFew); PHASES]
        );
        assert!(matches!(
            profile(sweep(0, 0), 10, 70, |_| false),
            Err(Error::Cancelled)
        ));
    }
}
