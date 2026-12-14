#!/usr/bin/env python3
"""Validate the DuckStreams release APK and its extension-repository entry."""

import argparse
import json
import struct
import zipfile
from pathlib import Path

PACKAGE = "eu.kanade.tachiyomi.animeextension.all.duckstreams"
PREFERENCE_STRINGS = (
    "Duck Streams manifest URL",
    "Preferred language",
    "Metadata manifest URL",
    "pref_streams",
    "pref_language",
    "pref_meta",
)


def u16(data, offset):
    return struct.unpack_from("<H", data, offset)[0]


def u32(data, offset):
    return struct.unpack_from("<I", data, offset)[0]


def string_pool(data, offset, header_size):
    count = u32(data, offset + 8)
    flags = u32(data, offset + 16)
    strings_start = u32(data, offset + 20)
    utf8 = bool(flags & 0x100)
    strings = []

    def length8(pos):
        first = data[pos]
        if first & 0x80:
            return ((first & 0x7F) << 8) | data[pos + 1], pos + 2
        return first, pos + 1

    def length16(pos):
        first = u16(data, pos)
        if first & 0x8000:
            return ((first & 0x7FFF) << 16) | u16(data, pos + 2), pos + 4
        return first, pos + 2

    for index in range(count):
        pos = offset + strings_start + u32(data, offset + header_size + index * 4)
        if utf8:
            _, pos = length8(pos)
            length, pos = length8(pos)
            value = data[pos : pos + length].decode("utf-8", "replace")
        else:
            length, pos = length16(pos)
            value = data[pos : pos + length * 2].decode("utf-16le", "replace")
        strings.append(value)
    return strings


def parse_binary_manifest(data):
    strings = []
    elements = []
    offset = 8
    while offset + 8 <= len(data):
        chunk_type = u16(data, offset)
        header_size = u16(data, offset + 2)
        chunk_size = u32(data, offset + 4)
        if chunk_size < 8 or offset + chunk_size > len(data):
            raise ValueError("Malformed binary AndroidManifest.xml")

        if chunk_type == 0x0001:
            strings = string_pool(data, offset, header_size)
        elif chunk_type == 0x0102:
            name_index = u32(data, offset + 20)
            attribute_start = u16(data, offset + 24)
            attribute_size = u16(data, offset + 26)
            attribute_count = u16(data, offset + 28)
            name = strings[name_index]
            attributes = {}
            base = offset + 16 + attribute_start
            for index in range(attribute_count):
                attr = base + index * attribute_size
                attr_name = strings[u32(data, attr + 4)]
                raw_index = u32(data, attr + 8)
                value_type = data[attr + 15]
                value_data = u32(data, attr + 16)
                raw_value = strings[raw_index] if raw_index != 0xFFFFFFFF else None
                attributes[attr_name] = (raw_value, value_type, value_data)
            elements.append((name, attributes))
        offset += chunk_size
    return elements


def resource_exists(resources, resource_id):
    if u16(resources, 0) != 0x0002:
        raise ValueError("APK does not contain a binary Android resource table")
    offset = u16(resources, 2)
    while offset + 8 <= len(resources):
        chunk_type = u16(resources, offset)
        header_size = u16(resources, offset + 2)
        chunk_size = u32(resources, offset + 4)
        if chunk_size < 8 or offset + chunk_size > len(resources):
            raise ValueError("Malformed resources.arsc")
        if chunk_type == 0x0200:
            package_id = u32(resources, offset + 8)
            type_id_offset = u32(resources, offset + 284) if header_size >= 288 else 0
            child = offset + header_size
            while child + 8 <= offset + chunk_size:
                child_type = u16(resources, child)
                child_header = u16(resources, child + 2)
                child_size = u32(resources, child + 4)
                if child_size < 8 or child + child_size > offset + chunk_size:
                    raise ValueError("Malformed resource package")
                if child_type == 0x0201 and child_header >= 20:
                    type_id = resources[child + 8] + type_id_offset
                    flags = resources[child + 9]
                    entry_count = u32(resources, child + 12)
                    entries_start = u32(resources, child + 16)
                    offsets_start = child + child_header
                    if flags & 0x01:  # Sparse entry-offset table.
                        entries = (
                            (u16(resources, offsets_start + i * 4), u16(resources, offsets_start + i * 4 + 2) * 4)
                            for i in range(entry_count)
                        )
                    elif flags & 0x02:  # 16-bit entry-offset table.
                        entries = (
                            (i, u16(resources, offsets_start + i * 2) * 4)
                            for i in range(entry_count)
                            if u16(resources, offsets_start + i * 2) != 0xFFFF
                        )
                    else:
                        entries = (
                            (i, u32(resources, offsets_start + i * 4))
                            for i in range(entry_count)
                            if u32(resources, offsets_start + i * 4) != 0xFFFFFFFF
                        )
                    for entry_index, entry_offset in entries:
                        if entry_offset < 0:
                            continue
                        candidate = (package_id << 24) | (type_id << 16) | entry_index
                        if candidate == resource_id and child + entries_start + entry_offset < child + child_size:
                            return True
                child += child_size
        offset += chunk_size
    return False


