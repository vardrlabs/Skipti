//! D-267: the add flow's "When?" (decisions 358 and 367). Page 2 offers
//! Today, Yesterday or Pick a day; the choice becomes the `timestampMs` an
//! expense creation already carries (no wire change: decision 367). Both
//! shells call [`when_timestamp`] so they save the same instant for the
//! same choice.
//!
//! The rule: Today is `now_ms` itself. Yesterday and a picked day are that
//! LOCAL calendar day at the CURRENT local time of day (the moment of the
//! day you are saving at, moved to the day you chose), and never later than
//! `now_ms`.
//!
//! Future handling (a choice made here, stated and tested): a picked day
//! AFTER today's local day is REFUSED (`WhenError::FutureDay`): the shells'
//! day picker offers no such day, so one arriving is a shell bug worth
//! surfacing, not a value to bend. An instant on an allowed day that would
//! still land after `now_ms` (only possible when the two offsets passed
//! disagree about today, around a DST change) is CLAMPED to `now_ms`: the
//! day is right, only the minute moved.
//!
//! Time zones, given only offsets (core has no zone database): a shell
//! passes two offsets, in minutes east of UTC.
//! - `offset_now_minutes`: the offset in force at `now_ms`. It fixes today's
//!   local calendar day and the current local time of day.
//! - `offset_target_minutes`: the offset in force on the TARGET day at that
//!   time of day. It turns the target's local wall time back into an
//!   instant. Across a DST change the two differ by the shift, and using the
//!   target day's own offset keeps the local DAY (the tested case: in New
//!   York at 00:30 EDT on 2026-03-09, 04:30Z, the morning after the spring
//!   forward, Yesterday with the target day's offset, EST -300, is 2026-03-08
//!   00:30 EST = 05:30Z; with today's offset, EDT -240, alone it would be
//!   04:30Z = 2026-03-07 23:30 EST, the wrong day).
//!   How a shell gets it: call once with `offset_target_minutes =
//!   offset_now_minutes`, ask the phone's zone for its offset AT the instant
//!   that returns, and call again with that offset. (The first instant is
//!   within an hour of the answer, so the zone's offset there is the target
//!   day's offset except inside the changeover hour itself, where any of the
//!   two readings names a valid instant on the chosen day.) For Today the
//!   target offset is ignored. A wall time that falls in the target day's
//!   DST gap (it never happens) or overlap (it happens twice) may shift by up
//!   to an hour; the day stays right.
//!
//! Integer milliseconds throughout (ADR-0002: no floats).

/// The three answers to "When?".
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum WhenChoice {
    Today,
    Yesterday,
    /// A local calendar day from the day picker: year, month 1 to 12, day
    /// 1 to the month's length (proleptic Gregorian).
    Day {
        year: i32,
        month: u8,
        day: u8,
    },
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Error)]
pub enum WhenError {
    /// The picked day is after today's local day.
    FutureDay,
    /// Not a real calendar day (month 13, February 30, a 29 February
    /// outside a leap year).
    InvalidDay,
    /// An offset outside UTC-14:00 to UTC+14:00 (every zone in use lies
    /// inside it).
    InvalidOffset,
    /// The instant would fall before 1970-01-01T00:00Z, or `now_ms` is
    /// beyond year 9999.
    OutOfRange,
}

impl std::fmt::Display for WhenError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            WhenError::FutureDay => write!(f, "the day is after today"),
            WhenError::InvalidDay => write!(f, "not a calendar day"),
            WhenError::InvalidOffset => write!(f, "the offset is outside UTC-14:00 to UTC+14:00"),
            WhenError::OutOfRange => write!(f, "the time is out of range"),
        }
    }
}

impl std::error::Error for WhenError {}

const MS_PER_MINUTE: i64 = 60_000;
const MS_PER_DAY: i64 = 86_400_000;
/// UTC-14:00 to UTC+14:00.
const MAX_OFFSET_MINUTES: i32 = 14 * 60;
/// 10000-01-01T00:00Z: no phone clock is later; keeps every sum in i64.
const MAX_NOW_MS: u64 = 253_402_300_800_000;

fn is_leap(year: i64) -> bool {
    (year % 4 == 0 && year % 100 != 0) || year % 400 == 0
}

fn days_in_month(year: i64, month: i64) -> i64 {
    match month {
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        4 | 6 | 9 | 11 => 30,
        2 if is_leap(year) => 29,
        2 => 28,
        _ => 0,
    }
}

