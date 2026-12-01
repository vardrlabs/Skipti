//! D-265: the Groups tab's order, its pins and its sort (the founder's ask,
//! 2026-12-01; ADR-0043, amended). One decision, here, for both phones: the
//! shells hand over every group with what each sort reads, plus the three
//! synced settings (`groups.order`, `groups.pins`, `groups.sort`), and draw the
//! sections they get back. The mutations (pin, unpin, move) are pure too: each
//! returns the new value the shell writes as the setting.
//!
//! Money stays integers (ADR-0002): the amount sort compares the signed nets
//! `ffiOverview` gives, never a converted or formatted amount.

use std::cmp::Reverse;
use std::collections::{BTreeMap, BTreeSet};

use crate::overview::CurrencyAmountOut;
use crate::straumr::groups::{id_list, is_id, GROUPS_ORDER_MAX_IDS, GROUPS_PINS_MAX_IDS};

/// One group as the order reads it.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GroupOrderIn {
    /// The group's id (32 lowercase hex).
    pub id: String,
    /// The group's name. No sort reads it today; it travels with the group so
    /// a later sort by name needs no new input shape.
    pub name: String,
    /// The group's settlement currency: the amount sort files a group under it
    /// whenever the viewer's net there is not zero.
    pub settlement_currency: String,
    /// When the group was made, in milliseconds (its create record's clock).
    pub created_ms: i64,
    /// The latest expense or payment in the group, in milliseconds; None when
    /// it has none.
    pub last_activity_ms: Option<i64>,
    /// The viewer's signed net per currency, as `ffiOverview` gives them
    /// (positive = money comes to you). A zero net is ignored.
    pub nets: Vec<CurrencyAmountOut>,
}

/// What heads a section of the list.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum GroupSectionKind {
    /// Every unpinned group ("All groups"): the custom, newest, oldest and
    /// activity sorts.
    All,
    /// The amount sort: the groups filed under one currency (its ISO code).
    Currency { code: String },
    /// The amount sort: the groups with nothing outstanding ("Settled").
    Settled,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GroupSectionOut {
    pub kind: GroupSectionKind,
    pub ids: Vec<String>,
}

/// The list, top to bottom: the pinned groups, then each section. Every group
/// given appears exactly once; a section with no group is left out.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct GroupOrderOut {
    pub pinned: Vec<String>,
    pub sections: Vec<GroupSectionOut>,
}

/// Where a move takes a group.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum GroupMove {
    /// One place up (none at the top).
    Up,
    /// One place down (none at the bottom).
    Down,
    /// To the top.
    Top,
    /// To this index in the result (past the end means last).
    To { index: u32 },
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Sort {
    Custom,
    Newest,
    Oldest,
    Amount,
    Activity,
}

fn sort_of(word: &str) -> Sort {
    match word {
        "newest" => Sort::Newest,
        "oldest" => Sort::Oldest,
        "amount" => Sort::Amount,
        "activity" => Sort::Activity,
        // "custom", and any word this build does not know.
        _ => Sort::Custom,
    }
}

/// Newest created first, ties by id ascending.
fn newest_first(a: &GroupOrderIn, b: &GroupOrderIn) -> std::cmp::Ordering {
    b.created_ms
        .cmp(&a.created_ms)
        .then_with(|| a.id.cmp(&b.id))
}

/// The net a group is filed under in the amount sort: its settlement
/// currency's when that is not zero, else its largest (largest magnitude, ties
/// by code, as `ffiOverview` orders them). None when every net is zero.
fn filed_under(g: &GroupOrderIn) -> Option<(&str, i64)> {
    let nets = g.nets.iter().filter(|n| n.amount_minor != 0);
    if let Some(n) = nets
        .clone()
        .find(|n| n.currency_code == g.settlement_currency)
    {
        return Some((&n.currency_code, n.amount_minor));
    }
    nets.min_by(|a, b| {
        b.amount_minor
            .unsigned_abs()
            .cmp(&a.amount_minor.unsigned_abs())
            .then_with(|| a.currency_code.cmp(&b.currency_code))
    })
    .map(|n| (n.currency_code.as_str(), n.amount_minor))
}

fn ids_of(groups: &[&GroupOrderIn]) -> Vec<String> {
    groups.iter().map(|g| g.id.clone()).collect()
}