def validate_apk(apk_path, expected_version_code, expected_version):
    with zipfile.ZipFile(apk_path) as apk:
        names = apk.namelist()
        manifest = parse_binary_manifest(apk.read("AndroidManifest.xml"))
        root = next(attrs for name, attrs in manifest if name == "manifest")
        app = next(attrs for name, attrs in manifest if name == "application")
        metadata = {
            attrs["name"][0]: attrs["value"]
            for name, attrs in manifest
            if name == "meta-data" and "name" in attrs and "value" in attrs
        }
        features = {
            attrs["name"][0]
            for name, attrs in manifest
            if name == "uses-feature" and "name" in attrs
        }

        package = root["package"][0]
        version_name = root["versionName"][0]
        version_code = root["versionCode"][2]
        if package != PACKAGE:
            raise ValueError(f"Unexpected package name: {package}")
        if version_name != expected_version or version_code != expected_version_code:
            raise ValueError(
                f"APK version {version_name}/code {version_code} does not match "
                f"expected {expected_version}/code {expected_version_code}"
            )
        if "tachiyomi.animeextension" not in features:
            raise ValueError("APK is missing the anime-extension feature declaration")
        if metadata.get("tachiyomi.animeextension.class", (None,))[0] != ".ExtensionGenerated":
            raise ValueError("APK is missing the generated extension entry point")
        if metadata.get("aniyomix.extensionLib", (None,))[2] != 16:
            raise ValueError("APK does not declare extensions-lib 16")

        icon_id = app.get("icon", (None, 0, 0))[2]
        if app.get("icon", (None, 0, 0))[1] != 0x01 or not resource_exists(apk.read("resources.arsc"), icon_id):
            raise ValueError("APK application icon reference does not resolve")

        dex_files = [name for name in names if name.endswith(".dex")]
        if not dex_files:
            raise ValueError("APK contains no DEX files")
        dex = b"".join(apk.read(name) for name in dex_files)
        missing = [value for value in PREFERENCE_STRINGS if value.encode() not in dex]
        if missing:
            raise ValueError("APK is missing preference strings: " + ", ".join(missing))

        return package, version_name, version_code


def validate_index(index_path, apk_path, expected_version_code, expected_version):
    index = json.loads(Path(index_path).read_text(encoding="utf-8"))
    if len(index) != 1:
        raise ValueError("Repository index must contain exactly one DuckStreams entry")
    entry = index[0]
    expected = {
        "pkg": PACKAGE,
        "apk": "duckstreams.apk",
        "code": expected_version_code,
        "version": expected_version,
    }
    for key, value in expected.items():
        if entry.get(key) != value:
            raise ValueError(f"Repository index {key} is {entry.get(key)!r}, expected {value!r}")
    if Path(apk_path).name.lower() != "duckstreams.apk":
        raise ValueError("Published APK must be named duckstreams.apk")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("apk")
    parser.add_argument("--expected-version-code", type=int, required=True)
    parser.add_argument("--expected-version", required=True)
    parser.add_argument("--index")
    args = parser.parse_args()

    package, version, code = validate_apk(args.apk, args.expected_version_code, args.expected_version)
    if args.index:
        validate_index(args.index, args.apk, args.expected_version_code, args.expected_version)
    print(f"Verified {package} {version} (code {code}); settings, entry point, lib version and icon are present.")
    if args.index:
        print("Verified repository index package, APK path, and version metadata.")


if __name__ == "__main__":
    main()