/// Days since 1970-01-01 of a proleptic Gregorian date (Howard Hinnant's
/// `days_from_civil`, integer only). The caller has checked the date.
fn days_from_civil(year: i64, month: i64, day: i64) -> i64 {
    let y = if month <= 2 { year - 1 } else { year };
    let era = y.div_euclid(400);
    let yoe = y - era * 400;
    let mp = (month + 9) % 12;
    let doy = (153 * mp + 2) / 5 + day - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146_097 + doe - 719_468
}

fn check_offset(minutes: i32) -> Result<i64, WhenError> {
    if !(-MAX_OFFSET_MINUTES..=MAX_OFFSET_MINUTES).contains(&minutes) {
        return Err(WhenError::InvalidOffset);
    }
    Ok(i64::from(minutes) * MS_PER_MINUTE)
}

/// The `timestampMs` to save for a "When?" choice (see the module notes
/// for the rule, the future handling and the two offsets).
pub fn when_timestamp(
    choice: WhenChoice,
    now_ms: u64,
    offset_now_minutes: i32,
    offset_target_minutes: i32,
) -> Result<u64, WhenError> {
    if now_ms > MAX_NOW_MS {
        return Err(WhenError::OutOfRange);
    }
    let off_now = check_offset(offset_now_minutes)?;
    let off_target = check_offset(offset_target_minutes)?;
    let now = now_ms as i64; // in range: checked against MAX_NOW_MS
    let local_now = now + off_now;
    let today = local_now.div_euclid(MS_PER_DAY);
    let time_of_day = local_now.rem_euclid(MS_PER_DAY);
    let target_day = match choice {
        WhenChoice::Today => return Ok(now_ms),
        WhenChoice::Yesterday => today - 1,
        WhenChoice::Day { year, month, day } => {
            let (y, m, d) = (i64::from(year), i64::from(month), i64::from(day));
            if !(1..=12).contains(&m) || d < 1 || d > days_in_month(y, m) {
                return Err(WhenError::InvalidDay);
            }
            let picked = days_from_civil(y, m, d);
            if picked > today {
                return Err(WhenError::FutureDay);
            }
            picked
        }
    };
    let instant = target_day
        .checked_mul(MS_PER_DAY)
        .and_then(|ms| ms.checked_add(time_of_day))
        .and_then(|ms| ms.checked_sub(off_target))
        .ok_or(WhenError::OutOfRange)?;
    if instant < 0 {
        return Err(WhenError::OutOfRange);
    }
    Ok((instant as u64).min(now_ms))
}

#[cfg(test)]
mod tests {
    use super::*;

    // Goldens re-derived independently in Python (datetime with fixed-offset
    // zones): .drafts/052/u4/when_golden.py. Each row: the choice,
    // now_ms, offset now, offset target, the expected instant.

    /// 2026-12-01T14:37:21.123Z.
    const NOW: u64 = 1_796_135_841_123;

    #[test]
    fn today_is_now_whatever_the_offsets() {
        assert_eq!(when_timestamp(WhenChoice::Today, NOW, 0, 0), Ok(NOW));
        assert_eq!(when_timestamp(WhenChoice::Today, NOW, 330, -300), Ok(NOW));
    }

    #[test]
    fn yesterday_is_the_same_time_one_day_back_in_utc() {
        assert_eq!(
            when_timestamp(WhenChoice::Yesterday, NOW, 0, 0),
            Ok(1_796_049_441_123)
        );
    }

    /// 2026-03-01T08:15:00Z, offset 0: yesterday crosses the month end
    /// into a 28-day February.
    #[test]
    fn yesterday_across_a_month_boundary() {
        assert_eq!(
            when_timestamp(WhenChoice::Yesterday, 1_772_352_900_000, 0, 0),
            Ok(1_772_266_500_000)
        );
    }

    /// 2027-01-01T00:05:00 local at UTC+05:30 (2026-12-31T18:35Z):
    /// yesterday is 2026-12-31 00:05 local, across the year boundary.
    #[test]
    fn yesterday_across_a_year_boundary_with_a_positive_offset() {
        assert_eq!(
            when_timestamp(WhenChoice::Yesterday, 1_798_742_100_000, 330, 330),
            Ok(1_798_655_700_000)
        );
    }

    /// New York, 2026-12-01 21:00 local = 2026-12-02T02:00Z: in UTC it is
    /// already the 2nd, but the local day is the 1st, so yesterday is
    /// 2026-11-30 21:00 local.
    #[test]
    fn a_negative_offset_decides_the_local_day() {
        assert_eq!(
            when_timestamp(WhenChoice::Yesterday, 1_796_176_800_000, -300, -300),
            Ok(1_796_090_400_000)
        );
    }