/// The Groups tab's list. `order` and `pins` are the stored settings (an
/// unreadable one reads as empty), `sort` the stored sort word (an unknown one
/// reads as `custom`), `default_currency` the phone's default currency (may
/// be empty). A group given twice counts once (the first).
///
/// - Pinned: the ids of `pins` that exist, in pin order; they appear in no
///   section.
/// - `custom`: one `All` section: the groups missing from `order` first,
///   newest created first, then the ids of `order` that exist, in order. A new
///   group therefore appears at the top and a deleted one drops out.
/// - `newest` / `oldest`: one `All` section by `created_ms`, ties by id.
/// - `activity`: one `All` section by `last_activity_ms`, latest first, ties
///   newest created; groups with none after, newest created first.
/// - `amount`: each group under ONE currency (`filed_under`), the default
///   currency's section first, the rest by code A to Z; within one, the
///   largest amount first, ties newest created, then id. Groups with nothing
///   outstanding close the list as `Settled`, newest created first.
pub fn order_groups(
    groups: &[GroupOrderIn],
    order: &str,
    pins: &str,
    sort: &str,
    default_currency: &str,
) -> GroupOrderOut {
    let mut seen = BTreeSet::new();
    let groups: Vec<&GroupOrderIn> = groups
        .iter()
        .filter(|g| seen.insert(g.id.as_str()))
        .collect();
    let exists: BTreeSet<&str> = groups.iter().map(|g| g.id.as_str()).collect();
    let pinned: Vec<&str> = id_list(pins, GROUPS_PINS_MAX_IDS)
        .unwrap_or_default()
        .into_iter()
        .filter(|id| exists.contains(id))
        .collect();
    let mut rest: Vec<&GroupOrderIn> = groups
        .iter()
        .copied()
        .filter(|g| !pinned.contains(&g.id.as_str()))
        .collect();

    let mut sections = Vec::new();
    let all = |ids: Vec<String>| GroupSectionOut {
        kind: GroupSectionKind::All,
        ids,
    };
    match sort_of(sort) {
        Sort::Custom => {
            let listed: Vec<&str> = id_list(order, GROUPS_ORDER_MAX_IDS)
                .unwrap_or_default()
                .into_iter()
                .filter(|id| rest.iter().any(|g| g.id == *id))
                .collect();
            let mut missing: Vec<&GroupOrderIn> = rest
                .iter()
                .copied()
                .filter(|g| !listed.contains(&g.id.as_str()))
                .collect();
            missing.sort_by(|a, b| newest_first(a, b));
            let mut ids = ids_of(&missing);
            ids.extend(listed.into_iter().map(str::to_string));
            sections.push(all(ids));
        }
        Sort::Newest => {
            rest.sort_by(|a, b| newest_first(a, b));
            sections.push(all(ids_of(&rest)));
        }
        Sort::Oldest => {
            rest.sort_by(|a, b| {
                a.created_ms
                    .cmp(&b.created_ms)
                    .then_with(|| a.id.cmp(&b.id))
            });
            sections.push(all(ids_of(&rest)));
        }
        Sort::Activity => {
            rest.sort_by(|a, b| {
                // Some(latest) first, then None; within each, newest created.
                Reverse(a.last_activity_ms.is_some())
                    .cmp(&Reverse(b.last_activity_ms.is_some()))
                    .then_with(|| b.last_activity_ms.cmp(&a.last_activity_ms))
                    .then_with(|| newest_first(a, b))
            });
            sections.push(all(ids_of(&rest)));
        }
        Sort::Amount => {
            let mut filed: BTreeMap<&str, Vec<(u64, &GroupOrderIn)>> = BTreeMap::new();
            let mut settled: Vec<&GroupOrderIn> = Vec::new();
            for g in rest {
                match filed_under(g) {
                    Some((code, net)) => {
                        filed.entry(code).or_default().push((net.unsigned_abs(), g))
                    }
                    None => settled.push(g),
                }
            }
            let mut codes: Vec<&str> = filed.keys().copied().collect();
            if let Some(at) = codes.iter().position(|c| *c == default_currency) {
                let code = codes.remove(at);
                codes.insert(0, code);
            }
            for code in codes {
                let mut members = filed.remove(code).unwrap_or_default();
                members.sort_by(|(a_net, a), (b_net, b)| {
                    b_net.cmp(a_net).then_with(|| newest_first(a, b))
                });
                sections.push(GroupSectionOut {
                    kind: GroupSectionKind::Currency {
                        code: code.to_string(),
                    },
                    ids: members.into_iter().map(|(_, g)| g.id.clone()).collect(),
                });
            }
            settled.sort_by(|a, b| newest_first(a, b));
            sections.push(GroupSectionOut {
                kind: GroupSectionKind::Settled,
                ids: ids_of(&settled),
            });
        }
    }
    sections.retain(|s| !s.ids.is_empty());
    GroupOrderOut {
        pinned: pinned.into_iter().map(str::to_string).collect(),
        sections,
    }
}

