/**
 * Path utility module (CommonJS version)
 * Responsible for path normalization and home directory handling
 */

const fs = require('fs');
const path = require('path');
const os = require('os');

// Cache the resolved home directory path to avoid repeated lookups
let cachedRealHomeDir = null;

/**
 * Get the resolved home directory path.
 * Handles cases on Windows where the user directory is moved or uses a symlink/junction.
 * @returns {string} Resolved home directory path
 */
function getRealHomeDir() {
  if (cachedRealHomeDir) {
    return cachedRealHomeDir;
  }

  const rawHome = os.homedir();
  try {
    cachedRealHomeDir = fs.realpathSync(rawHome);
  } catch {
    console.warn('[path-utils] Failed to resolve real home path, using raw path:', rawHome);
    cachedRealHomeDir = rawHome;
  }

  return cachedRealHomeDir;
}

/**
 * Get the .codemoss configuration directory path.
 * @returns {string} ~/.codemoss directory path
 */
function getCodemossDir() {
  return path.join(getRealHomeDir(), '.codemoss');
}

/**
 * The directory named by CLAUDE_CONFIG_DIR, or null when the variable is unset or blank.
 * @returns {string|null}
 */
function configDirOverride() {
  const override = process.env.CLAUDE_CONFIG_DIR;
  return typeof override === 'string' && override.trim() ? path.resolve(override.trim()) : null;
}

/**
 * Get the .claude configuration directory path (CLAUDE_CONFIG_DIR when set, ~/.claude by default).
 * @returns {string} Claude config directory path
 */
function getClaudeDir() {
  return configDirOverride() ?? path.join(getRealHomeDir(), '.claude');
}

/**
 * Path of the Claude CLI's global state file (.claude.json). Sits in the home directory by
 * default and moves into CLAUDE_CONFIG_DIR when that is set.
 * @returns {string}
 */
function getClaudeJsonPath() {
  const override = configDirOverride();
  return override ? path.join(override, '.claude.json') : path.join(getRealHomeDir(), '.claude.json');
}

module.exports = {
  getRealHomeDir,
  getCodemossDir,
  getClaudeDir,
  getClaudeJsonPath
};
