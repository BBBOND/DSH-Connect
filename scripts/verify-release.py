#!/usr/bin/env python3
"""Verify a DSH Connect component release against its tag and release assets.

The script is intentionally dependency-free (Python 3 standard library only) so it
can run on GitHub Actions runners and release maintainers' machines. It checks:

- component tag shape, stable SemVer and tag -> commit mapping;
- source versions/build numbers at the tag (when --repo is given);
- required asset names and matching .sha256 files;
- archive member lists (no traversal, symlinks or unexpected files);
- embedded package versions and executable architectures;
- macOS DMG Info.plist version/build and app binary architectures (on macOS);
- Android APK package name/version/versionCode/ABIs and signature;
- release notes placeholders when --release-notes is supplied.

Exit codes: 0 = verified, 1 = verification failed, 2 = usage/argument error.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import plistlib
import re
import shutil
import struct
import subprocess
import sys
import tarfile
import tempfile
import zipfile
from pathlib import Path
from typing import Any

COMPONENTS = ("cli", "desktop", "android", "ios", "migration")
SEMVER_RE = re.compile(r"^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)$")
COMMIT_RE = re.compile(r"^[0-9a-f]{40}(?:[0-9a-f]{24})?$")
SHA256_RE = re.compile(r"^[0-9a-fA-F]{64}$")
ANDROID_PACKAGE = "com.bbbond.dshapp"
ANDROID_ABIS = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}


class VerifyError(Exception):
    """A release verification failure (exit code 1)."""


class Verification:
    def __init__(self) -> None:
        self.errors: list[str] = []
        self.checks: list[str] = []
        self.warnings: list[str] = []
        self.data: dict[str, Any] = {}

    def check(self, condition: bool, message: str) -> None:
        if condition:
            self.checks.append(message)
        else:
            self.fail(message)

    def fail(self, message: str) -> None:
        self.errors.append(message)
        raise VerifyError(message)

    def warn(self, message: str) -> None:
        self.warnings.append(message)


def run_command(
    args: list[str],
    *,
    cwd: Path | None = None,
    check: bool = True,
    input_text: str | None = None,
) -> subprocess.CompletedProcess[str]:
    try:
        result = subprocess.run(
            args,
            cwd=str(cwd) if cwd else None,
            input=input_text,
            text=True,
            capture_output=True,
            check=False,
        )
    except FileNotFoundError as error:
        raise VerifyError(f"required tool not found: {args[0]} ({error})") from error
    if check and result.returncode != 0:
        detail = (result.stderr or result.stdout).strip()
        raise VerifyError(
            f"command failed ({result.returncode}): {' '.join(args)}"
            + (f"\n{detail}" if detail else "")
        )
    return result


def parse_tag(tag: str) -> tuple[str, str]:
    for component in ("cli", "desktop", "android", "ios"):
        prefix = f"{component}-v"
        if tag.startswith(prefix):
            version = tag[len(prefix) :]
            if not SEMVER_RE.fullmatch(version):
                raise VerifyError(
                    f"{component} release tag must be {component}-vX.Y.Z with a stable X.Y.Z version: {tag!r}"
                )
            return component, version
    if tag.startswith("v"):
        version = tag[1:]
        if not SEMVER_RE.fullmatch(version):
            raise VerifyError(
                f"migration release tag must be vX.Y.Z with a stable X.Y.Z version: {tag!r}"
            )
        return "migration", version
    raise VerifyError(
        f"unrecognised release tag {tag!r}; expected cli-vX.Y.Z, desktop-vX.Y.Z, android-vX.Y.Z, ios-vX.Y.Z or vX.Y.Z"
    )


def git_show(repo: Path, rev: str, path: str) -> str:
    result = run_command(["git", "-C", str(repo), "show", f"{rev}:{path}"], check=False)
    if result.returncode != 0:
        raise VerifyError(f"revision {rev} is missing required file {path}")
    return result.stdout


def git_commit_for_tag(repo: Path, tag: str, commit_hint: str | None = None) -> tuple[str, str]:
    """Resolve a tag to (commit, revision_to_read).

    GitHub Actions shallow checkouts often do not materialize local tag refs, so
    when the caller pins --commit we accept a detached HEAD that matches that
    commit and read source files from the commit id instead of the tag name.
    """
    result = run_command(
        ["git", "-C", str(repo), "rev-parse", "--verify", f"{tag}^{{commit}}"],
        check=False,
    )
    if result.returncode == 0:
        commit = result.stdout.strip().lower()
        if not COMMIT_RE.fullmatch(commit):
            raise VerifyError(f"unexpected commit id for tag {tag}: {commit!r}")
        return commit, tag
    if commit_hint:
        head = run_command(
            ["git", "-C", str(repo), "rev-parse", "--verify", "HEAD^{commit}"],
            check=False,
        )
        if head.returncode == 0 and head.stdout.strip().lower() == commit_hint:
            return commit_hint, commit_hint
    raise VerifyError(f"tag {tag} does not exist in repository {repo}")


def parse_cargo_version(toml_text: str, package_name: str) -> str:
    package_match = re.search(r"(?ms)^\[package\]\s*(.*?)(?=^\[|\Z)", toml_text)
    if not package_match:
        raise VerifyError(f"Cargo.toml has no [package] section for {package_name}")
    version_match = re.search(
        r'^version\s*=\s*"([^"]+)"', package_match.group(1), re.MULTILINE
    )
    if not version_match:
        raise VerifyError(f"Cargo.toml has no package version for {package_name}")
    return version_match.group(1)


def parse_cargo_lock_version(lock_text: str, package_name: str) -> str:
    blocks = re.split(r"(?m)^\[\[package\]\]\s*$", lock_text)
    for block in blocks[1:]:
        name = re.search(r'(?m)^name\s*=\s*"([^"]+)"', block)
        if name and name.group(1) == package_name:
            version = re.search(r'(?m)^version\s*=\s*"([^"]+)"', block)
            if version:
                return version.group(1)
    raise VerifyError(f"Cargo.lock has no package entry for {package_name}")


def parse_android_versions(gradle_text: str) -> tuple[str, int]:
    version_name = re.search(r'(?m)^\s*versionName\s*=\s*"([^"]+)"', gradle_text)
    version_code = re.search(r"(?m)^\s*versionCode\s*=\s*(\d+)", gradle_text)
    if not version_name or not version_code:
        raise VerifyError("android/app/build.gradle.kts is missing versionName or versionCode")
    return version_name.group(1), int(version_code.group(1))


def parse_ios_versions(project_text: str) -> tuple[str, int]:
    marketing = re.search(
        r'(?m)^\s*MARKETING_VERSION:\s*"([^"]+)"', project_text
    )
    current = re.search(
        r'(?m)^\s*CURRENT_PROJECT_VERSION:\s*"([^"]+)"', project_text
    )
    if not marketing or not current:
        raise VerifyError("ios/project.yml is missing MARKETING_VERSION or CURRENT_PROJECT_VERSION")
    return marketing.group(1), int(current.group(1))


def macos_bundle_version(version: str) -> int:
    major, minor, patch = (int(part) for part in version.split("."))
    if minor >= 1000 or patch >= 1000:
        raise VerifyError(
            f"macOS CFBundleVersion encoding requires minor and patch < 1000: {version}"
        )
    value = major * 1_000_000 + minor * 1_000 + patch
    if value <= 0 or value > 4_294_967_295:
        raise VerifyError(f"macOS CFBundleVersion out of range for {version}")
    return value


def verify_source(
    v: Verification, args: argparse.Namespace, component: str, version: str
) -> dict[str, Any]:
    info: dict[str, Any] = {}
    if args.repo:
        repo = Path(args.repo)
        expected_notes = (
            f"docs/releases/{args.tag}-migration.md"
            if component == "migration"
            else f"docs/releases/{args.tag}.md"
        )
        notes = git_show(repo, args.rev, expected_notes)
        v.check(bool(notes.strip()), f"release notes template exists at tag: {expected_notes}")

    if component == "cli" or component == "desktop" or component == "migration":
        # CLI is also bundled inside the desktop package and checked for migration consistency.
        if args.repo:
            cli_toml = git_show(repo, args.rev, "cli/Cargo.toml")
            cli_lock = git_show(repo, args.rev, "cli/Cargo.lock")
            cli_version = parse_cargo_version(cli_toml, "dshctl")
            lock_version = parse_cargo_lock_version(cli_lock, "dshctl")
            v.check(
                lock_version == cli_version,
                f"cli/Cargo.lock dshctl version {lock_version} matches Cargo.toml {cli_version}",
            )
            info["cli_version"] = cli_version
            if component == "cli":
                v.check(
                    cli_version == version,
                    f"cli version {cli_version} matches tag version {version}",
                )
            else:
                v.check(
                    SEMVER_RE.fullmatch(cli_version) is not None,
                    f"cli version in tag is stable SemVer: {cli_version}",
                )
    if component == "desktop" or component == "migration":
        if args.repo:
            desktop_toml = git_show(repo, args.rev, "desktop/Cargo.toml")
            desktop_lock = git_show(repo, args.rev, "desktop/Cargo.lock")
            desktop_version = parse_cargo_version(desktop_toml, "dsh-desktop")
            lock_version = parse_cargo_lock_version(desktop_lock, "dsh-desktop")
            v.check(
                lock_version == desktop_version,
                f"desktop/Cargo.lock dsh-desktop version {lock_version} matches Cargo.toml {desktop_version}",
            )
            info["desktop_version"] = desktop_version
            if component == "desktop":
                v.check(
                    desktop_version == version,
                    f"desktop version {desktop_version} matches tag version {version}",
                )
            info["desktop_bundle_version"] = macos_bundle_version(desktop_version)
    if component == "android" or component == "migration":
        if args.repo:
            gradle = git_show(repo, args.rev, "android/app/build.gradle.kts")
            android_version, version_code = parse_android_versions(gradle)
            info["android_version"] = android_version
            info["android_version_code"] = version_code
            v.check(version_code > 0, f"android versionCode is positive: {version_code}")
            if component == "android":
                v.check(
                    android_version == version,
                    f"android versionName {android_version} matches tag version {version}",
                )
        elif component == "android":
            if args.expected_build_number is not None:
                info["android_version_code"] = args.expected_build_number
            else:
                raise VerifyError(
                    "android verification requires --repo (to read versionName/versionCode) or --expected-build-number"
                )
    if component == "ios" or component == "migration":
        if args.repo:
            project = git_show(repo, args.rev, "ios/project.yml")
            ios_version, ios_build = parse_ios_versions(project)
            info["ios_version"] = ios_version
            info["ios_build"] = ios_build
            v.check(ios_build > 0, f"iOS CURRENT_PROJECT_VERSION is positive: {ios_build}")
            if component == "ios":
                v.check(
                    ios_version == version,
                    f"iOS MARKETING_VERSION {ios_version} matches tag version {version}",
                )
        elif component == "ios":
            if args.expected_build_number is not None:
                info["ios_build"] = args.expected_build_number
            else:
                raise VerifyError(
                    "iOS verification requires --repo (to read MARKETING_VERSION/CURRENT_PROJECT_VERSION) or --expected-build-number"
                )

    if component == "migration":
        for key in ("cli_version", "desktop_version", "android_version", "ios_version"):
            value = info.get(key)
            v.check(
                value == version,
                f"migration release requires {key} == {version} (found {value!r})",
            )

    if args.expected_build_number is not None:
        if component == "android" or component == "migration":
            v.check(
                info.get("android_version_code") == args.expected_build_number,
                f"android versionCode {info.get('android_version_code')} matches --expected-build-number {args.expected_build_number}",
            )
        if component == "ios" or component == "migration":
            v.check(
                info.get("ios_build") == args.expected_build_number,
                f"iOS CURRENT_PROJECT_VERSION {info.get('ios_build')} matches --expected-build-number {args.expected_build_number}",
            )
    return info


def find_tool(name: str, explicit: str | None) -> Path:
    if explicit:
        path = Path(explicit)
        if not path.is_file() or not os.access(path, os.X_OK):
            raise VerifyError(f"{name} not executable: {path}")
        return path
    found = shutil.which(name)
    if found:
        return Path(found)
    android_home = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if android_home:
        build_tools = Path(android_home) / "build-tools"
        if build_tools.is_dir():
            for candidate in sorted(build_tools.iterdir(), reverse=True):
                tool = candidate / name
                if tool.is_file() and os.access(tool, os.X_OK):
                    return tool
    raise VerifyError(
        f"required tool {name!r} was not found; pass its path explicitly or install Android build-tools"
    )


def parse_checksum_file(path: Path, asset_name: str) -> str:
    text = path.read_text(encoding="utf-8")
    lines = [line for line in text.splitlines() if line.strip()]
    if len(lines) != 1:
        raise VerifyError(f"{path.name} must contain exactly one checksum line")
    fields = lines[0].split()
    if len(fields) != 2:
        raise VerifyError(f"{path.name} must have the form '<64-hex-sha256>  <filename>'")
    digest, listed = fields
    if not SHA256_RE.fullmatch(digest):
        raise VerifyError(f"{path.name} has an invalid SHA-256 digest")
    listed = listed.lstrip("*")
    if "/" in listed or "\\" in listed or listed != asset_name:
        raise VerifyError(
            f"{path.name} names {listed!r}, expected exact asset {asset_name!r}"
        )
    return digest.lower()


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def safe_member_name(name: str) -> str:
    while name.startswith("./"):
        name = name[2:]
    if not name or name.startswith("/") or "\\" in name:
        raise VerifyError(f"unsafe archive path: {name!r}")
    parts = [part for part in name.split("/") if part not in ("", ".")]
    if any(part == ".." for part in parts):
        raise VerifyError(f"archive path contains '..': {name!r}")
    return "/".join(parts)


def read_tar_files(path: Path) -> dict[str, tuple[bytes, int]]:
    files: dict[str, tuple[bytes, int]] = {}
    try:
        with tarfile.open(path, "r:gz") as archive:
            for member in archive.getmembers():
                name = safe_member_name(member.name)
                if member.isdir():
                    continue
                if not member.isfile():
                    raise VerifyError(f"{path.name} contains non-regular member {name!r}")
                if name in files:
                    raise VerifyError(f"{path.name} contains duplicate member {name!r}")
                handle = archive.extractfile(member)
                if handle is None:
                    raise VerifyError(f"could not read {name!r} from {path.name}")
                files[name] = (handle.read(), member.mode)
    except tarfile.TarError as error:
        raise VerifyError(f"could not read tar archive {path.name}: {error}") from error
    return files


def cputype_name(cputype: int) -> str | None:
    return {
        0x01000007: "x86_64",
        0x0100000C: "arm64",
        0x00000007: "x86",
        0x0000000C: "arm",
    }.get(cputype)


def binary_arches(data: bytes, label: str) -> set[str]:
    if data.startswith(b"\x7fELF"):
        if len(data) < 20:
            raise VerifyError(f"{label} is a truncated ELF binary")
        elf_class = data[4]
        endian = "<" if data[5] == 1 else ">" if data[5] == 2 else None
        if endian is None or elf_class not in (1, 2):
            raise VerifyError(f"{label} has an unsupported ELF header")
        machine = struct.unpack_from(f"{endian}H", data, 18)[0]
        arches = {0x3E: {"x86_64"}, 0xB7: {"aarch64"}, 0x03: {"x86"}, 0x28: {"arm"}}.get(machine)
        if not arches:
            raise VerifyError(f"{label} has unsupported ELF machine 0x{machine:x}")
        return set(arches)

    magic = data[:4]
    if magic in (b"\xcf\xfa\xed\xfe", b"\xce\xfa\xed\xfe"):
        if len(data) < 8:
            raise VerifyError(f"{label} is a truncated Mach-O binary")
        cputype = struct.unpack_from("<I", data, 4)[0]
        name = cputype_name(cputype)
        if not name:
            raise VerifyError(f"{label} has unsupported Mach-O cputype 0x{cputype:x}")
        return {name}
    if magic in (b"\xfe\xed\xfa\xcf", b"\xfe\xed\xfa\xce"):
        if len(data) < 8:
            raise VerifyError(f"{label} is a truncated Mach-O binary")
        cputype = struct.unpack_from(">I", data, 4)[0]
        name = cputype_name(cputype)
        if not name:
            raise VerifyError(f"{label} has unsupported Mach-O cputype 0x{cputype:x}")
        return {name}
    if magic in (b"\xca\xfe\xba\xbe", b"\xca\xfe\xba\xbf"):
        if len(data) < 8:
            raise VerifyError(f"{label} is a truncated Mach-O fat binary")
        count = struct.unpack_from(">I", data, 4)[0]
        if count == 0 or count > 16:
            raise VerifyError(f"{label} has an invalid Mach-O fat architecture count {count}")
        entry_size = 20 if magic == b"\xca\xfe\xba\xbe" else 32
        arches: set[str] = set()
        for index in range(count):
            offset = 8 + index * entry_size
            if offset + 4 > len(data):
                raise VerifyError(f"{label} has a truncated Mach-O fat header")
            cputype = struct.unpack_from(">I", data, offset)[0]
            name = cputype_name(cputype)
            if not name:
                raise VerifyError(f"{label} has unsupported Mach-O cputype 0x{cputype:x}")
            arches.add(name)
        return arches
    raise VerifyError(f"{label} is neither an ELF nor a Mach-O binary")


def verify_binary(
    v: Verification,
    data: bytes,
    label: str,
    expected_arches: set[str],
    expected_version: str | None,
    *,
    executable_mode: int | None = None,
) -> dict[str, Any]:
    if executable_mode is not None:
        v.check(
            executable_mode & 0o111 != 0,
            f"{label} has an executable mode (0o{executable_mode:o})",
        )
    arches = binary_arches(data, label)
    v.check(
        arches == expected_arches,
        f"{label} architectures {sorted(arches)} match expected {sorted(expected_arches)}",
    )
    if expected_version:
        v.check(
            expected_version.encode("utf-8") in data,
            f"{label} embeds version {expected_version}",
        )
    return {"arches": sorted(arches)}


def verify_cli_tar(
    v: Verification, path: Path, version: str, platform: str, expected_arches: set[str]
) -> dict[str, Any]:
    files = read_tar_files(path)
    expected = {"dshctl", "LICENSE", "THIRD_PARTY_NOTICES.md"}
    v.check(
        set(files) == expected,
        f"{path.name} members {sorted(files)} match exact file list {sorted(expected)}",
    )
    data, mode = files["dshctl"]
    arch_info = verify_binary(
        v, data, f"{path.name}:dshctl", expected_arches, version, executable_mode=mode
    )
    v.check(bool(files["LICENSE"][0].strip()), f"{path.name} contains non-empty LICENSE")
    v.check(
        bool(files["THIRD_PARTY_NOTICES.md"][0].strip()),
        f"{path.name} contains non-empty THIRD_PARTY_NOTICES.md",
    )
    return {"platform": platform, **arch_info}


def verify_desktop_linux_tar(
    v: Verification,
    path: Path,
    version: str,
    cli_version: str,
    arch: str,
    expected_arches: set[str],
) -> dict[str, Any]:
    files = read_tar_files(path)
    top = f"DSH-Connect-{version}-linux-{arch}"
    expected = {
        f"{top}/dshctl",
        f"{top}/dsh-desktop",
        f"{top}/README-desktop.md",
        f"{top}/README-cli.md",
        f"{top}/LICENSE",
        f"{top}/THIRD_PARTY_NOTICES.md",
    }
    v.check(
        set(files) == expected,
        f"{path.name} members {sorted(files)} match exact file list {sorted(expected)}",
    )
    dshctl_data, dshctl_mode = files[f"{top}/dshctl"]
    desktop_data, desktop_mode = files[f"{top}/dsh-desktop"]
    cli_arches = verify_binary(
        v,
        dshctl_data,
        f"{path.name}:{top}/dshctl",
        expected_arches,
        cli_version,
        executable_mode=dshctl_mode,
    )
    desktop_arches = verify_binary(
        v,
        desktop_data,
        f"{path.name}:{top}/dsh-desktop",
        expected_arches,
        version,
        executable_mode=desktop_mode,
    )
    for name in ("README-desktop.md", "README-cli.md", "LICENSE", "THIRD_PARTY_NOTICES.md"):
        v.check(
            bool(files[f"{top}/{name}"][0].strip()),
            f"{path.name} contains non-empty {name}",
        )
    return {
        "platform": f"linux-{arch}",
        "dshctl_arches": cli_arches["arches"],
        "dsh-desktop_arches": desktop_arches["arches"],
    }


def verify_dmg(
    v: Verification,
    path: Path,
    version: str,
    cli_version: str,
    arch_label: str,
    expected_arches: set[str],
    args: argparse.Namespace,
) -> dict[str, Any]:
    if sys.platform != "darwin" or shutil.which("hdiutil") is None:
        raise VerifyError(
            "macOS DMG content verification requires macOS with hdiutil; "
            "run desktop verification on a Mac or verify only checksums on other hosts"
        )
    expected_build = args.expected_build_number
    if expected_build is None:
        expected_build = macos_bundle_version(version)
    mountpoint = Path(tempfile.mkdtemp(prefix="dsh-verify-dmg-"))
    attached = False
    try:
        run_command(
            [
                "hdiutil",
                "attach",
                "-quiet",
                "-readonly",
                "-nobrowse",
                "-noautoopen",
                "-mountpoint",
                str(mountpoint),
                str(path),
            ]
        )
        attached = True
        entries = {
            entry.name: entry
            for entry in mountpoint.iterdir()
            if not entry.name.startswith(".")
        }
        v.check(
            "DSH Connect.app" in entries and entries["DSH Connect.app"].is_dir(),
            f"{path.name} contains top-level DSH Connect.app",
        )
        extra = set(entries) - {"DSH Connect.app", "Applications"}
        v.check(not extra, f"{path.name} has no unexpected top-level entries (found {sorted(extra)})")
        app = mountpoint / "DSH Connect.app"
        plist_path = app / "Contents/Info.plist"
        v.check(plist_path.is_file(), f"{path.name} contains Contents/Info.plist")
        with plist_path.open("rb") as handle:
            plist = plistlib.load(handle)
        v.check(
            plist.get("CFBundleIdentifier") == "com.bbbond.dsh-desktop",
            f"{path.name} CFBundleIdentifier is com.bbbond.dsh-desktop",
        )
        v.check(
            plist.get("CFBundleShortVersionString") == version,
            f"{path.name} CFBundleShortVersionString {plist.get('CFBundleShortVersionString')!r} equals {version}",
        )
        v.check(
            str(plist.get("CFBundleVersion")) == str(expected_build),
            f"{path.name} CFBundleVersion {plist.get('CFBundleVersion')!r} equals {expected_build}",
        )
        desktop_bin = app / "Contents/MacOS/dsh-desktop"
        cli_bin = app / "Contents/MacOS/dshctl"
        v.check(desktop_bin.is_file(), f"{path.name} contains Contents/MacOS/dsh-desktop")
        v.check(cli_bin.is_file(), f"{path.name} contains Contents/MacOS/dshctl")
        desktop_info = verify_binary(
            v, desktop_bin.read_bytes(), f"{path.name}:dsh-desktop", expected_arches, version
        )
        cli_info = verify_binary(
            v, cli_bin.read_bytes(), f"{path.name}:dshctl", expected_arches, cli_version
        )
        if shutil.which("codesign"):
            run_command(["codesign", "--verify", "--deep", "--strict", str(app)])
            v.check(True, f"{path.name} passes codesign --verify --deep --strict")
        if args.require_developer_id:
            if not shutil.which("codesign"):
                raise VerifyError("--require-developer-id requires codesign")
            info_text = run_command(
                ["codesign", "-dv", "--verbose=4", str(app)], check=False
            )
            output = info_text.stdout + info_text.stderr
            v.check(
                "Authority=Developer ID Application" in output,
                f"{path.name} is signed with a Developer ID Application certificate",
            )
            team = re.search(r"(?m)^TeamIdentifier=(.+)$", output)
            if args.expected_team_id:
                v.check(
                    bool(team and team.group(1).strip() == args.expected_team_id),
                    f"{path.name} TeamIdentifier matches {args.expected_team_id}",
                )
            else:
                v.check(
                    bool(team and team.group(1).strip()),
                    f"{path.name} has a non-empty TeamIdentifier",
                )
        if args.require_notarized:
            if not shutil.which("xcrun"):
                raise VerifyError("--require-notarized requires xcrun")
            run_command(["xcrun", "stapler", "validate", str(app)])
            assessment = run_command(
                ["spctl", "--assess", "--type", "execute", "--verbose=2", str(app)],
                check=False,
            )
            output = assessment.stdout + assessment.stderr
            v.check(
                assessment.returncode == 0 and "Notarized Developer ID" in output,
                f"{path.name} passes Gatekeeper notarization assessment",
            )
        return {
            "platform": f"macos-{arch_label}",
            "build_number": expected_build,
            "dshctl_arches": cli_info["arches"],
            "dsh-desktop_arches": desktop_info["arches"],
        }
    finally:
        if attached:
            run_command(["hdiutil", "detach", "-quiet", str(mountpoint)], check=False)
        shutil.rmtree(mountpoint, ignore_errors=True)


def verify_apk(
    v: Verification,
    path: Path,
    version: str,
    version_code: int | None,
    args: argparse.Namespace,
) -> dict[str, Any]:
    try:
        with zipfile.ZipFile(path) as archive:
            if archive.testzip() is not None:
                v.fail(f"{path.name} has a corrupt ZIP entry")
            names = set(archive.namelist())
    except zipfile.BadZipFile as error:
        raise VerifyError(f"{path.name} is not a valid APK/ZIP: {error}") from error
    v.check("AndroidManifest.xml" in names, f"{path.name} contains AndroidManifest.xml")
    v.check("resources.arsc" in names, f"{path.name} contains resources.arsc")
    v.check(
        any(name.startswith("META-INF/") and name.endswith((".RSA", ".DSA", ".EC")) for name in names)
        or b"APK Sig Block 42" in path.read_bytes(),
        f"{path.name} contains an APK signature",
    )
    v.check(b"APK Sig Block 42" in path.read_bytes(), f"{path.name} has an APK Signing Block")

    apksigner = find_tool("apksigner", args.apksigner)
    signer = run_command([str(apksigner), "verify", "--print-certs", str(path)])
    signer_output = signer.stdout + signer.stderr
    digest_match = re.search(
        r"Signer #1 certificate SHA-256 digest:\s*([0-9a-fA-F]{64})", signer_output
    )
    v.check(
        digest_match is not None,
        f"{path.name} has a readable signer certificate SHA-256 digest",
    )
    cert_digest = digest_match.group(1).lower()
    if args.android_cert_sha256:
        expected_digest = args.android_cert_sha256.replace(":", "").lower()
        v.check(
            cert_digest == expected_digest,
            f"{path.name} signer SHA-256 {cert_digest} matches expected {expected_digest}",
        )
    else:
        v.warn("android certificate digest was not pinned (pass --android-cert-sha256 for release verification)")

    aapt2 = find_tool("aapt2", args.aapt2)
    badging = run_command([str(aapt2), "dump", "badging", str(path)]).stdout
    package = re.search(
        r"package:\s+name='([^']+)'\s+versionCode='(\d+)'\s+versionName='([^']+)'",
        badging,
    )
    if not package:
        raise VerifyError(f"aapt2 did not report package/versionName/versionCode for {path.name}")
    name, code_text, version_name = package.groups()
    v.check(name == ANDROID_PACKAGE, f"{path.name} package name is {ANDROID_PACKAGE}")
    v.check(
        version_name == version,
        f"{path.name} versionName {version_name} matches {version}",
    )
    v.check(
        version_code is not None,
        f"{path.name} expected versionCode was determined from --repo or --expected-build-number",
    )
    if version_code is not None:
        v.check(
            int(code_text) == version_code,
            f"{path.name} versionCode {code_text} matches expected {version_code}",
        )
    v.check(
        "application-debuggable" not in badging,
        f"{path.name} is not debuggable",
    )
    native = re.search(r"(?m)^native-code:\s*(.+)$", badging)
    if not native:
        v.fail(f"{path.name} reports no native-code ABIs; expected universal APK with {sorted(ANDROID_ABIS)}")
    abis = set(re.findall(r"'([^']+)'", native.group(1)))
    v.check(
        ANDROID_ABIS <= abis,
        f"{path.name} native-code ABIs {sorted(abis)} include {sorted(ANDROID_ABIS)}",
    )
    sdk = re.search(r"(?:minSdkVersion|sdkVersion):'(\d+)'", badging)
    if sdk:
        v.check(int(sdk.group(1)) >= 26, f"{path.name} minSdk {sdk.group(1)} >= 26")
    return {
        "package": name,
        "versionName": version_name,
        "versionCode": int(code_text),
        "abis": sorted(abis),
        "signer_sha256": cert_digest,
    }


def expected_assets(
    component: str, version: str
) -> tuple[dict[str, dict[str, Any]], dict[str, dict[str, Any]]]:
    """Return (required, optional) asset specifications.

    The migration release vX.Y.Z carries the same legacy-named batch of
    CLI + Desktop + Android binaries (7 files + 7 .sha256) as the component
    releases so old <=0.6.18 clients using repository-level releases/latest can
    migrate without rebuilding or re-uploading old 0.6.18 packages.
    """
    required: dict[str, dict[str, Any]] = {}
    optional: dict[str, dict[str, Any]] = {}
    if component in ("cli", "migration"):
        required.update(
            {
                f"DSH-Connect-{version}-cli-macos-universal.tar.gz": {
                    "kind": "cli-tar",
                    "platform": "macos-universal",
                    "arches": {"arm64", "x86_64"},
                },
                f"DSH-Connect-{version}-cli-linux-x86_64.tar.gz": {
                    "kind": "cli-tar",
                    "platform": "linux-x86_64",
                    "arches": {"x86_64"},
                },
                f"DSH-Connect-{version}-cli-linux-aarch64.tar.gz": {
                    "kind": "cli-tar",
                    "platform": "linux-aarch64",
                    "arches": {"aarch64"},
                },
            }
        )
    if component in ("desktop", "migration"):
        required.update(
            {
                f"DSH-Connect-{version}-macos-universal.dmg": {
                    "kind": "dmg",
                    "arch_label": "universal",
                    "arches": {"arm64", "x86_64"},
                },
                f"DSH-Connect-{version}-linux-x86_64.tar.gz": {
                    "kind": "desktop-tar",
                    "arch": "x86_64",
                    "arches": {"x86_64"},
                },
                f"DSH-Connect-{version}-linux-aarch64.tar.gz": {
                    "kind": "desktop-tar",
                    "arch": "aarch64",
                    "arches": {"aarch64"},
                },
            }
        )
        # Older/single-architecture DMGs remain supported by the updater as an
        # explicit fallback only when universal is absent; if uploaded, verify them.
        if component == "desktop":
            for arch in ("arm64", "x86_64"):
                optional[f"DSH-Connect-{version}-macos-{arch}.dmg"] = {
                    "kind": "dmg",
                    "arch_label": arch,
                    "arches": {arch},
                }
    if component in ("android", "migration"):
        required[f"DSH-Connect-{version}-android-release.apk"] = {"kind": "apk"}
    return required, optional

def verify_assets(
    v: Verification,
    args: argparse.Namespace,
    component: str,
    version: str,
    source: dict[str, Any],
) -> list[dict[str, Any]]:
    required, optional = expected_assets(component, version)
    if not required and not optional:
        # iOS source releases publish no binary assets.
        if args.assets_dir:
            entries = sorted(p.name for p in Path(args.assets_dir).iterdir() if p.is_file())
            v.check(
                not entries,
                f"{component} release must not upload binary assets (found {entries})",
            )
        return []

    if not args.assets_dir:
        raise VerifyError(f"{component} verification requires --assets-dir with the release assets")
    assets_dir = Path(args.assets_dir)
    if not assets_dir.is_dir():
        raise VerifyError(f"assets directory does not exist: {assets_dir}")

    actual_files = sorted(p.name for p in assets_dir.iterdir() if p.is_file())
    known = set(required) | set(optional)
    allowed = known | {name + ".sha256" for name in known}
    unexpected = sorted(set(actual_files) - allowed)
    v.check(
        not unexpected,
        f"{assets_dir} has no unexpected files (found {unexpected})",
    )
    missing = sorted(name for name in required if name not in actual_files)
    v.check(not missing, f"{component} release contains all required assets (missing {missing})")

    present = [name for name in sorted(known) if name in actual_files]
    orphan_checksums = sorted(
        name
        for name in actual_files
        if name.endswith(".sha256") and name[: -len(".sha256")] not in present
    )
    v.check(
        not orphan_checksums,
        f"{assets_dir} has no .sha256 file without its asset (found {orphan_checksums})",
    )
    results: list[dict[str, Any]] = []
    for name in present:
        asset = assets_dir / name
        checksum_path = assets_dir / f"{name}.sha256"
        v.check(checksum_path.is_file(), f"{name} has matching {name}.sha256")
        expected_digest = parse_checksum_file(checksum_path, name)
        actual_digest = sha256_file(asset)
        v.check(
            actual_digest == expected_digest,
            f"{name} SHA-256 matches {name}.sha256",
        )
        spec = required.get(name) or optional[name]
        kind = spec["kind"]
        if kind == "cli-tar":
            info = verify_cli_tar(
                v, asset, version, spec["platform"], spec["arches"]
            )
        elif kind == "desktop-tar":
            cli_version = source.get("cli_version") or args.cli_version or version
            info = verify_desktop_linux_tar(
                v, asset, version, cli_version, spec["arch"], spec["arches"]
            )
        elif kind == "dmg":
            cli_version = source.get("cli_version") or args.cli_version or version
            info = verify_dmg(
                v,
                asset,
                version,
                cli_version,
                spec["arch_label"],
                spec["arches"],
                args,
            )
        elif kind == "apk":
            version_code = source.get("android_version_code")
            if version_code is None:
                version_code = args.expected_build_number
            info = verify_apk(v, asset, version, version_code, args)
        else:
            raise VerifyError(f"unknown verifier kind {kind!r}")
        results.append(
            {
                "name": name,
                "sha256": actual_digest,
                "size": asset.stat().st_size,
                **info,
            }
        )
    return results


def verify_notes(v: Verification, args: argparse.Namespace, tag: str, version: str) -> None:
    if not args.release_notes:
        return
    path = Path(args.release_notes)
    if not path.is_file():
        raise VerifyError(f"release notes file does not exist: {path}")
    text = path.read_text(encoding="utf-8")
    v.check(bool(text.strip()), f"release notes {path.name} are non-empty")
    v.check(version in text, f"release notes mention version {version}")
    v.check(tag in text, f"release notes mention tag {tag}")
    placeholder = re.search(
        r"<(?:SHA-?256|SHA|COMMIT|BUILD|VERSION|TAG|FILL|ANDROID|CERT|SIGNING)[^>\n]*>",
        text,
        re.I,
    )
    v.check(
        placeholder is None,
        "release notes contain no unresolved placeholders"
        + (f" (found {placeholder.group(0)!r})" if placeholder else ""),
    )


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Verify DSH Connect component/migration releases against tag, source versions and release assets.",
        formatter_class=argparse.RawDescriptionHelpFormatter,
        epilog="""examples:
  # source/tag checks before building
  python3 scripts/verify-release.py --component cli --tag cli-v0.7.0 --repo . --commit "$GITHUB_SHA" --source-only

  # verify downloaded release assets for a component (run on a tag checkout)
  python3 scripts/verify-release.py --component cli --tag cli-v0.7.0 \\
      --repo . --commit "$(git rev-parse cli-v0.7.0^{commit})" --assets-dir release-assets

  python3 scripts/verify-release.py --component android --tag android-v0.7.0 \\
      --repo . --commit "$(git rev-parse android-v0.7.0^{commit})" \\
      --assets-dir release-assets --android-cert-sha256 "$ANDROID_CERT_SHA256"

  python3 scripts/verify-release.py --component ios --tag ios-v0.7.0 \\
      --repo . --commit "$(git rev-parse ios-v0.7.0^{commit})" --source-only
