"""Device targeting regressions using local stubs; never invokes real ADB."""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
PREPARE_SCRIPT = ROOT / "tools/prepare_emulator.sh"


class PrepareEmulatorTest(unittest.TestCase):
    def setUp(self):
        self.bash = shutil.which("bash")
        if os.name == "nt":
            git_bash = Path(os.environ.get("ProgramFiles", r"C:\Program Files")) / "Git/bin/bash.exe"
            if not git_bash.is_file():
                self.skipTest("Git Bash is required on Windows")
            self.bash = str(git_bash)
        if not self.bash:
            self.skipTest("Bash is required")
        self.temp_parent = Path(tempfile.gettempdir()).resolve()
        self.directory = Path(tempfile.mkdtemp(prefix="mollikey-preflight-", dir=self.temp_parent)).resolve()
        self.assertEqual(self.directory.parent, self.temp_parent)
        self.mock = self.directory / "mockbin"
        self.mock.mkdir()
        self.write("sleep", "exit 0\n")
        self.write("timeout", '[ "$1" = "30" ] && [ "$2" = "adb" ] || exit 92\nshift 2\nexec "$MOCK_ADB" "$@"\n')
        self.write("adb", r'''serial=${ANDROID_SERIAL:-default}
explicit=0
if [ "${1:-}" = "-s" ]; then serial=$2; shift 2; explicit=1; fi
printf '%s|%s|explicit=%s\n' "$serial" "$*" "$explicit" >> "$MOCK_LOG"
case "$*" in
 'shell getprop sys.boot_completed') [ "$MOCK_CASE" = "no-boot" ] && printf '0\n' || printf '1\n';;
 'shell getprop ro.kernel.qemu') [ "$MOCK_CASE" = "not-qemu" ] && printf '0\n' || printf '1\n';;
 'shell dumpsys window')
   case "$MOCK_CASE" in
     anr-*) [ ! -f "$MOCK_STATE" ] && printf 'mCurrentFocus=Window{ Application Not Responding }\n' || printf 'mCurrentFocus=Window{ dev.fixture/.Main }\n';;
     *) printf 'mCurrentFocus=Window{ dev.fixture/.Main }\n';;
   esac;;
 'shell uiautomator dump '*) printf 'UI hierarchy dumped\n';;
 'shell cat '*) printf '<hierarchy><node text="Wait" bounds="[10,20][90,80]"/></hierarchy>\n';;
 'shell input tap '*) [ "$MOCK_CASE" != "anr-stuck" ] && printf 'done' > "$MOCK_STATE"; exit 0;;
 'shell settings get secure show_ime_with_hard_keyboard') printf '0\n';;
 'shell settings put secure show_ime_with_hard_keyboard 1'|'shell rm -f '*) exit 0;;
 *) exit 94;;
esac
''')
        self.env = os.environ.copy()
        self.env.pop("BASH_ENV", None)
        self.env.pop("ANDROID_SERIAL", None)
        self.env.update(MOCK_BIN=self.bash_path(self.mock), MOCK_ADB=self.bash_path(self.mock / "adb"),
                        MOCK_LOG=self.bash_path(self.directory / "adb.log"),
                        MOCK_STATE=self.bash_path(self.directory / "dialog-dismissed"),
                        MOLLIKEY_PREPARE_BOOT_ATTEMPTS="4",
                        MOLLIKEY_PREPARE_FOCUS_ATTEMPTS="3",
                        PREPARE_SCRIPT=self.bash_path(PREPARE_SCRIPT))

    def tearDown(self):
        directory = getattr(self, "directory", None)
        if directory is not None:
            # Delete only the ordinary temporary directory created by this test, in this shell/process.
            self.assertEqual(directory.resolve().parent, self.temp_parent)
            self.assertTrue(directory.name.startswith("mollikey-preflight-"))
            self.assertFalse(directory.is_symlink())
            shutil.rmtree(directory)

    @staticmethod
    def bash_path(path):
        value = path.resolve().as_posix()
        return "/" + value[0].lower() + value[2:] if os.name == "nt" else value

    def write(self, name, body):
        path = self.mock / name
        path.write_text("#!/bin/sh\n" + body, encoding="utf-8", newline="\n")
        path.chmod(0o755)

    def run_case(self, serial="emulator-5560", scenario="ordinary"):
        env = self.env.copy()
        env["MOCK_CASE"] = scenario
        if serial is not None:
            env["ANDROID_SERIAL"] = serial
        run = subprocess.run([self.bash, "-c", 'export PATH="$MOCK_BIN:$PATH"; exec bash "$PREPARE_SCRIPT"'],
                             cwd=ROOT, env=env, capture_output=True, text=True, encoding="utf-8", timeout=90)
        path = self.directory / "adb.log"
        calls = path.read_text(encoding="utf-8").splitlines() if path.exists() else []
        self.assertTrue(all(c.startswith("emulator-5560|") and c.endswith("|explicit=1") for c in calls), calls)
        self.assertFalse(any("/sdcard/ui.xml" in c for c in calls), calls)
        writes = [c for c in calls if "|shell settings put " in c]
        return run, calls, writes

    def test_requires_explicit_emulator_serial(self):
        run, calls, _ = self.run_case(serial=None)
        self.assertEqual(run.returncode, 2, run.stdout + run.stderr)
        self.assertEqual(calls, [])

    def test_rejects_a_physical_serial_without_calling_adb(self):
        run, calls, _ = self.run_case(serial="phone-fixture")
        self.assertEqual(run.returncode, 2, run.stdout + run.stderr)
        self.assertEqual(calls, [])

    def test_checks_emulator_identity_before_writing(self):
        run, _, writes = self.run_case(scenario="not-qemu")
        self.assertNotEqual(run.returncode, 0)
        self.assertEqual(writes, [])

    def test_boot_timeout_does_not_prepare_the_device(self):
        run, calls, writes = self.run_case(scenario="no-boot")
        self.assertNotEqual(run.returncode, 0)
        self.assertGreaterEqual(len(calls), 4)
        self.assertEqual(writes, [])

        bad_env = self.env.copy()
        bad_env["ANDROID_SERIAL"] = "emulator-5560"
        bad_env["MOLLIKEY_PREPARE_BOOT_ATTEMPTS"] = "0"
        bad_run = subprocess.run([self.bash, "-c", 'export PATH="$MOCK_BIN:$PATH"; exec bash "$PREPARE_SCRIPT"'],
                                 cwd=ROOT, env=bad_env, capture_output=True, text=True, encoding="utf-8", timeout=30)
        self.assertEqual(bad_run.returncode, 2, bad_run.stdout + bad_run.stderr)

    def test_prepares_only_the_selected_emulator(self):
        check = subprocess.run([self.bash, "-c", 'export PATH="$MOCK_BIN:$PATH"; command -v adb; command -v timeout; command -v sleep'],
                               env=self.env, capture_output=True, text=True, timeout=30)
        self.assertEqual(check.returncode, 0, check.stderr)
        self.assertEqual(len(check.stdout.splitlines()), 3)
        self.assertTrue(all("/mockbin/" in p.replace("\\", "/") for p in check.stdout.splitlines()), check.stdout)
        run, calls, writes = self.run_case()
        self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
        self.assertEqual(len(writes), 1)
        self.assertTrue(any("|shell getprop ro.kernel.qemu|" in c for c in calls))
        self.assertIn("show_ime_with_hard_keyboard: 0 -> 1", run.stdout)

    def test_waits_out_an_observed_dialog_and_cleans_its_dump(self):
        run, calls, writes = self.run_case(scenario="anr-wait")
        self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
        self.assertEqual(len(writes), 1)
        self.assertTrue(any("|shell input tap 50 50|" in c for c in calls), calls)
        dumps = [c.split("|", 2)[1].removeprefix("shell uiautomator dump ") for c in calls if "|shell uiautomator dump " in c]
        self.assertEqual(len(dumps), 1)
        self.assertTrue(dumps[0].startswith("/data/local/tmp/mollikey-prepare-ui-"))
        self.assertTrue(any("|shell rm -f " + dumps[0] + "|" in c for c in calls), calls)

    def test_persistent_dialog_does_not_change_settings(self):
        run, _, writes = self.run_case(scenario="anr-stuck")
        self.assertNotEqual(run.returncode, 0)
        self.assertEqual(writes, [])


class PrepareEmulatorDefaultsTest(unittest.TestCase):
    def test_default_attempt_limits_remain_configured(self):
        script_text = PREPARE_SCRIPT.read_text(encoding="utf-8")
        self.assertIn(":-120", script_text)
        self.assertIn(":-12", script_text)


if __name__ == "__main__":
    unittest.main()