    #[test]
    fn a_picked_day_keeps_the_current_time_of_day() {
        let picked = WhenChoice::Day {
            year: 2026,
            month: 11,
            day: 14,
        };
        assert_eq!(when_timestamp(picked, NOW, 0, 0), Ok(1_794_667_041_123));
        // Picking today itself is now.
        let today = WhenChoice::Day {
            year: 2026,
            month: 12,
            day: 1,
        };
        assert_eq!(when_timestamp(today, NOW, 0, 0), Ok(NOW));
    }

    #[test]
    fn a_leap_day_is_a_day_and_yesterday_reaches_it() {
        // 2028-03-01T10:00Z: yesterday is 2028-02-29.
        assert_eq!(
            when_timestamp(WhenChoice::Yesterday, 1_835_517_600_000, 0, 0),
            Ok(1_835_431_200_000)
        );
        let leap = WhenChoice::Day {
            year: 2024,
            month: 2,
            day: 29,
        };
        assert_eq!(when_timestamp(leap, NOW, 0, 0), Ok(1_709_217_441_123));
    }

    #[test]
    fn a_day_that_does_not_exist_is_refused() {
        for (year, month, day) in [
            (2025, 2, 29),
            (2100, 2, 29),
            (2026, 4, 31),
            (2026, 13, 1),
            (2026, 0, 10),
            (2026, 6, 0),
        ] {
            assert_eq!(
                when_timestamp(WhenChoice::Day { year, month, day }, NOW, 0, 0),
                Err(WhenError::InvalidDay),
                "{year}-{month}-{day}"
            );
        }
        // 2000 is a leap year (divisible by 400).
        assert!(when_timestamp(
            WhenChoice::Day {
                year: 2000,
                month: 2,
                day: 29
            },
            NOW,
            0,
            0
        )
        .is_ok());
    }

    #[test]
    fn a_future_day_is_refused() {
        let tomorrow = WhenChoice::Day {
            year: 2026,
            month: 12,
            day: 2,
        };
        assert_eq!(
            when_timestamp(tomorrow, NOW, 0, 0),
            Err(WhenError::FutureDay)
        );
        // The local day decides: at UTC+14:00 it is already the 2nd, so the
        // 2nd is today there (and is now itself).
        assert_eq!(when_timestamp(tomorrow, NOW, 840, 840), Ok(NOW));
    }

    /// Offsets that disagree about today (the shell read the zone either
    /// side of a DST change) cannot push today's instant past now: it is
    /// clamped to now.
    #[test]
    fn an_instant_after_now_is_clamped_to_now() {
        let today = WhenChoice::Day {
            year: 2026,
            month: 12,
            day: 1,
        };
        // Target offset one hour WEST of now's: the raw instant is now + 1 h.
        assert_eq!(when_timestamp(today, NOW, 0, -60), Ok(NOW));
        // One hour EAST: an hour earlier than now, no clamp needed.
        assert_eq!(when_timestamp(today, NOW, 0, 60), Ok(NOW - 3_600_000));
    }

    /// US spring forward, 2026-03-08 (EST -300 to EDT -240). At 00:30 EDT on
    /// 2026-03-09 (04:30Z), yesterday with the target day's own offset is
    /// 2026-03-08 00:30 EST = 05:30Z. With today's offset alone it would be
    /// 04:30Z = 2026-03-07 23:30 EST: the wrong DAY.
    #[test]
    fn the_target_days_offset_keeps_the_day_across_a_dst_change() {
        let now = 1_773_030_600_000; // 2026-03-09T04:30Z
        assert_eq!(
            when_timestamp(WhenChoice::Yesterday, now, -240, -300),
            Ok(1_772_947_800_000)
        );
        assert_eq!(
            when_timestamp(WhenChoice::Yesterday, now, -240, -240),
            Ok(1_772_944_200_000)
        );
    }

    #[test]
    fn offsets_and_instants_out_of_range_are_refused() {
        assert_eq!(
            when_timestamp(WhenChoice::Yesterday, NOW, 841, 0),
            Err(WhenError::InvalidOffset)
        );
        assert_eq!(
            when_timestamp(WhenChoice::Yesterday, NOW, 0, -841),
            Err(WhenError::InvalidOffset)
        );
        // Even Today checks its offsets: a shell bug shows on every path.
        assert_eq!(
            when_timestamp(WhenChoice::Today, NOW, 900, 0),
            Err(WhenError::InvalidOffset)
        );
        assert_eq!(
            when_timestamp(
                WhenChoice::Day {
                    year: 1969,
                    month: 12,
                    day: 31
                },
                NOW,
                0,
                0
            ),
            Err(WhenError::OutOfRange)
        );
        assert_eq!(
            when_timestamp(WhenChoice::Today, MAX_NOW_MS + 1, 0, 0),
            Err(WhenError::OutOfRange)
        );
    }
}
