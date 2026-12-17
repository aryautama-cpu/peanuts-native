//! Structured error type for `.pnk` parsing and verification.

use std::fmt;

/// Error with a stable category code matching `pnk-1.md` section 13.
#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error)]
pub struct PnkError {
    pub code: String,
    pub message: String,
}

impl PnkError {
    pub fn new(code: impl Into<String>, message: impl Into<String>) -> Self {
        Self {
            code: code.into(),
            message: message.into(),
        }
    }
}

impl fmt::Display for PnkError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "[{}] {}", self.code, self.message)
    }
}
