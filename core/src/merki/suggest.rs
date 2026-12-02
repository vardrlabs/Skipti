//! D-267: page 2 of the add flow arrives filled in (decision 359): a
//! category suggested from the NOTE, with the two most recently used
//! categories beside it. Both are pure functions here so the two shells
//! draw the same suggestions and never rank anything themselves.
//!
//! Why a note function beside `auto::auto_categorise`: that pipeline
//! matches a MERCHANT string from its first character (a `swiggy*` pattern
//! matches "Swiggy dinner" but not "Dinner from Swiggy"), returns no score
//! (it is deterministic exact or prefix matching, so there is nothing to
//! score), and never looks at the category names themselves. A note is
//! free text ("Groceries at Whole Foods"), so [`suggest_for_note`] reads it
//! word by word over the SAME merchant table and the SAME tree:
//! 1. a merchant pattern at any word start, as whole words (`ola*` does
//!    not match "olaf"); the earliest position in the note wins, then the
//!    longest pattern there ("uber eats" over "uber"); a pattern that no
//!    longer resolves in the current tree leaves that position blank rather
//!    than falling back to a shorter pattern's guess;
//! 2. else an assignable leaf's own name, as whole words ("groceries");
//!    earliest position, then the longest name; a name two live leaves
//!    share ("Rentals", "Insurance") is skipped: blank over guess.
//! 3. else nothing.
//!
//! User rules (SPEC 8.3) are not consulted: they need an import's context
//! (account, direction, source), and neither shell stores any today. No
//! score is returned: every suggestion is "from your note" by
//! construction, and the shells label it so.
//!
//! Same determinism contract as `auto`: no clock, no entropy, fixed string
//! work, nothing leaves the phone.

use super::auto::{normalise, MerchantEntry, MerchantTable};
use super::{CategoryId, CategoryTree};

/// Byte offsets in `text` where a word starts: the first character, and
/// every alphanumeric character that follows a non-alphanumeric one.
fn word_starts(text: &str) -> Vec<usize> {
    let mut starts = Vec::new();
    let mut prev_alnum = false;
    for (i, ch) in text.char_indices() {
        let alnum = ch.is_alphanumeric();
        if i == 0 || (alnum && !prev_alnum) {
            starts.push(i);
        }
        prev_alnum = alnum;
    }
    starts
}

/// `stem` sits at the start of `rest` as whole words: when the stem ends in
/// a letter or digit, the next character (if any) must not be one.
fn whole_words_at(rest: &str, stem: &str) -> bool {
    if stem.is_empty() || !rest.starts_with(stem) {
        return false;
    }
    let ends_alnum = stem.chars().next_back().is_some_and(char::is_alphanumeric);
    !ends_alnum
        || rest[stem.len()..]
            .chars()
            .next()
            .is_none_or(|c| !c.is_alphanumeric())
}

/// The length of what an entry matches at `rest` (`at_start`: `rest` is the
/// whole note), or `None`. A prefix pattern matches its stem as whole words
/// at any word start; an exact pattern matches only the whole note.
fn entry_match_len(entry: &MerchantEntry, rest: &str, at_start: bool) -> Option<usize> {
    match entry.pattern.strip_suffix('*') {
        Some(stem) => whole_words_at(rest, stem).then_some(stem.len()),
        None => (at_start && rest == entry.pattern).then_some(entry.pattern.len()),
    }
}

/// Page 2's suggested category for a note (see the module notes for the
/// order). `None` when nothing in the note names a merchant or a category.
pub fn suggest_for_note(
    tree: &CategoryTree,
    table: &MerchantTable,
    note: &str,
) -> Option<CategoryId> {
    let text = normalise(note);
    if text.is_empty() {
        return None;
    }
    let starts = word_starts(&text);

    // 1. Merchant patterns: earliest word start, then the longest match.
    for &i in &starts {
        let rest = &text[i..];
        let best = table
            .entries
            .iter()
            .filter_map(|e| entry_match_len(e, rest, i == 0).map(|len| (len, e)))
            .max_by_key(|(len, _)| *len);
        if let Some((_, entry)) = best {
            if let Some(id) = super::auto::resolve_entry(tree, entry) {
                return Some(id);
            }
        }
    }

    // 2. A live leaf's own name, unless another live leaf shares it.
    let leaves = tree.assignable_leaves();
    let names: Vec<(String, &CategoryId)> =
        leaves.iter().map(|c| (normalise(&c.name), &c.id)).collect();
    let unique: Vec<&(String, &CategoryId)> = names
        .iter()
        .filter(|(n, _)| !n.is_empty() && names.iter().filter(|(m, _)| m == n).count() == 1)
        .collect();
    for &i in &starts {
        let rest = &text[i..];
        let best = unique
            .iter()
            .filter(|(n, _)| whole_words_at(rest, n))
            .max_by_key(|(n, _)| n.len());
        if let Some((_, id)) = best {
            return Some((*id).clone());
        }
    }
    None
}

