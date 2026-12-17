"""The app's Rust library (PnkNative.java with app/src/jvmtest's PnkNativeJvmTest, crates/android-pack-jni, app/build.gradle's nxRustAndroid): part of every APK.
Gradle stops without Rust, a missing library is an error and the game's log says which. The JVM part is skipped without a JDK."""
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
SRC = REPO / 'app/src/main/java/dev/peanuts/build/PnkNative.java'
TEST = REPO / 'app/src/jvmtest/java/dev/peanuts/build/PnkNativeJvmTest.java'
GRADLE = REPO / 'app/build.gradle'


class Wiring(unittest.TestCase):
    def test_library_names_match(self):
        cargo = (REPO / 'crates/android-pack-jni/Cargo.toml').read_text(encoding='utf-8')
        self.assertRegex(cargo, r'(?m)^name = "peanuts_pack"$')                      # lib<name>.so
        self.assertIn('System.loadLibrary("peanuts_pack")', SRC.read_text(encoding='utf-8'))
        self.assertIn("'jni/arm64-v8a/libpeanuts_pack.so'", GRADLE.read_text(encoding='utf-8'))

    def test_every_native_method_is_exported(self):
        java = SRC.read_text(encoding='utf-8')
        rust = (REPO / 'crates/android-pack-jni/src/lib.rs').read_text(encoding='utf-8')
        natives = re.findall(r'\bnative \w+ (\w+)\(', java)
        self.assertTrue(natives)
        for m in natives:
            self.assertIn(f'fn Java_dev_peanuts_build_PnkNative_{m}(', rust)

    def test_every_build_has_the_rust_step(self):
        g = GRADLE.read_text(encoding='utf-8')
        self.assertRegex(g, r"(?m)^def nxRustAndroid = tasks\.register\('nxRustAndroid'\)")   # top level: no switch leaves it out
        self.assertRegex(g, r"(?m)^tasks\.named\('preBuild'\) \{ dependsOn nxRustAndroid \}$")
        self.assertNotIn('nxRust =', g)
        self.assertIn('throw new GradleException("The APK needs Rust', g)

    def test_game_log_names_the_library(self):
        self.assertIn('Native.note(dev.peanuts.build.PnkNative.logLine());', (REPO / 'app/src/main/java/dev/peanuts/app/GameActivity.java').read_text(encoding='utf-8'))


@unittest.skipUnless(shutil.which('javac') and shutil.which('java'), 'no JDK')
class PnkNativeJvm(unittest.TestCase):
    def test_jvm(self):
        with tempfile.TemporaryDirectory() as d:
            c = subprocess.run(['javac', '-Xlint:all', '-Werror', '-encoding', 'UTF-8', '-d', d, str(SRC), str(TEST)], capture_output=True, text=True)
            self.assertEqual(c.returncode, 0, c.stderr)
            r = subprocess.run(['java', '-cp', d, 'dev.peanuts.build.PnkNativeJvmTest'], capture_output=True, text=True)
            self.assertEqual(r.returncode, 0, r.stderr)
            self.assertEqual(r.stdout.strip(), 'ok')


if __name__ == '__main__':
    unittest.main()
