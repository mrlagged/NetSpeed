//! Motor sem estado global. O Kotlin possui um quadro privado por sessão.

const FAST: i64 = 1_000;
const SLOW: i64 = 5_000;
const IDLE_MS: i64 = 10_000;
const BASE: i64 = 0;
const OK: i64 = 1;
const UNAVAILABLE: i64 = 2;

// Engine.kt: [down, up, sessão, intervalo, estado, combinado | ms, rx, tx, modo, ocioso desde].
// ms = -1 invalida a base sem apagar a sessão. O prefixo público é uma cópia reutilizável.
const LEN: usize = 11;
type Frame = [i64; LEN];

fn rate(bytes: i128, elapsed_ms: i64) -> i64 {
    (bytes * 1_000 / i128::from(elapsed_ms)).min(i128::from(i64::MAX)) as i64
}

fn sample(frame: &mut Frame, rx: i64, tx: i64, ms: i64, mode: i32) {
    let [_, _, session, _, _, _, prev_ms, prev_rx, prev_tx, prev_mode, idle_since] = *frame;
    let mode = i64::from(mode);
    let mut delay = if mode == 2 { SLOW } else { FAST };

    if rx < 0 || tx < 0 || ms < 0 || !(0..=2).contains(&mode) {
        *frame = [0, 0, session, delay, UNAVAILABLE, 0, -1, 0, 0, 0, 0];
        return;
    }
    if prev_ms < 0 || ms <= prev_ms || rx < prev_rx || tx < prev_tx || mode != prev_mode {
        *frame = [0, 0, session, delay, BASE, 0, ms, rx, tx, mode, ms];
        return;
    }

    let elapsed = ms - prev_ms;
    let down = i128::from(rx) - i128::from(prev_rx);
    let up = i128::from(tx) - i128::from(prev_tx);
    // Somar antes da divisão preserva frações e evita saturação prematura em intervalos longos.
    let total = down + up;
    let session = (i128::from(session) + total).min(i128::from(i64::MAX)) as i64;
    let idle_since = if total == 0 { idle_since } else { ms };
    if mode == 0 && ms.saturating_sub(idle_since) >= IDLE_MS {
        delay = SLOW;
    }
    *frame = [
        rate(down, elapsed),
        rate(up, elapsed),
        session,
        delay,
        OK,
        rate(total, elapsed),
        ms,
        rx,
        tx,
        mode,
        idle_since,
    ];
}

fn scale(bytes_per_sec: i64, bits: bool) -> i64 {
    // 1 centésimo: 1_000 / 100 B/s ou 1_000_000 / (8 * 100) B/s. Empates para cima.
    let unit: i128 = if bits { 1_250 } else { 10 };
    ((i128::from(bytes_per_sec.max(0)) + unit / 2) / unit) as i64
}

mod jni {
    use super::{sample, scale, LEN};
    use std::ffi::c_void;

    type Object = *mut c_void;
    type Env = *mut *const Functions;

    // Prefixo de JNINativeInterface_ (JNI Functions, índices de linkage). Os slots
    // omitidos têm tamanho de ponteiro nas ABIs Android e nunca são chamados.
    #[repr(C)]
    pub struct Functions {
        _before_length: [*const c_void; 171],
        length: unsafe extern "system" fn(Env, Object) -> i32,
        _before_get: [*const c_void; 204 - 171 - 1],
        get: unsafe extern "system" fn(Env, Object, i32, i32, *mut i64),
        _before_set: [*const c_void; 212 - 204 - 1],
        set: unsafe extern "system" fn(Env, Object, i32, i32, *const i64),
        _before_check: [*const c_void; 228 - 212 - 1],
        check: unsafe extern "system" fn(Env) -> u8,
    }

    /// NativeEngine.sample([JJJJI)Z
    ///
    /// # Safety
    /// A VM fornece o JNIEnv da thread e um jlongArray local válido durante a chamada.
    #[no_mangle]
    pub unsafe extern "system" fn Java_io_github_mrlagged_netspeed_NativeEngine_sample(
        env: Env,
        _receiver: Object,
        array: Object,
        rx: i64,
        tx: i64,
        ms: i64,
        mode: i32,
    ) -> u8 {
        if env.is_null() || array.is_null() {
            return 0;
        }
        let mut frame = [0; LEN];
        // SAFETY: tabela da VM, regiões limitadas ao comprimento verificado e cópias
        // síncronas. Nenhum ponteiro ou referência JNI sobrevive ao retorno.
        unsafe {
            let api = &**env;
            if (api.length)(env, array) != LEN as i32 {
                return 0;
            }
            (api.get)(env, array, 0, LEN as i32, frame.as_mut_ptr());
            if (api.check)(env) != 0 {
                return 0;
            }
            sample(&mut frame, rx, tx, ms, mode);
            (api.set)(env, array, 0, LEN as i32, frame.as_ptr());
            u8::from((api.check)(env) == 0)
        }
    }

    /// NativeEngine.scale(JZ)J
    #[no_mangle]
    pub extern "system" fn Java_io_github_mrlagged_netspeed_NativeEngine_scale(
        _env: Env,
        _receiver: Object,
        bytes_per_sec: i64,
        bits: u8,
    ) -> i64 {
        scale(bytes_per_sec, bits != 0)
    }

