import unittest

from rerun_unassigned_apple_jobs import decide

NO_RUNNER = "The job was not acquired by Runner of type hosted even after multiple attempts"


def job(name, conclusion, label="xcode-27", runner="", message=""):
    return {"name": name, "conclusion": conclusion, "labels": [label], "runner_name": runner, "message": message}


def rerun(*jobs, newest=1):
    return decide(jobs, lambda j: [j["message"]], 1, newest)[0]


LINUX = job("linux", "success", "ubuntu-latest", "GitHub Actions 1")
UNASSIGNED = job("kotlin", "cancelled", message=NO_RUNNER)


class DecideTest(unittest.TestCase):
    def test_reruns_when_every_failure_is_unassigned(self):
        self.assertTrue(rerun(LINUX, UNASSIGNED))
        self.assertTrue(rerun(LINUX, UNASSIGNED, job("xcode", "cancelled", message=NO_RUNNER)))

    def test_does_not_retry_a_real_failure(self):
        real = job("xcode", "failure", runner="GitHub Actions 2", message="Process completed with exit code 1.")
        self.assertFalse(rerun(LINUX, real))
        self.assertFalse(rerun(LINUX, UNASSIGNED, real))

    def test_does_not_retry_a_job_cancelled_for_another_reason(self):
        self.assertFalse(rerun(job("kotlin", "cancelled", message="The operation was canceled.")))

    def test_ignores_other_runners(self):
        self.assertFalse(rerun(job("linux", "cancelled", "ubuntu-latest", message=NO_RUNNER)))

    def test_leaves_a_superseded_run_alone(self):
        self.assertFalse(rerun(UNASSIGNED, newest=2))

    def test_nothing_failed(self):
        self.assertFalse(rerun(LINUX))


if __name__ == "__main__":
    unittest.main()
