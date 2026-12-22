from pathlib import Path
import hashlib
import json
import re
import zipfile

root = Path(__file__).resolve().parent.parent
directory = root / "source/plugins"
index_path = directory / "index.json"
index = json.loads(index_path.read_text(encoding="utf-8"))
for entry in index["plugins"]:
    plugin_id = entry["id"]
    path = directory / "manifests" / f"{plugin_id}.json"
    manifest = json.loads(path.read_text(encoding="utf-8"))
    version_file = directory / "versions" / f"{plugin_id}.properties"
    version = next(
        line.split("=", 1)[1].strip()
        for line in version_file.read_text(encoding="utf-8").splitlines()
        if line.startswith("version=")
    )
    manifest["version"] = entry["version"] = version
    assert manifest["pluginApiVersion"] == entry["pluginApiVersion"]
    assert re.fullmatch(
        r"(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)(?:-[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?(?:\+[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?",
        manifest["version"],
    )
    manifest["minHostVersion"] = "3.0.4"
    for platform, artifact in manifest["artifacts"].items():
        suffix = "-android" if platform == "android" else ""
        payload = directory / "artifacts" / f"source-{plugin_id}{suffix}.jar"
        assert payload.is_file(), payload
        with zipfile.ZipFile(payload) as archive:
            names = archive.namelist()
            if platform == "android":
                assert names == ["classes.dex"]
                assert archive.read("classes.dex").startswith(b"dex\n")
            else:
                assert any(name.endswith(".class") for name in names)
                assert "classes.dex" not in names
        artifact["url"] = (
            f"https://raw.githubusercontent.com/william12233/Wynime/source-plugin-{plugin_id}-v{version}/"
            f"source/plugins/artifacts/{payload.name}"
        )
        artifact["sha256"] = hashlib.sha256(payload.read_bytes()).hexdigest()
    path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
index_path.write_text(json.dumps(index, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print(f"Refreshed {len(index['plugins'])} JVM/Dex manifests and index versions")
