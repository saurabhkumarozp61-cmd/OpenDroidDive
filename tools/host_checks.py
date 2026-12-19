"""Run the same four Android checks in a disposable JVM project with Robolectric."""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile

PROJECT = Path(__file__).resolve().parents[1]
OPTIONS = """
dependencies {
    testImplementation 'org.robolectric:robolectric:4.15.1'
    testImplementation 'androidx.test.ext:junit:1.2.1'
    testImplementation 'androidx.test:runner:1.6.2'
    testImplementation 'androidx.test:rules:1.6.1'
    testImplementation platform('androidx.compose:compose-bom:2025.06.01')
    testImplementation 'androidx.compose.ui:ui-test-junit4'
}
android {
    testOptions {
        unitTests {
            includeAndroidResources = true
            all {
                maxHeapSize = '1536m'
                testLogging {
                    events "passed", "failed", "skipped"
                    exceptionFormat "full"
                }
            }
        }
    }
}
"""
RUNNER = """@RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [31])
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)"""


def prepare(folder: Path):
    for item in ("gradle", "gradlew", "gradlew.bat", "app", "core", "providers",
                 "practice", "settings.gradle", "build.gradle", "gradle.properties"):
        origin = PROJECT / item
        if origin.is_dir():
            shutil.copytree(origin, folder / item, ignore=shutil.ignore_patterns("build", ".gradle", ".kotlin"))
        else:
            shutil.copy2(origin, folder / item)
    script = folder / "app/build.gradle"
    with script.open("a", encoding="utf-8") as output:
        output.write(OPTIONS)
    path = Path("kotlin/org/opendroid/dive/DeviceTest.kt")
    source = (folder / "app/src/androidTest" / path).read_text(encoding="utf-8")
    assert source.count("@RunWith(AndroidJUnit4::class)") == 1
    test = folder / "app/src/test" / path
    test.parent.mkdir(parents=True, exist_ok=True)
    test.write_text(source.replace("@RunWith(AndroidJUnit4::class)", RUNNER), encoding="utf-8")
    return test


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="dive-host-") as temporary:
        work = Path(temporary)
        prepare(work)
        launcher = ["cmd.exe", "/c", "gradlew.bat"] if os.name == "nt" else ["sh", "./gradlew"]
        subprocess.run(launcher + [":app:testDebugUnitTest"], cwd=work, check=True)