/// `groups.pins` with `id` pinned last. Returns `pins` unchanged when `id` is
/// not a group id, is already pinned, or `GROUPS_PINS_MAX_IDS` are pinned (the
/// shell can tell a refusal by comparing). An unreadable `pins` reads as
/// empty.
pub fn pin_group(pins: &str, id: &str) -> String {
    let mut ids = id_list(pins, GROUPS_PINS_MAX_IDS).unwrap_or_default();
    if !is_id(id) || ids.contains(&id) || ids.len() >= GROUPS_PINS_MAX_IDS {
        return pins.to_string();
    }
    ids.push(id);
    ids.concat()
}

/// `groups.pins` without `id`; the rest keep their order. An unreadable
/// `pins` reads as empty.
pub fn unpin_group(pins: &str, id: &str) -> String {
    id_list(pins, GROUPS_PINS_MAX_IDS)
        .unwrap_or_default()
        .into_iter()
        .filter(|x| *x != id)
        .collect()
}

/// The new `groups.order` after a move: `visible` is the unpinned groups
/// exactly as the list shows them now, in display order, whatever the sort
/// (sections flattened top to bottom); `id` moves as `to` says. The result is
/// that order with the move applied (ids that are not group ids, and repeats,
/// left out), cut to the first `GROUPS_ORDER_MAX_IDS`. An `id` not in
/// `visible` moves nothing.
///
/// A move is what switches the list to `custom`: the shell writes this value
/// as `groups.order` AND `custom` as `groups.sort`, so the list stays as it
/// was shown with the one group moved.
pub fn move_group(visible: &[String], id: &str, to: GroupMove) -> String {
    let mut seen = BTreeSet::new();
    let mut ids: Vec<&str> = visible
        .iter()
        .map(String::as_str)
        .filter(|x| is_id(x) && seen.insert(*x))
        .collect();
    if let Some(at) = ids.iter().position(|x| *x == id) {
        let last = ids.len() - 1;
        let target = match to {
            GroupMove::Up => at.saturating_sub(1),
            GroupMove::Down => (at + 1).min(last),
            GroupMove::Top => 0,
            GroupMove::To { index } => usize::try_from(index).unwrap_or(usize::MAX).min(last),
        };
        let moved = ids.remove(at);
        ids.insert(target, moved);
    }
    ids.truncate(GROUPS_ORDER_MAX_IDS);
    ids.concat()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn gid(n: u16) -> String {
        format!("{n:032x}")
    }

    fn ids(ns: &[u16]) -> Vec<String> {
        ns.iter().map(|n| gid(*n)).collect()
    }

    fn joined(ns: &[u16]) -> String {
        ids(ns).concat()
    }

    fn net(code: &str, amount_minor: i64) -> CurrencyAmountOut {
        CurrencyAmountOut {
            currency_code: code.into(),
            amount_minor,
        }
    }

    fn group(
        n: u16,
        created_ms: i64,
        last_activity_ms: Option<i64>,
        settle: &str,
        nets: Vec<CurrencyAmountOut>,
    ) -> GroupOrderIn {
        GroupOrderIn {
            id: gid(n),
            name: format!("Group {n}"),
            settlement_currency: settle.into(),
            created_ms,
            last_activity_ms,
            nets,
        }
    }

    /// The goldens' six groups (`.drafts/052/u2/order_goldens.py`, `BASE`).
    fn base() -> Vec<GroupOrderIn> {
        vec![
            group(1, 1000, Some(5000), "USD", vec![net("USD", 2500)]),
            group(
                2,
                2000,
                None,
                "EUR",
                vec![net("USD", -9000), net("EUR", 100)],
            ),
            group(
                3,
                3000,
                Some(7000),
                "INR",
                vec![net("GBP", -400), net("INR", 0)],
            ),
            group(4, 4000, None, "USD", vec![]),
            group(5, 4000, Some(7000), "USD", vec![net("USD", -2500)]),
            group(
                6,
                6000,
                Some(1000),
                "JPY",
                vec![net("EUR", 300), net("GBP", -300)],
            ),
        ]
    }

    fn all(ns: &[u16]) -> GroupSectionOut {
        GroupSectionOut {
            kind: GroupSectionKind::All,
            ids: ids(ns),
        }
    }

    fn cur(code: &str, ns: &[u16]) -> GroupSectionOut {
        GroupSectionOut {
            kind: GroupSectionKind::Currency { code: code.into() },
            ids: ids(ns),
        }
    }

    fn settled(ns: &[u16]) -> GroupSectionOut {
        GroupSectionOut {
            kind: GroupSectionKind::Settled,
            ids: ids(ns),
        }
    }

    fn out(pinned: &[u16], sections: Vec<GroupSectionOut>) -> GroupOrderOut {
        GroupOrderOut {
            pinned: ids(pinned),
            sections,
        }
    }

    /// One golden: name, groups, order, pins, sort, default currency, expected.
    type Case<'a> = (
        &'a str,
        &'a [GroupOrderIn],
        String,
        String,
        &'a str,
        &'a str,
        GroupOrderOut,
    );

    /// Every case `order_goldens.py` prints, derived there from the brief's
    /// text alone; the expected values are its output.
    #[test]
    fn the_order_matches_the_python_goldens() {
        let b = base();
        let upper_pins = joined(&[1]) + &gid(0xa).to_uppercase();
        let cases: Vec<Case> = vec![
            (
                "custom_empty_order_is_newest_first",
                &b,
                String::new(),
                String::new(),
                "custom",
                "USD",
                out(&[], vec![all(&[6, 4, 5, 3, 2, 1])]),
            ),
            (
                "custom_missing_first_then_order_deleted_dropped",
                &b,
                joined(&[3, 1, 99, 5]),
                String::new(),
                "custom",
                "USD",
                out(&[], vec![all(&[6, 4, 2, 3, 1, 5])]),
            ),
            (
                "unknown_sort_is_custom_and_unreadable_order_is_empty",
                &b,
                joined(&[3, 3]),
                String::new(),
                "alphabetical",
                "USD",
                out(&[], vec![all(&[6, 4, 5, 3, 2, 1])]),
            ),
            (
                "newest_ties_by_id",
                &b,
                String::new(),
                String::new(),
                "newest",
                "USD",
                out(&[], vec![all(&[6, 4, 5, 3, 2, 1])]),
            ),
            (
                "oldest_ties_by_id",
                &b,
                String::new(),
                String::new(),
                "oldest",
                "USD",
                out(&[], vec![all(&[1, 2, 3, 4, 5, 6])]),
            ),
            (
                "activity_none_after_newest_created",
                &b,
                String::new(),
                String::new(),
                "activity",
                "USD",
                out(&[], vec![all(&[5, 3, 1, 6, 4, 2])]),
            ),
            (
                "pins_in_pin_order_deleted_pin_dropped",
                &b,
                joined(&[6, 2]),
                joined(&[5, 77, 2]),
                "custom",
                "USD",
                out(&[5, 2], vec![all(&[4, 3, 1, 6])]),
            ),
            (
                "amount_default_first_settlement_choice_settled_last",
                &b,
                String::new(),
                String::new(),
                "amount",
                "USD",
                out(
                    &[],
                    vec![
                        cur("USD", &[5, 1]),
                        cur("EUR", &[6, 2]),
                        cur("GBP", &[3]),
                        settled(&[4]),
                    ],
                ),
            ),
            (
                "amount_default_absent_codes_a_to_z",
                &b,
                String::new(),
                String::new(),
                "amount",
                "CHF",
                out(
                    &[],
                    vec![
                        cur("EUR", &[6, 2]),
                        cur("GBP", &[3]),
                        cur("USD", &[5, 1]),
                        settled(&[4]),
                    ],
                ),
            ),
            (
                "amount_default_eur_with_pins",
                &b,
                String::new(),
                joined(&[1, 4]),
                "amount",
                "EUR",
                out(
                    &[1, 4],
                    vec![cur("EUR", &[6, 2]), cur("GBP", &[3]), cur("USD", &[5])],
                ),
            ),
            (
                "unreadable_pins_uppercase_is_empty",
                &b,
                String::new(),
                upper_pins,
                "newest",
                "",
                out(&[], vec![all(&[6, 4, 5, 3, 2, 1])]),
            ),
            (
                "everything_pinned_leaves_no_section",
                &b[..2],
                String::new(),
                joined(&[2, 1]),
                "amount",
                "USD",
                out(&[2, 1], vec![]),
            ),
        ];
        assert_eq!(cases.len(), 12);
        for (name, groups, order, pins, sort, default, expected) in cases {
            assert_eq!(
                order_groups(groups, &order, &pins, sort, default),
                expected,
                "{name}"
            );
        }
    }

    /// Every group given appears exactly once, in every sort, whatever the
    /// order and pins hold, and the input order does not matter.
    #[test]
    fn every_group_appears_once_in_every_sort() {
        let b = base();
        let mut reversed = b.clone();
        reversed.reverse();
        for sort in ["custom", "newest", "oldest", "amount", "activity", "x"] {
            for (order, pins) in [
                (String::new(), String::new()),
                (joined(&[2, 4, 6]), joined(&[3])),
                (joined(&[1, 2, 3, 4, 5, 6]), joined(&[6, 5, 4, 3, 2, 1])),
            ] {
                let o = order_groups(&b, &order, &pins, sort, "USD");
                let mut every: Vec<String> = o.pinned.clone();
                for s in &o.sections {
                    assert!(!s.ids.is_empty(), "{sort}");
                    every.extend(s.ids.clone());
                }
                every.sort();
                assert_eq!(every, ids(&[1, 2, 3, 4, 5, 6]), "{sort} {order} {pins}");
                assert_eq!(
                    order_groups(&reversed, &order, &pins, sort, "USD"),
                    o,
                    "{sort}"
                );
            }
        }
        // A group given twice counts once.
        let mut twice = b.clone();
        twice.push(group(1, 9999, None, "USD", vec![]));
        assert_eq!(
            order_groups(&twice, "", "", "newest", ""),
            out(&[], vec![all(&[6, 4, 5, 3, 2, 1])])
        );
        assert_eq!(order_groups(&[], "", "", "amount", "USD"), out(&[], vec![]));
    }

    /// The amount sort's settlement currency wins over a larger net elsewhere
    /// only while its own net is not zero; nets need not arrive sorted.
    #[test]
    fn the_amount_sort_files_by_settlement_currency_first() {
        let g = |settle: &str, nets: Vec<CurrencyAmountOut>| {
            filed_under(&group(1, 0, None, settle, nets)).map(|(c, a)| (c.to_string(), a))
        };
        assert_eq!(
            g("EUR", vec![net("USD", -9000), net("EUR", 100)]),
            Some(("EUR".into(), 100))
        );
        assert_eq!(
            g("EUR", vec![net("USD", -9000), net("EUR", 0)]),
            Some(("USD".into(), -9000))
        );
        assert_eq!(
            g("JPY", vec![net("GBP", 50), net("USD", -70), net("EUR", 70)]),
            Some(("EUR".into(), 70))
        );
        assert_eq!(g("USD", vec![net("USD", 0)]), None);
        assert_eq!(g("USD", vec![]), None);
        assert_eq!(
            g("USD", vec![net("USD", i64::MIN)]),
            Some(("USD".into(), i64::MIN))
        );
    }

    #[test]
    fn moves_match_the_python_goldens() {
        let v = ids(&[6, 4, 5, 3, 2, 1]);
        for (name, visible, id, to, expected) in [
            (
                "up_from_third",
                v.clone(),
                5,
                GroupMove::Up,
                joined(&[6, 5, 4, 3, 2, 1]),
            ),
            (
                "up_at_top_is_unchanged",
                v.clone(),
                6,
                GroupMove::Up,
                joined(&[6, 4, 5, 3, 2, 1]),
            ),
            (
                "down_from_first",
                v.clone(),
                6,
                GroupMove::Down,
                joined(&[4, 6, 5, 3, 2, 1]),
            ),
            (
                "down_at_bottom_is_unchanged",
                v.clone(),
                1,
                GroupMove::Down,
                joined(&[6, 4, 5, 3, 2, 1]),
            ),
            (
                "top_from_last",
                v.clone(),
                1,
                GroupMove::Top,
                joined(&[1, 6, 4, 5, 3, 2]),
            ),
            (
                "to_index_1_from_5",
                v.clone(),
                1,
                GroupMove::To { index: 1 },
                joined(&[6, 1, 4, 5, 3, 2]),
            ),
            (
                "to_index_4_from_0",
                v.clone(),
                6,
                GroupMove::To { index: 4 },
                joined(&[4, 5, 3, 2, 6, 1]),
            ),
            (
                "to_index_past_end_is_last",
                v.clone(),
                4,
                GroupMove::To { index: 99 },
                joined(&[6, 5, 3, 2, 1, 4]),
            ),
            (
                "absent_id_keeps_visible",
                v.clone(),
                77,
                GroupMove::Top,
                joined(&[6, 4, 5, 3, 2, 1]),
            ),
            (
                "duplicates_and_bad_ids_dropped",
                vec![gid(1), "XYZ".into(), gid(2), gid(1)],
                2,
                GroupMove::Top,
                joined(&[2, 1]),
            ),
        ] {
            assert_eq!(move_group(&visible, &gid(id), to), expected, "{name}");
        }
        assert_eq!(move_group(&[], &gid(1), GroupMove::Top), "");
        // Cut to the first 256: of 300, moving the last to the top keeps it
        // and the first 255 (golden: 256 ids, #12b then #00 ... #fe).
        let many: Vec<String> = (0..300).map(gid).collect();
        let capped = move_group(&many, &gid(299), GroupMove::Top);
        assert_eq!(capped.len(), 256 * 32);
        assert_eq!(&capped[..64], gid(299) + &gid(0));
        assert_eq!(&capped[capped.len() - 32..], gid(254));
    }

    #[test]
    fn pins_match_the_python_goldens() {
        for (name, pinning, pins, id, expected) in [
            (
                "pin_appends",
                true,
                joined(&[2, 1]),
                gid(3),
                joined(&[2, 1, 3]),
            ),
            (
                "pin_present_is_unchanged",
                true,
                joined(&[2, 1]),
                gid(1),
                joined(&[2, 1]),
            ),
            (
                "pin_unreadable_starts_over",
                true,
                joined(&[2, 2]),
                gid(3),
                joined(&[3]),
            ),
            (
                "pin_bad_id_is_unchanged",
                true,
                joined(&[2]),
                gid(3)[..31].to_string() + "F",
                joined(&[2]),
            ),
            (
                "unpin_keeps_the_rest_in_order",
                false,
                joined(&[2, 1, 3]),
                gid(1),
                joined(&[2, 3]),
            ),
            (
                "unpin_absent_is_unchanged",
                false,
                joined(&[2, 1]),
                gid(9),
                joined(&[2, 1]),
            ),
            (
                "unpin_last_is_empty",
                false,
                joined(&[2]),
                gid(2),
                String::new(),
            ),
        ] {
            let got = if pinning {
                pin_group(&pins, &id)
            } else {
                unpin_group(&pins, &id)
            };
            assert_eq!(got, expected, "{name}");
        }
        // The cap: 64 pinned refuses a 65th; 63 takes it.
        let full: String = (0..64).map(gid).collect();
        assert_eq!(pin_group(&full, &gid(64)), full);
        let one_less = full[..full.len() - 32].to_string();
        assert_eq!(pin_group(&one_less, &gid(64)), one_less.clone() + &gid(64));
    }

    /// Every value a mutation returns is one the setting rule accepts.
    #[test]
    fn every_mutation_writes_a_valid_setting() {
        use crate::straumr::groups::{
            encode, GroupOp, SETTING_KEY_GROUPS_ORDER, SETTING_KEY_GROUPS_PINS,
        };
        let ok = |key: &str, value: String| {
            encode(&GroupOp::Setting {
                key: key.into(),
                value,
            })
            .is_ok()
        };
        let many: Vec<String> = (0..300).map(gid).collect();
        assert!(ok(
            SETTING_KEY_GROUPS_ORDER,
            move_group(&many, &gid(5), GroupMove::Down)
        ));
        let mut messy = many.clone();
        messy.extend(["nope".to_string(), gid(1), gid(0).to_uppercase()]);
        assert!(ok(
            SETTING_KEY_GROUPS_ORDER,
            move_group(&messy, &gid(1), GroupMove::Top)
        ));
        let mut pins = String::new();
        for n in 0..70 {
            pins = pin_group(&pins, &gid(n));
            assert!(ok(SETTING_KEY_GROUPS_PINS, pins.clone()), "{n}");
        }
        assert_eq!(pins.len(), 64 * 32);
        assert!(ok(SETTING_KEY_GROUPS_PINS, unpin_group(&pins, &gid(3))));
        assert!(ok(SETTING_KEY_GROUPS_PINS, unpin_group(&gid(1), &gid(1))));
    }
}
