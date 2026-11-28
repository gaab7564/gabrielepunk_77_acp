#!/usr/bin/env bash
# Publishes the current version of Gabrielepunk 77 ACP on GitHub: builds the APK, pushes the code,
# tags the commit v<VERSION_NAME> and creates a GitHub release with the APK attached.
# Usage: ./release.sh "What changed in this version"
# Before running it: raise VERSION_CODE and VERSION_NAME in build.sh and commit every change.
set -euo pipefail

readonly PROJECT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

die() { echo "Error: $*" >&2; exit 1; }

# Prints the value of a "readonly NAME=value" line of build.sh, without quotes.
build_setting() {
  sed -n "s/^readonly $1=\"\{0,1\}\([^\" ]*\)\"\{0,1\}.*/\1/p" "${PROJECT_DIR}/build.sh"
}

main() {
  [[ $# -eq 1 && -n "$1" ]] || die "usage: ./release.sh \"What changed in this version\""
  local notes="$1"
  command -v git >/dev/null || die "git not found"
  command -v gh >/dev/null || die "gh not found"
  cd "${PROJECT_DIR}"
  gh auth status >/dev/null 2>&1 || die "gh is not logged in (run: gh auth login)"
  [[ -z "$(git status --porcelain)" ]] || die "there are uncommitted changes: commit them first"

  local name code tag
  name="$(build_setting VERSION_NAME)"
  code="$(build_setting VERSION_CODE)"
  [[ "${name}" =~ ^[0-9]+(\.[0-9]+)*$ && "${code}" =~ ^[0-9]+$ ]] || die "cannot read the version from build.sh"
  tag="v${name}"
  if git rev-parse -q --verify "refs/tags/${tag}" >/dev/null \
      || git ls-remote --exit-code --tags origin "refs/tags/${tag}" >/dev/null 2>&1; then
    die "${tag} is already published: raise VERSION_CODE and VERSION_NAME in build.sh"
  fi

  "${PROJECT_DIR}/build.sh"
  local apk="${PROJECT_DIR}/dist/gabrielepunk_77_acp_${tag}.apk"
  [[ -f "${apk}" ]] || die "${apk} was not built"
  local sha
  sha="$(sha256sum "${apk}" | cut -d' ' -f1)"

  echo "Publishing ${tag}"
  git push origin HEAD
  git tag -a "${tag}" -m "Version ${name} (versionCode ${code})"
  git push origin "${tag}"
  gh release create "${tag}" "${apk}" --verify-tag --title "Gabrielepunk 77 ACP ${tag}" \
    --notes "${notes}

Android 7.0 – 16 · versionCode ${code}
SHA-256 of the APK: \`${sha}\`"
  echo "Done: ${tag} published"
}

main "$@"
