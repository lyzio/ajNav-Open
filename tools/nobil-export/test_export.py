"""Tests for the NOBIL export (run: python3 -m unittest discover tools/nobil-export)."""

import gzip
import json
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(__file__))
import export  # noqa: E402


def station(sid, pos, conns, availability="Public", operator="Ionity", open24="Yes"):
    return {
        "csmd": {
            "id": 1, "name": f"Station {sid}", "Street": "Storgatan", "House_number": "1", "City": "Jönköping",
            "Operator": operator, "Owned_by": "Owner AB", "Number_charging_points": len(conns),
            "Position": pos, "Land_code": "SWE", "International_id": sid,
        },
        "attr": {
            "st": {
                "2": {"attrtypeid": "2", "attrname": "Availability", "trans": availability},
                "24": {"attrtypeid": "24", "attrname": "Open 24h", "trans": open24},
            },
            "conn": {
                str(i + 1): {
                    "4": {"attrtypeid": "4", "attrname": "Connection type", "trans": t},
                    "5": {"attrtypeid": "5", "attrname": "Charging capacity", "trans": cap},
                }
                for i, (t, cap) in enumerate(conns)
            },
        },
    }


class ExportTest(unittest.TestCase):
    def test_keeps_public_ccs_and_reads_power(self):
        s = station("SWE_1", "(57.7826,14.1618)", [("CCS/Combo", "150 kW DC"), ("Type 2", "22 kW - 400V 3-phase max 32A")])
        row = export.slim(s)
        self.assertEqual(row[0], "SWE_1")
        self.assertAlmostEqual(row[2], 57.7826)
        self.assertEqual(row[4], "Ionity")
        self.assertEqual(row[5], "Storgatan 1, Jönköping")
        self.assertEqual(row[7], 150.0)
        self.assertEqual(row[8], 1)

    def test_skips_non_ccs_private_and_bad_positions(self):
        self.assertIsNone(export.slim(station("A", "(57,14)", [("Type 2", "22 kW")])))
        self.assertIsNone(export.slim(station("B", "(57,14)", [("CCS/Combo", "50 kW")], availability="Visitors")))
        self.assertIsNone(export.slim(station("C", "nowhere", [("CCS/Combo", "50 kW")])))
        self.assertIsNone(export.slim(station("D", "(40.1,14)", [("CCS/Combo", "50 kW")])))

    def test_attributes_found_by_name_when_ids_differ(self):
        s = station("SWE_2", "(59.3,18.0)", [("CCS/Combo", "62,5 kW DC")])
        conn = s["attr"]["conn"]["1"]
        conn["99"] = conn.pop("5")
        self.assertEqual(export.slim(s)[7], 62.5)

    def test_build_is_stable_and_has_attribution(self):
        dumps = {"SWE": {"chargerstations": [station("SWE_1", "(57.7,14.1)", [("CCS/Combo", "50 kW")])]},
                 "NOR": {"chargerstations": [station("NOR_1", "(59.9,10.7)", [("CCS/Combo", "350 kW")])]}}
        data1, meta1 = export.build(dumps, "2026-12-01")
        data2, meta2 = export.build(dumps, "2026-12-01")
        self.assertEqual(meta1["sha256"], meta2["sha256"])
        self.assertEqual(meta1["counts"], {"SWE": 1, "NOR": 1})
        payload = json.loads(gzip.decompress(data1))
        self.assertEqual(payload["attribution"], "Data: NOBIL.no (CC BY 4.0)")
        self.assertEqual([r[0] for r in payload["stations"]], ["NOR_1", "SWE_1"])

    def test_missing_key_exits_without_calling_nobil(self):
        os.environ.pop("NOBIL_API_KEY", None)
        sys.argv = ["export.py", "--out", "/tmp/nobil-test-out"]
        self.assertEqual(export.main(), 2)


if __name__ == "__main__":
    unittest.main()
