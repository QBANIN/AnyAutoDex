#!/bin/sh
# tools/update-status.sh — refresh the "Implementation status" section of README.md
# from live GitHub data (recently merged PRs, open PRs, upstream sync point) and
# commit + push the change to main if the section content actually changed.
#
# Needs: sh, git, gh (authenticated), jq. Runs in CI (update-readme-status.yml)
# with the default GITHUB_TOKEN; can also be run locally with a `gh auth login`.
#
# The section is everything between the STATUS:BEGIN / STATUS:END marker lines
# in README.md. Do not edit between the markers; the next run overwrites it.

set -eu

REPO="${GITHUB_REPOSITORY:-QBANIN/AnyAutoDex}"
UPSTREAM_URL="${UPSTREAM_URL:-https://github.com/GitMag/AnyAuto.git}"

# --- gather data --------------------------------------------------------------

merged=$(gh pr list --repo "$REPO" --state merged --limit 20 \
  --json number,title,mergedAt \
  | jq -r '.[] | "- #\(.number) \(.title) (\(.mergedAt[0:10]))"')

open=$(gh pr list --repo "$REPO" --state open --limit 20 \
  --json number,title,headRefName \
  | jq -r '.[] | "- #\(.number) \(.title) — branch `\(.headRefName)`"')

git fetch --depth 1 "$UPSTREAM_URL" refs/heads/main:refs/remotes/upstream-tip
up_sha=$(git rev-parse --short upstream-tip)
up_subj=$(git log -1 --format=%s upstream-tip)
# exclude the auto-generated refresh commits so the count is stable between runs
ahead=$(git rev-list --count upstream-tip..HEAD \
  --fixed-strings --invert-grep --grep="docs: refresh README implementation status")

# --- build the section body ----------------------------------------------------

tmp=$(mktemp)
trap 'rm -f "$tmp" README.md.new' EXIT
{
  printf '\n'
  printf '_Last refreshed: %s (auto-generated — do not edit between the markers)._\n' "$(date -u +%Y-%m-%d)"
  printf '\n**Recently merged**\n\n'
  [ -n "$merged" ] && printf '%s\n' "$merged" || printf '_none in the last 20 merged PRs_\n'
  printf '\n**In progress**\n\n'
  [ -n "$open" ] && printf '%s\n' "$open" || printf '_none_\n'
  printf '\n**Upstream sync:** [GitMag/AnyAuto](https://github.com/GitMag/AnyAuto) @ %s ("%s"); this fork is %s commits ahead.\n' \
    "$up_sha" "$up_subj" "$ahead"
  printf '\n'
} > "$tmp"

# --- splice between the markers -------------------------------------------------

{
  sed -n '1,/^<!-- STATUS:BEGIN.*-->$/p' README.md
  cat "$tmp"
  sed -n '/^<!-- STATUS:END.*-->$/,$p' README.md
} > README.md.new

if cmp -s README.md README.md.new; then
  echo "README status section already up to date."
  exit 0
fi

mv README.md.new README.md
git add README.md
git -c user.name="github-actions[bot]" \
    -c user.email="41898282+github-actions[bot]@users.noreply.github.com" \
    commit -m "docs: refresh README implementation status"
git push origin "HEAD:refs/heads/main"
echo "README status section updated."