""",
    )
    parser.add_argument(
        "--component",
        choices=COMPONENTS,
        help="release component; inferred from --tag when omitted",
    )
    parser.add_argument("--tag", required=True, help="release tag, e.g. cli-v0.7.0 or v0.7.0")
    parser.add_argument("--version", help="expected stable X.Y.Z version; must match tag")
    parser.add_argument("--assets-dir", help="directory containing downloaded release assets")
    parser.add_argument("--repo", help="local git repository containing the release tag")
    parser.add_argument("--commit", help="expected commit SHA for the tag (SHA-1 or SHA-256)")
    parser.add_argument(
        "--source-only",
        action="store_true",
        help="only check tag/commit/source versions/build numbers and release notes template (no assets)",
    )
    parser.add_argument(
        "--expected-build-number",
        type=int,
        help="expected Android versionCode or iOS CURRENT_PROJECT_VERSION",
    )
    parser.add_argument(
        "--cli-version",
        help="dshctl version bundled in desktop packages (defaults to repo cli/Cargo.toml at tag or release version)",
    )
    parser.add_argument(
        "--android-cert-sha256",
        help="expected Android signing certificate SHA-256 (64 hex, colons accepted)",
    )
    parser.add_argument("--apksigner", help="path to Android apksigner")
    parser.add_argument("--aapt2", help="path to Android aapt2")
    parser.add_argument(
        "--release-notes",
        help="optional release notes file to check for version/tag and unresolved placeholders",
    )
    parser.add_argument(
        "--require-developer-id",
        action="store_true",
        help="require DMG app to be signed with Developer ID Application (macOS)",
    )
    parser.add_argument(
        "--expected-team-id",
        help="expected Apple Team ID with --require-developer-id",
    )
    parser.add_argument(
        "--require-notarized",
        action="store_true",
        help="require DMG app stapled/notarized (macOS)",
    )
    parser.add_argument("--json", action="store_true", help="print a JSON result")
    return parser


def main() -> int:
    parser = build_parser()
    args = parser.parse_args()
    v = Verification()
    try:
        tag_component, tag_version = parse_tag(args.tag)
        component = args.component or tag_component
        if component != tag_component:
            raise VerifyError(
                f"tag {args.tag!r} belongs to component {tag_component}, not {component}"
            )
        version = tag_version
        if args.version is not None:
            if not SEMVER_RE.fullmatch(args.version):
                raise VerifyError(f"--version must be stable X.Y.Z: {args.version!r}")
            if args.version != version:
                raise VerifyError(
                    f"--version {args.version} does not match tag {args.tag} ({version})"
                )
        if args.repo is None and args.commit is None:
            raise VerifyError("provide --repo and/or --commit so the release commit can be verified")
        commit = args.commit.lower() if args.commit else None
        if commit is not None and not COMMIT_RE.fullmatch(commit):
            raise VerifyError(f"--commit must be a full SHA-1/SHA-256 hex id: {args.commit!r}")
        if args.repo:
            repo = Path(args.repo)
            if not repo.is_dir():
                raise VerifyError(f"--repo is not a directory: {repo}")
            tag_commit, source_rev = git_commit_for_tag(repo, args.tag, commit)
            args.rev = source_rev
            if commit is not None:
                v.check(
                    commit == tag_commit,
                    f"tag {args.tag} commit {tag_commit} matches --commit {commit}",
                )
            else:
                commit = tag_commit
                v.check(True, f"tag {args.tag} points at {tag_commit}")
        if commit is None:
            raise VerifyError("could not determine release commit")

        v.data.update(
            {
                "component": component,
                "tag": args.tag,
                "version": version,
                "commit": commit,
            }
        )
        v.check(True, f"tag/version/commit shape verified: {args.tag} -> {version} @ {commit}")

        if component in ("ios", "migration") and not args.repo:
            raise VerifyError(
                f"{component} verification requires --repo to check source versions/build numbers"
            )
        if args.repo:
            source = verify_source(v, args, component, version)
            v.data["source"] = source
        else:
            source = {}
            if args.source_only:
                raise VerifyError("--source-only requires --repo to check source versions/build numbers")

        if args.source_only and args.assets_dir:
            raise VerifyError("--source-only cannot be combined with --assets-dir")
        if not args.source_only:
            assets = verify_assets(v, args, component, version, source)
            v.data["assets"] = assets
        verify_notes(v, args, args.tag, version)

        v.data["ok"] = True
        v.data["checks"] = v.checks
        v.data["warnings"] = v.warnings
        if args.json:
            print(json.dumps(v.data, ensure_ascii=False, indent=2, sort_keys=True))
        else:
            print(f"OK {args.tag} ({component} {version}) @ {commit}")
            for item in v.data.get("assets", []):
                print(f"  asset {item['name']} sha256={item['sha256']} ({item['size']} bytes)")
            if args.repo:
                print(f"  source {v.data.get('source', {})}")
            for warning in v.warnings:
                print(f"WARN {warning}", file=sys.stderr)
        return 0
    except VerifyError as error:
        message = str(error)
        if args.json:
            print(
                json.dumps(
                    {"ok": False, "error": message, "errors": v.errors or [message]},
                    ensure_ascii=False,
                    indent=2,
                    sort_keys=True,
                )
            )
        else:
            print(f"error: {message}", file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        print("error: interrupted", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
