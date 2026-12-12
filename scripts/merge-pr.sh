#!/usr/bin/env bash
# Merge one of this app's pull requests after checking it is safe to merge.
# Usage: scripts/merge-pr.sh <pr-number>
# Uses the GitHub REST API only (GraphQL is blocked in Claude sessions).
set -euo pipefail

pr="${1:?usage: scripts/merge-pr.sh <pr-number>}"
[[ "$pr" =~ ^[0-9]+$ ]] || { echo "PR number must be numeric" >&2; exit 2; }

url="$(git remote get-url origin)"
repo="$(sed -E 's#(\.git)?/*$##; s#.*[:/]([^/]+/[^/]+)$#\1#' <<<"$url")"
[[ "$repo" =~ ^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$ ]] || { echo "can't read owner/repo from $url" >&2; exit 2; }

pull="$(gh api "repos/$repo/pulls/$pr")"
field() { jq -r "$1" <<<"$pull"; }

[[ "$(field .state)" == open ]]   || { echo "PR #$pr is $(field .state)" >&2; exit 1; }
[[ "$(field .draft)" == false ]]  || { echo "PR #$pr is a draft" >&2; exit 1; }
[[ "$(field .base.ref)" == main ]] || { echo "PR #$pr targets $(field .base.ref), not main" >&2; exit 1; }
sha="$(field .head.sha)"

# Mergeability is computed lazily: ask again for a few seconds if it is still unknown.
for _ in 1 2 3 4 5; do
  mergeable="$(field .mergeable)"
  [[ "$mergeable" != null ]] && break
  sleep 3; pull="$(gh api "repos/$repo/pulls/$pr")"
done
[[ "$(field .mergeable)" == true ]] || { echo "PR #$pr is not mergeable (conflicts or still computing)" >&2; exit 1; }
[[ "$(field .head.sha)" == "$sha" ]] || { echo "PR #$pr changed while checking; run again" >&2; exit 1; }

# Every check run on the head commit must have finished green, and there must be at least one.
runs="$(gh api "repos/$repo/commits/$sha/check-runs?per_page=100")"
total="$(jq '.check_runs | length' <<<"$runs")"
bad="$(jq -r '.check_runs[] | select(.status != "completed" or (.conclusion | IN("success","skipped","neutral") | not)) | "\(.name): \(.status)/\(.conclusion)"' <<<"$runs")"
(( total > 0 )) || { echo "PR #$pr has no check runs yet; wait for CI" >&2; exit 1; }
[[ -z "$bad" ]] || { echo "PR #$pr checks not green:"; echo "$bad"; exit 1; } >&2

# The head sha guard makes GitHub refuse the merge if a new commit arrived meanwhile.
gh api -X PUT "repos/$repo/pulls/$pr/merge" -f sha="$sha" -f merge_method=merge --jq '"Merged PR #'"$pr"': \(.sha)"'
echo "If this PR bumped versionName, the release workflow now publishes it: https://github.com/$repo/actions"
