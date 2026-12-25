package output

import (
	"regexp"
	"strings"
)

// ANSI escape sequence patterns:
// - CSI sequences: \x1b[ followed by parameters and a letter
// - OSC sequences: \x1b] followed by content and BEL
// - Character set sequences: \x1b( or \x1b) followed by character set designator
var ansiPattern = regexp.MustCompile(`\x1b\[[0-9;]*[a-zA-Z]|\x1b\][^\x07]*\x07|\x1b[()][AB012]`)

// StripANSI removes ANSI escape sequences from a string
func StripANSI(s string) string {
	return ansiPattern.ReplaceAllString(s, "")
}

// ANSI remnant patterns - these appear when escape char is stripped but sequence remains
// Matches patterns like [K, [J, [10C, [14C, [A, [B, etc. that are not part of normal text
var ansiRemnantPattern = regexp.MustCompile(`\[(\d+)?[ABCDJKHM]\b`)

// IsLikelyANSIGarbage checks if a line appears to be ANSI remnants/garbage
// by checking for remnant patterns and cursor artifacts in the stripped content
func IsLikelyANSIGarbage(original, stripped string) bool {
	// Check for ANSI remnant patterns in the stripped content
	// These are sequences like [K, [J, [10C that appear as literal text
	if ansiRemnantPattern.MatchString(stripped) {
		return true
	}

	// Check for repeated single characters with spaces (cursor movement artifacts)
	// e.g., "M M M" or "a a a" from cursor repositioning
	if looksLikeCursorArtifact(stripped) {
		return true
	}

	return false
}

// looksLikeCursorArtifact detects patterns like "M M M" or "M te st"
// that result from cursor movement during tab completion
func looksLikeCursorArtifact(s string) bool {
	s = strings.TrimSpace(s)
	if len(s) < 3 {
		return false
	}

	// Don't filter lines that look like log messages (have brackets or colons)
	if strings.Contains(s, "[") || strings.Contains(s, "]") || strings.Contains(s, ":") {
		return false
	}

	parts := strings.Fields(s)
	if len(parts) < 2 {
		return false
	}

	// Count short fragments (1-2 chars)
	shortCount := 0
	for _, part := range parts {
		if len(part) <= 2 {
			shortCount++
		}
	}

	// If most parts are very short, it's likely cursor artifact
	// e.g., "M te st" has 3 parts, all <= 2 chars
	if float64(shortCount)/float64(len(parts)) >= 0.6 {
		return true
	}

	return false
}

// LooksLikeGarbledText detects concatenated garbage like "save-allMoff"
// where words are smashed together without proper spacing
func LooksLikeGarbledText(s string) bool {
	s = strings.TrimSpace(s)
	if len(s) < 5 {
		return false
	}

	// Check for camelCase-like patterns in the middle of the string
	// e.g., "save-allMoff" has lowercase followed by uppercase mid-word
	hasWeirdCase := false
	for i := 1; i < len(s)-1; i++ {
		prev := s[i-1]
		curr := s[i]
		// lowercase followed by uppercase (not at word boundary)
		if prev >= 'a' && prev <= 'z' && curr >= 'A' && curr <= 'Z' {
			// Check if there's no space or hyphen before
			if prev != ' ' && prev != '-' {
				hasWeirdCase = true
				break
			}
		}
	}

	if hasWeirdCase {
		// Make sure it's not a normal CamelCase identifier
		// Garbled text usually has more randomness
		spaces := strings.Count(s, " ")
		if spaces == 0 && len(s) > 8 {
			return true
		}
	}

	return false
}