/// One use of a category by a live expense, for [`recent_categories`].
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct CategoryUse<'a> {
    pub category: &'a str,
    /// The expense's date: its `timestamp_ms`, else its creation time.
    pub when_ms: u64,
    /// Its creation time (the creation record's HLC millis).
    pub added_at_ms: u64,
    /// Its id, the last tie-break, so equal times still order the same on
    /// both phones.
    pub id: &'a str,
}

/// The most recently used distinct categories, newest first (by date, then
/// creation time, then id, all descending), skipping `exclude` (page 2's
/// suggestion) and any id that is not a live assignable leaf of `tree`
/// (archived, a parent, or unknown here), at most `limit`.
pub fn recent_categories(
    tree: &CategoryTree,
    uses: &[CategoryUse<'_>],
    exclude: Option<&str>,
    limit: usize,
) -> Vec<CategoryId> {
    let leaves = tree.assignable_leaves();
    let mut ordered: Vec<&CategoryUse<'_>> = uses.iter().collect();
    ordered.sort_by(|a, b| (b.when_ms, b.added_at_ms, b.id).cmp(&(a.when_ms, a.added_at_ms, a.id)));
    let mut out: Vec<CategoryId> = Vec::new();
    for u in ordered {
        if out.len() >= limit {
            break;
        }
        if exclude == Some(u.category) || out.iter().any(|c| c == u.category) {
            continue;
        }
        if !leaves.iter().any(|c| c.id == u.category) {
            continue;
        }
        out.push(u.category.to_string());
    }
    out
}

#[cfg(test)]
mod tests {
    use super::super::auto::bundled_table;
    use super::*;

    // Expected ids are named by PATH here and resolved against the default
    // tree; the expected path for each note was derived independently in
    // .drafts/052/u4/suggest_golden.py from the table file and the tree's
    // names (no Rust shared).

    fn id(tree: &CategoryTree, parent: &str, child: &str) -> CategoryId {
        let p = tree
            .categories
            .iter()
            .find(|c| c.parent.is_none() && c.name == parent)
            .unwrap();
        tree.categories
            .iter()
            .find(|c| c.parent.as_ref() == Some(&p.id) && c.name == child)
            .unwrap()
            .id
            .clone()
    }

    fn suggest(note: &str) -> Option<CategoryId> {
        suggest_for_note(&CategoryTree::with_defaults(), &bundled_table(), note)
    }

    #[test]
    fn a_merchant_anywhere_in_the_note_suggests_its_category() {
        let t = CategoryTree::with_defaults();
        assert_eq!(
            suggest("Dinner from Swiggy"),
            Some(id(&t, "Food & Drink", "Delivery"))
        );
        assert_eq!(
            suggest("  STARBUCKS with Sam"),
            Some(id(&t, "Food & Drink", "Cafés"))
        );
        assert_eq!(
            suggest("Groceries at Whole Foods"),
            Some(id(&t, "Food & Drink", "Groceries"))
        );
    }

    #[test]
    fn the_longest_pattern_at_a_position_wins() {
        let t = CategoryTree::with_defaults();
        assert_eq!(
            suggest("uber eats again"),
            Some(id(&t, "Food & Drink", "Delivery"))
        );
        assert_eq!(suggest("Uber home"), Some(id(&t, "Travel", "Taxis")));
    }

    #[test]
    fn the_earliest_merchant_in_the_note_wins() {
        let t = CategoryTree::with_defaults();
        assert_eq!(
            suggest("Lyft to Starbucks"),
            Some(id(&t, "Travel", "Taxis"))
        );
    }

    #[test]
    fn a_pattern_matches_whole_words_only() {
        // "ola*" must not fire inside "olaf", nor "bp*" inside "bpm".
        assert_eq!(suggest("olaf birthday"), None);
        assert_eq!(suggest("bpm monitor"), None);
    }

    // D-267 fix wave (core Minor): words are Unicode words. The expected
    // paths come from .drafts/052/u4/suggest_golden_fix.py (Python's
    // str.isalnum and str.lower, no Rust shared).
    #[test]
    fn an_accented_note_is_read_word_by_word() {
        let t = CategoryTree::with_defaults();
        // An accented leaf name, upper case, then accented words before a
        // merchant: each accented letter belongs to its word.
        assert_eq!(
            suggest("CAFÉS après ski"),
            Some(id(&t, "Food & Drink", "Cafés"))
        );
        assert_eq!(
            suggest("Déjà vu at Starbucks"),
            Some(id(&t, "Food & Drink", "Cafés"))
        );
        // "café" is not the leaf "Cafés", and "uber" inside "àuber" is no word.
        assert_eq!(suggest("café"), None);
        assert_eq!(suggest("àuber"), None);
    }

    #[test]
    fn a_stem_never_ends_inside_an_accented_word() {
        let t = CategoryTree::with_defaults();
        let table = MerchantTable {
            version: 1,
            entries: vec![MerchantEntry {
                pattern: "caf*".into(),
                parent_name: "Food & Drink".into(),
                child_name: "Bars".into(),
            }],
        };
        // "é" is a letter, so "caf" is not a whole word in "café".
        assert_eq!(suggest_for_note(&t, &table, "café"), None);
        assert_eq!(suggest_for_note(&t, &table, "Café au lait"), None);
        // The stem on its own still matches (the table is read).
        assert_eq!(
            suggest_for_note(&t, &table, "caf run"),
            Some(id(&t, "Food & Drink", "Bars"))
        );
        assert_eq!(
            suggest_for_note(&t, &table, "the caf"),
            Some(id(&t, "Food & Drink", "Bars"))
        );
    }

    #[test]
    fn a_category_name_in_the_note_suggests_that_category() {
        let t = CategoryTree::with_defaults();
        assert_eq!(
            suggest("Groceries for the week"),
            Some(id(&t, "Food & Drink", "Groceries"))
        );
        assert_eq!(
            suggest("June rent"),
            Some(id(&t, "Bills & Utilities", "Rent"))
        );
        assert_eq!(
            suggest("monthly public transit pass"),
            Some(id(&t, "Transport", "Public transit"))
        );
    }

    #[test]
    fn a_merchant_beats_an_earlier_category_name() {
        let t = CategoryTree::with_defaults();
        // "Gifts" is a leaf name at position 0, "amazon" a merchant later:
        // merchants are read first.
        assert_eq!(
            suggest("gifts from amazon"),
            Some(id(&t, "Shopping", "Electronics"))
        );
    }

    #[test]
    fn a_name_two_leaves_share_is_not_guessed() {
        assert_eq!(suggest("Rentals for the trip"), None);
        assert_eq!(suggest("insurance"), None);
    }

    #[test]
    fn no_match_and_empty_notes_are_blank() {
        assert_eq!(suggest("Pizza night"), None);
        assert_eq!(suggest("   "), None);
        assert_eq!(suggest(""), None);
    }

    #[test]
    fn an_archived_or_renamed_target_leaves_it_blank() {
        let mut t = CategoryTree::with_defaults();
        let delivery = id(&t, "Food & Drink", "Delivery");
        t.categories
            .iter_mut()
            .find(|c| c.id == delivery)
            .unwrap()
            .archived = true;
        let table = bundled_table();
        // The longest pattern no longer resolves: no fallback to "uber*".
        assert_eq!(suggest_for_note(&t, &table, "uber eats"), None);
        // An archived leaf's own name is not suggested either.
        assert_eq!(suggest_for_note(&t, &table, "delivery fee"), {
            // "fee*" is a merchant pattern (Financial / Fees): read first.
            Some(id(&t, "Financial", "Fees"))
        });
        assert_eq!(suggest_for_note(&t, &table, "delivery"), None);
    }

    #[test]
    fn an_exact_pattern_matches_only_the_whole_note() {
        let t = CategoryTree::with_defaults();
        let table = MerchantTable {
            version: 1,
            entries: vec![MerchantEntry {
                pattern: "corner shop".into(),
                parent_name: "Food & Drink".into(),
                child_name: "Snacks".into(),
            }],
        };
        assert_eq!(
            suggest_for_note(&t, &table, "Corner  Shop"),
            Some(id(&t, "Food & Drink", "Snacks"))
        );
        assert_eq!(suggest_for_note(&t, &table, "corner shop crisps"), None);
        assert_eq!(suggest_for_note(&t, &table, "the corner shop"), None);
    }

    fn use_of<'a>(
        category: &'a str,
        when_ms: u64,
        added_at_ms: u64,
        id: &'a str,
    ) -> CategoryUse<'a> {
        CategoryUse {
            category,
            when_ms,
            added_at_ms,
            id,
        }
    }

    #[test]
    fn recents_are_distinct_newest_first_and_capped() {
        let t = CategoryTree::with_defaults();
        let (g, r, c, x) = (
            id(&t, "Food & Drink", "Groceries"),
            id(&t, "Food & Drink", "Restaurants"),
            id(&t, "Food & Drink", "Cafés"),
            id(&t, "Travel", "Taxis"),
        );
        let uses = [
            use_of(&g, 100, 100, "a"),
            use_of(&r, 300, 300, "b"),
            use_of(&g, 400, 400, "c"),
            use_of(&c, 200, 200, "d"),
            use_of(&x, 50, 50, "e"),
        ];
        assert_eq!(
            recent_categories(&t, &uses, None, 3),
            vec![g.clone(), r.clone(), c.clone()]
        );
        // Groceries is used twice; it is listed once, at its newest use,
        // and a limit beyond the distinct count returns them all.
        assert_eq!(
            recent_categories(&t, &uses, None, 10),
            vec![g.clone(), r.clone(), c.clone(), x.clone()]
        );
        assert_eq!(
            recent_categories(&t, &uses, None, 2),
            vec![g.clone(), r.clone()]
        );
        assert!(recent_categories(&t, &uses, None, 0).is_empty());
        // The suggestion is excluded, so the next one moves up.
        assert_eq!(
            recent_categories(&t, &uses, Some(&g), 2),
            vec![r.clone(), c.clone()]
        );
    }

    #[test]
    fn recents_order_by_date_then_creation_then_id() {
        let t = CategoryTree::with_defaults();
        let (g, r, c, x) = (
            id(&t, "Food & Drink", "Groceries"),
            id(&t, "Food & Drink", "Restaurants"),
            id(&t, "Food & Drink", "Cafés"),
            id(&t, "Travel", "Taxis"),
        );
        // A backdated expense (date 100) created last stays behind one
        // dated later; equal dates fall to creation time (Taxis, created
        // at 300, before the two created at 200 although its id sorts
        // first), then the id.
        let uses = [
            use_of(&g, 100, 900, "a"),
            use_of(&r, 500, 200, "b"),
            use_of(&c, 500, 200, "c"),
            use_of(&x, 500, 300, "0"),
        ];
        assert_eq!(
            recent_categories(&t, &uses, None, 4),
            vec![x.clone(), c.clone(), r.clone(), g.clone()]
        );
    }

    #[test]
    fn recents_skip_archived_parents_and_unknown_ids() {
        let mut t = CategoryTree::with_defaults();
        let (g, r) = (
            id(&t, "Food & Drink", "Groceries"),
            id(&t, "Food & Drink", "Restaurants"),
        );
        let parent = t
            .categories
            .iter()
            .find(|c| c.name == "Food & Drink")
            .unwrap()
            .id
            .clone();
        t.categories
            .iter_mut()
            .find(|c| c.id == r)
            .unwrap()
            .archived = true;
        let uses = [
            use_of(&r, 900, 900, "a"),
            use_of(&parent, 800, 800, "b"),
            use_of("00000000000000000000000000000000", 700, 700, "c"),
            use_of(&g, 100, 100, "d"),
        ];
        assert_eq!(recent_categories(&t, &uses, None, 2), vec![g]);
    }
}
