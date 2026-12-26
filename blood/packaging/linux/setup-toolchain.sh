#!/usr/bin/env bash
# Installs the pinned Blood toolchain with the official installer, exposes it on PATH,
# and verifies that check, test and build work for the Linux Blood client.
#
# Usage:
#   setup-toolchain.sh [install|verify|env]
# Environment:
#   BLOOD_VERSION  compiler version to install (default 0.0.23, matching CI and package.lock)
#   BLOOD_HOME     toolchain root passed to the official installer (default $HOME/.blood)
set -euo pipefail

BLOOD_VERSION="${BLOOD_VERSION:-0.0.23}"
BLOOD_HOME="${BLOOD_HOME:-$HOME/.blood}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BLOOD_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
REPO_ROOT="$(cd "$BLOOD_ROOT/.." && pwd)"
INSTALL_SH_URL="https://github.com/anomalyco/blood/raw/HEAD/tools/install/install.sh"

blood_version_string() {
  "$1" --version 2>/dev/null | awk 'NR == 1 { print $2 }'
}

install_blood() {
  local installed="$BLOOD_HOME/bin/blood"
  if [[ -x "$installed" ]] && [[ "$(blood_version_string "$installed")" == "$BLOOD_VERSION" ]]; then
    echo "setup-toolchain: Blood $BLOOD_VERSION already installed at $installed"
    return
  fi
  local tmp
  tmp="$(mktemp -d)"
  if ! curl -fsSL "$INSTALL_SH_URL" -o "$tmp/install.sh"; then
    rm -rf "$tmp"
    echo "setup-toolchain: could not download the Blood installer" >&2
    exit 1
  fi
  sh "$tmp/install.sh" --version "$BLOOD_VERSION" --root "$BLOOD_HOME"
  rm -rf "$tmp"
}

configure_path() {
  local line='export PATH="$HOME/.blood/bin:$PATH"'
  local rc
  for rc in "$HOME/.profile" "$HOME/.bashrc" "$HOME/.zshrc"; do
    [[ -e "$rc" ]] || continue
    if ! grep -Fq '.blood/bin' "$rc"; then
      printf '\n# Blood toolchain\n%s\n' "$line" >> "$rc"
    fi
  done
  if [[ -w "$HOME" ]]; then
    [[ -e "$HOME/.profile" ]] || printf '# Blood toolchain\n%s\n' "$line" > "$HOME/.profile"
    mkdir -p "$HOME/.local/bin"
    if [[ ! -e "$HOME/.local/bin/blood" ]]; then
      ln -s "$BLOOD_HOME/bin/blood" "$HOME/.local/bin/blood"
    fi
  fi
  export PATH="$BLOOD_HOME/bin:$PATH"
}

verify_toolchain() {
  export PATH="$BLOOD_HOME/bin:$PATH"
  if ! command -v blood >/dev/null 2>&1; then
    echo "setup-toolchain: blood is not on PATH" >&2
    exit 1
  fi
  echo "setup-toolchain: $(command -v blood) -> $(blood --version)"
  if ! command -v clang-19 >/dev/null 2>&1 && ! command -v clang >/dev/null 2>&1; then
    echo "setup-toolchain: warning: no Clang found (Blood Linux builds need Clang 16+, 19+ for ui)" >&2
  fi
  export BLOOD_CC="$BLOOD_ROOT/packaging/linux/blood-clang"
  cd "$BLOOD_ROOT"
  blood check
  blood test
  blood build --dev --symbols -o "$BLOOD_ROOT/target/linux-$(uname -m | sed 's/x86_64/x86_64/; s/aarch64/arm64/')/open-xcloud"
  echo "setup-toolchain: check, test and dev build passed"
}

print_env() {
  cat <<EOF
BLOOD_HOME=$BLOOD_HOME
BLOOD_BIN=$BLOOD_HOME/bin/blood
BLOOD_VERSION=$BLOOD_VERSION
BLOOD_CC=$BLOOD_ROOT/packaging/linux/blood-clang
PATH=$BLOOD_HOME/bin:\$PATH
EOF
}

case "${1:-install}" in
  install)
    install_blood
    configure_path
    verify_toolchain
    ;;
  install-only)
    install_blood
    configure_path
    ;;
  verify)
    verify_toolchain
    ;;
  env)
    print_env
    ;;
  *)
    echo "usage: $0 [install|install-only|verify|env]" >&2
    exit 2
    ;;
esac