    #[test]
    fn jni_table_offsets() {
        use std::mem::{offset_of, size_of};
        let slot = size_of::<*const c_void>();
        assert_eq!(offset_of!(Functions, length), 171 * slot);
        assert_eq!(offset_of!(Functions, get), 204 * slot);
        assert_eq!(offset_of!(Functions, set), 212 * slot);
        assert_eq!(offset_of!(Functions, check), 228 * slot);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const NEW: Frame = [0, 0, 0, 0, 0, 0, -1, 0, 0, 0, 0];

    fn step(f: &mut Frame, rx: i64, tx: i64, ms: i64, mode: i32) -> [i64; 6] {
        sample(f, rx, tx, ms, mode);
        f[..6].try_into().unwrap()
    }

    #[test]
    fn irregular_intervals_and_independent_directions() {
        let mut f = NEW;
        assert_eq!(step(&mut f, 100, 25, 0, 0), [0, 0, 0, 1000, 0, 0]);
        assert_eq!(step(&mut f, 1600, 400, 1250, 0), [1200, 300, 1875, 1000, 1, 1500]);
        assert_eq!(step(&mut f, 1850, 400, 1450, 0), [1250, 0, 2125, 1000, 1, 1250]);
        assert_eq!(step(&mut f, 1850, 401, 2450, 0), [0, 1, 2126, 1000, 1, 1]);
    }

    #[test]
    fn combined_rate_uses_unrounded_deltas() {
        let mut f = NEW;
        step(&mut f, 0, 0, 0, 0);
        assert_eq!(step(&mut f, 1, 1, 1500, 0), [0, 0, 2, 1000, 1, 1]);
    }

    #[test]
    fn adaptive_idle_uses_time_and_wakes_even_below_one_byte_per_second() {
        let mut f = NEW;
        step(&mut f, 0, 0, 0, 0);
        assert_eq!(step(&mut f, 0, 0, 9999, 0), [0, 0, 0, 1000, 1, 0]);
        assert_eq!(step(&mut f, 0, 0, 10000, 0)[3], 5000);
        assert_eq!(step(&mut f, 0, 1, 15000, 0), [0, 0, 1, 1000, 1, 0]);
        assert_eq!(step(&mut f, 0, 1, 24999, 0)[3], 1000);
        assert_eq!(step(&mut f, 0, 1, 25000, 0)[3], 5000);
    }

    #[test]
    fn fixed_modes_and_mode_change() {
        let mut f = NEW;
        step(&mut f, 0, 0, 0, 1);
        assert_eq!(step(&mut f, 0, 0, 20000, 1)[3], 1000);
        assert_eq!(step(&mut f, 99, 0, 21000, 2), [0, 0, 0, 5000, 0, 0]);
        assert_eq!(step(&mut f, 99, 5, 26000, 2), [0, 1, 5, 5000, 1, 1]);
        assert_eq!(step(&mut f, 99, 8, 27000, 0), [0, 0, 5, 1000, 0, 0]);
    }

    #[test]
    fn counter_or_clock_regression_replaces_the_baseline() {
        for (rx, tx, ms) in [(9, 99, 2000), (99, 9, 2000), (99, 99, 1000), (99, 99, 1)] {
            let mut f = NEW;
            step(&mut f, 9, 9, 0, 0);
            step(&mut f, 10, 10, 1000, 0);
            assert_eq!(step(&mut f, rx, tx, ms, 0), [0, 0, 2, 1000, 0, 0]);
            assert_eq!(step(&mut f, rx + 1, tx, ms + 1000, 0), [1, 0, 3, 1000, 1, 1]);
        }
    }

    #[test]
    fn unavailable_is_not_zero_and_breaks_continuity() {
        for (rx, tx, ms, mode) in [(-1, 0, 2, 0), (0, -1, 2, 0), (0, 0, -1, 0), (0, 0, 2, 3)] {
            let mut f = NEW;
            step(&mut f, 0, 0, 0, 0);
            step(&mut f, 1, 0, 1, 0);
            assert_eq!(step(&mut f, rx, tx, ms, mode), [0, 0, 1, 1000, 2, 0]);
            assert_eq!(step(&mut f, 100, 100, 3, 0), [0, 0, 1, 1000, 0, 0]);
        }
    }

    #[test]
    fn reset_excludes_pause_but_only_a_new_engine_clears_session() {
        let mut f = NEW;
        step(&mut f, 0, 0, 0, 0);
        step(&mut f, 5, 5, 1000, 0);
        f[6] = -1; // Mesmo marcador de Engine.reset().
        assert_eq!(step(&mut f, 900, 900, 60000, 0), [0, 0, 10, 1000, 0, 0]);
        assert_eq!(step(&mut f, 901, 900, 61000, 0), [1, 0, 11, 1000, 1, 1]);
        let mut other = NEW;
        assert_eq!(step(&mut other, 901, 900, 61000, 0)[2], 0);
    }

    #[test]
    fn rates_and_session_saturate_only_after_wide_arithmetic() {
        let max = i64::MAX;
        let mut f = NEW;
        step(&mut f, 0, 0, 0, 1);
        assert_eq!(step(&mut f, max, max, 1, 1), [max, max, max, 1000, 1, max]);
        step(&mut f, 0, 0, 2, 1);
        assert_eq!(step(&mut f, 1, 0, 1002, 1), [1, 0, max, 1000, 1, 1]);
        let mut slow = NEW;
        step(&mut slow, 0, 0, 0, 2);
        assert_eq!(
            step(&mut slow, max, max, 4000, 2),
            [max / 4, max / 4, max, 5000, 1, max / 2]
        );
    }

    #[test]
    fn decimal_hundredths_round_half_up_without_overflow() {
        assert_eq!(scale(-1, false), 0);
        assert_eq!(scale(4, false), 0);
        assert_eq!(scale(5, false), 1);
        assert_eq!(scale(1000, false), 100);
        assert_eq!(scale(624, true), 0);
        assert_eq!(scale(625, true), 1);
        assert_eq!(scale(125_000, true), 100);
        assert_eq!(scale(i64::MAX, false), 922_337_203_685_477_581);
        assert_eq!(scale(i64::MAX, true), 7_378_697_629_483_821);
    }
}
