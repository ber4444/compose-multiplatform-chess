#!/usr/bin/env python3
"""Rerun a CI run whose only failures are xcode-27 jobs that GitHub never gave a runner.

    tools/ci/rerun_unassigned_apple_jobs.py <owner/repo> <run id> [--dry-run]

Called by .github/workflows/apple-runner-fallback.yml. android-tests.yml runs a second attempt's
Apple jobs on macos-26. A job that ran and failed is never retried here: that would hide a real
failure behind a different Xcode.
"""
import json
import subprocess
import sys

RUNNER_LABEL = "xcode-27"
UNASSIGNED = "not acquired by Runner"
FAILED = {"failure", "cancelled", "timed_out", "startup_failure"}


def is_unassigned(job, messages):
    return (
        RUNNER_LABEL in job["labels"]
        and not job.get("runner_name")
        and any(UNASSIGNED in message for message in messages)
    )


def decide(jobs, messages_for, run_id, newest_run_id):
    """Returns (rerun?, reason). messages_for(job) gives the job's annotation messages."""
    if run_id != newest_run_id:
        # A rerun would join the branch's concurrency group and could cancel the newer run.
        return False, f"run {newest_run_id} is newer for this branch"
    failed = [job for job in jobs if job["conclusion"] in FAILED]
    if not failed:
        return False, "no failed jobs"
    ran = [job["name"] for job in failed if not is_unassigned(job, messages_for(job))]
    if ran:
        return False, "failed for another reason: " + ", ".join(ran)
    return True, "never got a runner: " + ", ".join(job["name"] for job in failed)


def gh(*args):
    return subprocess.run(["gh", *args], check=True, stdout=subprocess.PIPE, text=True).stdout


def main(repo, run_id, dry_run):
    api = f"repos/{repo}/actions"
    run = json.loads(gh("api", f"{api}/runs/{run_id}"))
    jobs = json.loads(gh("api", f"{api}/runs/{run_id}/attempts/1/jobs?per_page=100"))["jobs"]
    newest = json.loads(gh(
        "api", "--method", "GET", f"{api}/workflows/{run['workflow_id']}/runs",
        "-f", f"branch={run['head_branch']}", "-f", f"event={run['event']}", "-f", "per_page=1",
    ))["workflow_runs"]

    def messages_for(job):
        annotations = json.loads(gh("api", f"repos/{repo}/check-runs/{job['id']}/annotations"))
        return [annotation["message"] or "" for annotation in annotations]

    rerun, reason = decide(jobs, messages_for, run["id"], newest[0]["id"] if newest else run["id"])
    print(f"{'Rerunning' if rerun else 'Not rerunning'} run {run_id}: {reason}")
    if rerun and not dry_run:
        gh("run", "rerun", str(run_id), "--failed", "--repo", repo)


if __name__ == "__main__":
    arguments = [argument for argument in sys.argv[1:] if argument != "--dry-run"]
    if len(arguments) != 2:
        sys.exit(__doc__)
    main(*arguments, dry_run="--dry-run" in sys.argv)
