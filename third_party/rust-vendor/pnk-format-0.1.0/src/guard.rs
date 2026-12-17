//! Zero-game-data validation for `.pnk` archives and kit manifests.

use crate::error::PnkError;

const FORBIDDEN_FILE_NAMES: [&str; 4] = ["prod.keys", "title.keys", "dev.keys", "main.npdm"];

const FORBIDDEN_EXTENSIONS: [&str; 14] = [
    ".nsp",
    ".nsz",
    ".xci",
    ".xcz",
    ".nca",
    ".ncz",
    ".nso",
    ".nro",
    ".nup",
    ".keys",
    ".key",
    ".pem",
    ".p12",
    ".minisign",
];

/// Returns `true` when `path` names a game binary, RomFS container, key file, or signing key.
pub fn is_forbidden_entry(path: &str) -> bool {
    let lower = path.to_ascii_lowercase();
    let file_name = lower.rsplit('/').next().unwrap_or(&lower);
    if FORBIDDEN_FILE_NAMES.contains(&file_name) {
        return true;
    }
    FORBIDDEN_EXTENSIONS.iter().any(|ext| lower.ends_with(ext))
}

/// Rejects `path` with a `forbidden` [`PnkError`] when it matches a game binary, container, or key file.
pub fn validate_zero_game_data(path: &str) -> Result<(), PnkError> {
    if is_forbidden_entry(path) {
        return Err(PnkError::new(
            "forbidden",
            format!("forbidden game file or key entry {:?}", path),
        ));
    }
    Ok(())
}

/// Checks every path in `paths` against the zero-game-data guardrail.
pub fn validate_zero_game_data_entries<'a, I>(paths: I) -> Result<(), PnkError>
where
    I: IntoIterator<Item = &'a str>,
{
    for path in paths {
        validate_zero_game_data(path)?;
    }
    Ok(())
}
