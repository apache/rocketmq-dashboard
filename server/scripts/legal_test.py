#!/usr/bin/env python3
# Licensed to the Apache Software Foundation (ASF) under one or more
# contributor license agreements.  See the NOTICE file distributed with
# this work for additional information regarding copyright ownership.
# The ASF licenses this file to You under the Apache License, Version 2.0
# (the "License"); you may not use this file except in compliance with
# the License.  You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.

import io
import json
import os
from pathlib import Path
import shutil
import stat
import subprocess
import tempfile
import unittest
import zipfile
import xml.etree.ElementTree as ET

import legal


class LegalTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(dir=legal.SERVER / "scripts")
        self.addCleanup(self.temporary.cleanup)
        self.directory = Path(self.temporary.name)

    def jar(self, name="fixture-1.0.jar", license_present=True):
        dependency = io.BytesIO()
        with zipfile.ZipFile(dependency, "w") as archive:
            if license_present:
                archive.writestr("META-INF/LICENSE", legal.read(legal.SERVER / "LICENSE"))
            archive.writestr("META-INF/NOTICE", b"fixture required notice\n")
            archive.writestr("META-INF/COPYRIGHT", b"fixture copyright statement\n")
            archive.writestr("fixture/Notice.class", b"not a legal text")
        jar = self.directory / "app.jar"
        with zipfile.ZipFile(jar, "w") as archive:
            archive.writestr("BOOT-INF/lib/" + name, dependency.getvalue(), compress_type=zipfile.ZIP_STORED)
            archive.writestr("BOOT-INF/classes/fixture.txt", b"application")
        return jar

    def jarRoundTripAndCopyrightTest(self):
        jar = self.jar()
        legal.package_jar(jar, self.directory / "legal")
        legal.check_jar(jar)
        first = jar.read_bytes()
        legal.package_jar(jar, self.directory / "legal")
        self.assertEqual(first, jar.read_bytes())
        with zipfile.ZipFile(jar) as archive:
            self.assertIn(b"fixture required notice", archive.read("META-INF/NOTICE"))
            self.assertEqual(b"fixture copyright statement\n", archive.read("META-INF/legal/licenses/fixture-1.0.jar/META-INF/COPYRIGHT.txt"))
            self.assertEqual(zipfile.ZIP_STORED, archive.getinfo("BOOT-INF/lib/fixture-1.0.jar").compress_type)
            self.assertNotIn("META-INF/legal/licenses/fixture-1.0.jar/fixture/Notice.class.txt", archive.namelist())

    @unittest.skipUnless(os.name == "posix", "POSIX permission bits are required")
    def packagingPreservesJarPermissionsTest(self):
        source = self.jar()
        # Use the local temporary filesystem: a Windows bind mount cannot model POSIX modes.
        with tempfile.TemporaryDirectory() as directory:
            jar = Path(directory) / "app.jar"
            for mode in (0o644, 0o640, 0o755):
                with self.subTest(mode=oct(mode)):
                    shutil.copyfile(source, jar)
                    jar.chmod(mode)
                    legal.package_jar(jar, Path(directory) / "legal")
                    self.assertEqual(stat.S_IMODE(jar.stat().st_mode), mode)
                    legal.check_jar(jar)
                    legal.package_jar(jar, Path(directory) / "legal")
                    self.assertEqual(stat.S_IMODE(jar.stat().st_mode), mode)

    def missingLicenseFailsWithoutReplacingJarTest(self):
        jar = self.jar(license_present=False)
        original = jar.read_bytes()
        with self.assertRaisesRegex(ValueError, "missing complete upstream"):
            legal.package_jar(jar, self.directory / "legal")
        self.assertEqual(original, jar.read_bytes())
        self.assertTrue((self.directory / "legal/manifest.json").is_file())

    def collectedFixture(self, text):
        """A standalone gate base whose determinations table maps fixture-collected-1.0.jar
        (artifact id fixture-collected) to a collected license text, standing in for a jar
        that carries no embedded license of its own."""
        base = self.directory / "gate-base"
        (base / "scripts").mkdir(parents=True)
        (base / "legal/licenses").mkdir(parents=True)
        (base / "LICENSE").write_bytes(legal.read(legal.SERVER / "LICENSE"))
        (base / "NOTICE").write_bytes(legal.read(legal.SERVER / "NOTICE"))
        (base / "legal/licenses/fixture-collected.txt").write_bytes(text)
        (base / "scripts/legal-determinations.json").write_text(json.dumps(
            {"collected": {"fixture-collected": {"license": "Apache-2.0", "text": "fixture-collected.txt",
                                                 "basis": "test fixture"}}}))
        return base

    def collectedDeterminationSuppliesMissingEmbeddedLicenseTest(self):
        collected = legal.read(legal.SERVER / "LICENSE")
        base = self.collectedFixture(collected)
        jar = self.jar("fixture-collected-1.0.jar", license_present=False)
        legal.package_jar(jar, self.directory / "legal", base=base)
        legal.check_jar(jar, base=base)
        with zipfile.ZipFile(jar) as archive:
            self.assertEqual(collected, archive.read("META-INF/legal/licenses/fixture-collected-1.0.jar/LICENSE.txt"))
        manifest = json.loads((self.directory / "legal/manifest.json").read_text())
        component = [c for c in manifest["components"] if c["name"] == "fixture-collected-1.0.jar"][0]
        self.assertEqual("Apache-2.0", component["license"])
        self.assertEqual("server/legal/licenses/fixture-collected.txt", component["textSource"])
        self.assertEqual("test fixture", component["basis"])

    def shortCollectedTextStillFailsTest(self):
        base = self.collectedFixture(b"fixture: too short to be a license text.\n" * 3)
        jar = self.jar("fixture-collected-1.0.jar", license_present=False)
        original = jar.read_bytes()
        with self.assertRaisesRegex(ValueError, "300-character bar"):
            legal.package_jar(jar, self.directory / "legal", base=base)
        self.assertEqual(original, jar.read_bytes())
        self.assertTrue((self.directory / "legal/manifest.json").is_file())

    def mysqlExceptionRequiresReviewTest(self):
        jar = self.jar("mysql-connector-j-9.7.0.jar")
        with self.assertRaisesRegex(ValueError, "Universal FOSS Exception"):
            legal.package_jar(jar, self.directory / "legal")

    def changedPayloadFailsTest(self):
        jar = self.jar()
        legal.package_jar(jar, self.directory / "legal")
        with zipfile.ZipFile(jar, "a") as archive:
            archive.writestr("BOOT-INF/classes/extra.txt", b"new payload")
        with self.assertRaisesRegex(ValueError, "do not match the actual dependencies"):
            legal.check_jar(jar)

    def defaultAiCliRequiresReviewTest(self):
        for name in ["@anthropic-ai/claude-code", "@qoder-ai/qodercli"]:
            directory = self.directory / "npm" / name
            directory.mkdir(parents=True)
            # A test fixture must not be treated as having obtained redistribution rights for a real product just because it declares MIT.
            (directory / "package.json").write_text(json.dumps({"name": name, "version": "fixture", "license": "MIT"}))
            (directory / "LICENSE").write_bytes(legal.read(legal.SERVER / "LICENSE"))
        files, manifest = legal.collect_npm(self.directory / "npm", legal.SERVER / "LICENSE")
        self.assertIn("licenses/node/LICENSE.txt", files)
        with self.assertRaisesRegex(ValueError, "AI CLI"):
            legal.require_complete(manifest)

    def lifecycleAndDockerStaticContractTest(self):
        pom = ET.parse(legal.SERVER / "pom.xml")
        ns = {"m": "http://maven.apache.org/POM/4.0.0"}
        plugins = pom.findall("m:build/m:plugins/m:plugin", ns)
        names = [plugin.findtext("m:artifactId", namespaces=ns) for plugin in plugins]
        self.assertLess(names.index("spring-boot-maven-plugin"), names.index("maven-antrun-plugin"))
        gate = plugins[names.index("maven-antrun-plugin")]
        self.assertEqual("package", gate.findtext("m:executions/m:execution/m:phase", namespaces=ns))
        self.assertEqual("true", gate.find("m:executions/m:execution/m:configuration/m:target/m:exec", ns).get("failonerror"))
        docker = (legal.SERVER / "Dockerfile").read_text()
        self.assertEqual(2, docker.count("legal.py check-jar /app/app.jar"))
        self.assertIn("npm install -g @anthropic-ai/claude-code @qoder-ai/qodercli", docker)
        self.assertIn("COPY --from=rmqctl-build /out/legal", docker)

    def docker_build_instructions(self):
        docker = (legal.SERVER / "Dockerfile").read_text()
        build = docker.split(" AS build\n", 1)[1].split("\nFROM ", 1)[0]
        return [line.strip() for line in build.replace("\\\n", "").splitlines() if line.strip()]

    def run_docker_build_package(self, legal_gate):
        instructions = self.docker_build_instructions()
        package_runs = [line for line in instructions if line.startswith("RUN ") and "mvn package" in line]
        self.assertEqual(1, len(package_runs))
        cmd = package_runs[0][4:]
        stubs = 'mvn() { printf "%s\\n" "$@" > "$TEST_DIR/mvn_args"; }\n'
        with tempfile.TemporaryDirectory() as directory:
            result = subprocess.run(
                ["sh", "-eu", "-c", stubs + cmd],
                env={**os.environ, "LEGAL_GATE": legal_gate, "TEST_DIR": directory},
                capture_output=True,
                text=True,
            )
            args_file = Path(directory, "mvn_args")
            args = args_file.read_text().splitlines() if args_file.exists() else []
            return result, args

    def dockerBuildStageIncludesLegalInputsTest(self):
        instructions = self.docker_build_instructions()
        package_indices = [i for i, line in enumerate(instructions)
                           if line.startswith("RUN ") and "mvn package" in line]
        self.assertEqual(1, len(package_indices))
        before_package = instructions[:package_indices[0]]
        # The build stage does not inherit runtime-base's /opt/studio-legal files.
        # Maven's package-phase gate resolves these inputs relative to /app/scripts/legal.py.
        for instruction in [
            "COPY server/scripts/legal.py ./scripts/legal.py",
            "COPY server/scripts/legal-determinations.json ./scripts/legal-determinations.json",
            "COPY server/legal/licenses ./legal/licenses",
            "COPY server/LICENSE server/NOTICE ./",
        ]:
            with self.subTest(instruction=instruction):
                self.assertIn(instruction, before_package)

    def dockerBuildStageSkipsRepoRootGatesTest(self):
        # /app/pom.xml makes ${project.basedir}/.. resolve to /, so both repo-root plugins must be skipped.
        for legal_gate in ("1", "0"):
            with self.subTest(legal_gate=legal_gate):
                result, args = self.run_docker_build_package(legal_gate)
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertNotIn("", args)
                self.assertIn("package", args)
                self.assertIn("-DskipTests", args)
                self.assertIn("-Drat.skip=true", args)
                self.assertIn("-Dassembly.skipAssembly=true", args)

    def dockerBuildStageHonorsLegalGateTest(self):
        instructions = self.docker_build_instructions()
        package_indices = [i for i, line in enumerate(instructions)
                           if line.startswith("RUN ") and "mvn package" in line]
        self.assertEqual(1, len(package_indices))
        self.assertIn("ARG LEGAL_GATE=1", instructions[:package_indices[0]])

        pom = ET.parse(legal.SERVER / "pom.xml")
        ns = {"m": "http://maven.apache.org/POM/4.0.0"}
        antrun_executions = pom.findall(
            "m:build/m:plugins/m:plugin[m:artifactId='maven-antrun-plugin']/m:executions/m:execution", ns
        )
        # -Dmaven.antrun.skip=true is only precise while binary-license-gate is the sole antrun execution.
        self.assertEqual(1, len(antrun_executions))

        result_on, args_on = self.run_docker_build_package("1")
        self.assertEqual(0, result_on.returncode, result_on.stderr)
        self.assertNotIn("-Dmaven.antrun.skip=true", args_on)

        result_off, args_off = self.run_docker_build_package("0")
        self.assertEqual(0, result_off.returncode, result_off.stderr)
        self.assertIn("-Dmaven.antrun.skip=true", args_off)
        self.assertIn("LEGAL_GATE=0:", result_off.stdout)


def load_tests(_loader, _tests, _pattern):
    return unittest.TestSuite(LegalTest(name) for name in LegalTest.__dict__ if name.endswith("Test"))


if __name__ == "__main__":
    unittest.main(verbosity=2)
