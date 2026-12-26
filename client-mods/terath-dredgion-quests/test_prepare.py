"""Offline unit tests for Terath Dredgion Quest.pak + Special01 prepare/verify."""
from __future__ import annotations

import io
import json
import sys
import tempfile
import unittest
from pathlib import Path
from xml.etree import ElementTree as ET
import zipfile

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import prepare as terath  # noqa: E402
from codec import encode_pak  # noqa: E402


def _make_quest_elem(qid: str, race: str, min_lv: str, max_lv: str, rep: str = "1") -> ET.Element:
    q = ET.Element("quest")
    for k, v in (
        ("id", qid),
        ("race_permitted", race),
        ("minlevel_permitted", min_lv),
        ("maxlevel_permitted", max_lv),
        ("client_level", min_lv),
        ("max_repeat_count", rep),
    ):
        ET.SubElement(q, k).text = v
    return q


def _build_fixture(root: Path, *, main_max: str = "60", special_max: str = "60", extra_special: bool = False):
    client = root / "client"
    server_xml = root / "quest_data.xml"
    sroot = ET.Element("quests")
    croot_main = ET.Element("quests")
    croot_spec = ET.Element("quests")

    for qid in terath.TERATH_QUEST_IDS:
        is_elyos = qid.startswith("3060")
        s_race = "ELYOS" if is_elyos else "ASMODIANS"
        c_race = "pc_light" if is_elyos else "pc_dark"
        rep = "1" if qid in ("30600", "30610") else "255"
        ET.SubElement(sroot, "quest", id=qid, name=f"Q_{qid}", race_permitted=s_race,
                      minlevel_permitted="56", maxlevel_permitted="65", max_repeat_count=rep)
        croot_main.append(_make_quest_elem(qid, c_race, "56", main_max, rep))
        croot_spec.append(_make_quest_elem(qid, c_race, "56", special_max, rep))

    for qid in terath.DUPLICATE_61_65_IDS:
        is_elyos = int(qid) <= 80605
        s_race = "ELYOS" if is_elyos else "ASMODIANS"
        c_race = "pc_light" if is_elyos else "pc_dark"
        ET.SubElement(sroot, "quest", id=qid, name=f"DUP_{qid}", race_permitted=s_race,
                      minlevel_permitted="61", maxlevel_permitted="65", max_repeat_count="1")
        croot_main.append(_make_quest_elem(qid, c_race, "61", "65", "1"))
        croot_spec.append(_make_quest_elem(qid, c_race, "61", "65", "1"))

    # Add an unrelated quest + a CustomQuests owned quest on main only.
    croot_main.append(_make_quest_elem("999", "pc_light", "10", "15", "1"))
    croot_main.append(_make_quest_elem("14979", "pc_light", "1", "65", "1"))
    croot_spec.append(_make_quest_elem("999", "pc_light", "10", "15", "1"))

    server_xml.write_bytes(ET.tostring(sroot, encoding="utf-8", xml_declaration=True))

    def write_pak(rel: str, members: dict[str, bytes]) -> None:
        dest = client / rel
        dest.parent.mkdir(parents=True, exist_ok=True)
        buf = io.BytesIO()
        with zipfile.ZipFile(buf, "w", compression=zipfile.ZIP_DEFLATED) as zf:
            for name, payload in members.items():
                zf.writestr(name, payload)
        dest.write_bytes(encode_pak(buf.getvalue()))

    ddq = ET.Element("data_driven_quests")
    ET.SubElement(ET.SubElement(ddq, "item"), "id").text = "50000"
    write_pak(terath.QUEST_ARCHIVE, {
        terath.QUEST_ENTRY: terath.encode_binary_xml(croot_main),
        "data_driven_quest.xml": terath.encode_binary_xml(ddq),
        "untouched.txt": b"keep-me-byte-identical",
    })
    write_pak(terath.SPECIAL01_ARCHIVE, {
        terath.SPECIAL01_ENTRY: terath.encode_binary_xml(croot_spec),
    })
    if extra_special:
        write_pak("Data/Special02/Quest/Quest.pak", {
            "quest_special02.xml": terath.encode_binary_xml(croot_spec),
        })

    custom = client / "Mods/CustomQuests/installed.json"
    custom.parent.mkdir(parents=True, exist_ok=True)
    custom.write_text(json.dumps({"Owned": {"q:14979": True}}), encoding="utf-8")
    return client, server_xml


class TerathPrepareTests(unittest.TestCase):
    def test_patches_both_main_and_special01_and_verifies(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            client, server_xml = _build_fixture(root, main_max="60", special_max="60")
            out = root / "stage"
            manifest = terath.prepare(client, out, server_xml)
            self.assertEqual(len(manifest["archives"]), 2)
            self.assertEqual(manifest["changedQuestCount"], 10)
            self.assertEqual(manifest["totalChangedQuestCount"], 20)
            verified = terath.verify_staged(client, out, server_xml)
            self.assertEqual(verified["totalChangedQuestCount"], 20)

    def test_idempotent_when_main_already_65_and_special01_is_60(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            client, server_xml = _build_fixture(root, main_max="65", special_max="60")
            main_before = (client / terath.QUEST_ARCHIVE).read_bytes()
            out = root / "stage"
            manifest = terath.prepare(client, out, server_xml)
            self.assertEqual(manifest["changedQuestCount"], 0)
            self.assertEqual(manifest["totalChangedQuestCount"], 10)
            self.assertEqual((out / terath.QUEST_ARCHIVE).read_bytes(), main_before)
            terath.verify_staged(client, out, server_xml)

    def test_rejects_unexpected_special02_pak(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            client, server_xml = _build_fixture(root, extra_special=True)
            with self.assertRaisesRegex(AssertionError, "Special02"):
                terath.prepare(client, root / "stage", server_xml)

    def test_rejects_tampered_staged_special01(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            client, server_xml = _build_fixture(root)
            out = root / "stage"
            terath.prepare(client, out, server_xml)
            spec = out / terath.SPECIAL01_ARCHIVE
            spec.write_bytes(spec.read_bytes() + b"x")
            with self.assertRaisesRegex(AssertionError, "Special01"):
                terath.verify_staged(client, out, server_xml)

    def test_rejects_custom_quest_overlap(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            client, server_xml = _build_fixture(root)
            (client / "Mods/CustomQuests/installed.json").write_text(
                json.dumps({"Owned": {"q:30600": True}}), encoding="utf-8"
            )
            with self.assertRaisesRegex(AssertionError, "30600"):
                terath.prepare(client, root / "stage", server_xml)

    def test_rejects_unexpected_maxlevel_value(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            client, server_xml = _build_fixture(root, special_max="59")
            with self.assertRaisesRegex(AssertionError, "59"):
                terath.prepare(client, root / "stage", server_xml)


if __name__ == "__main__":
    unittest.main(verbosity=2)
