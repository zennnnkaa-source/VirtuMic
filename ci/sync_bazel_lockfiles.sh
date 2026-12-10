#!/usr/bin/env bash
# Regenerate Bazel and Maven lockfiles after Renovate updated MODULE.bazel.
#

set -euo pipefail
export MISE_CONFIG_FILE="ci/build-mise.toml"
eval "$(mise activate bash --quiet)"

# Repin every maven lockfile unconditionally. The pin target recomputes the
# input signature and rewrites the lockfile only when it differs, so running it
# for unchanged repositories is a no-op.
#
# Bazel and coursier write progress to stderr. Renovate buffers the command
# output and aborts the task when it exceeds 10 MB, which happens when many
# artifacts are re-resolved. The output is therefore written to a log file
# instead of the task output, and only a summary is printed to the task output.
#
# The logs are written to a directory outside the Renovate clone, so they are
# collected as CI job artifacts and are not part of the Renovate commit.
: "${CI_PROJECT_DIR:?CI_PROJECT_DIR is not set, the logs cannot be collected as CI artifacts}"
log_dir="${CI_PROJECT_DIR}/renovate-post-upgrade-logs"
mkdir -p "$log_dir"

print_log_summary() {
  local log_file="$1"
  local title="$2"
  local line_count
  line_count=$(wc -l < "$log_file")
  {
    echo "===== ${title} (${line_count} lines) ====="
    if [ "$line_count" -le 2000 ]; then
      cat "$log_file"
    else
      echo "----- head (1000 lines) -----"
      head -1000 "$log_file"
      echo "----- tail (1000 lines) -----"
      tail -1000 "$log_file"
    fi
    echo "===== end of ${title} ====="
  } >&2
}

for repo in android kotlin security framework; do
  echo "Repinning ${repo}..."
  log_file="${log_dir}/pin_${repo}.log"
  if ! REPIN=1 bazel run --config=ci "@unpinned_${repo}//:pin" > "$log_file" 2>&1; then
    echo "ERROR: repin of ${repo} failed:" >&2
    print_log_summary "$log_file" "pin_${repo}.log"
    exit 1
  fi
  print_log_summary "$log_file" "pin_${repo}.log"
done

log_file="${log_dir}/bazel_mod_deps.log"
if ! bazel mod deps --lockfile_mode=update > "$log_file" 2>&1; then
  echo "ERROR: bazel mod deps failed:" >&2
  print_log_summary "$log_file" "bazel_mod_deps.log"
  exit 1
fi
print_log_summary "$log_file" "bazel_mod_deps.log"
