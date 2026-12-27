import os
import re
import sys

ROOT = os.path.join(os.path.dirname(__file__), "..")
PAIRS = [
    ("src/main/res/layout/activity_main.xml", "src/main/java/org/aegisguard/android/MainActivity.java"),
    ("src/main/res/layout/activity_settings.xml", "src/main/java/org/aegisguard/android/SettingsActivity.java"),
]

had_error = False
for xml_rel, java_rel in PAIRS:
    with open(os.path.join(ROOT, xml_rel), "r", encoding="utf-8") as f:
        xml_content = f.read()
    with open(os.path.join(ROOT, java_rel), "r", encoding="utf-8") as f:
        java_content = f.read()

    xml_ids = set(re.findall(r'android:id="@\+id/([a-zA-Z0-9_]+)"', xml_content))
    java_ids = set(re.findall(r'R\.id\.([a-zA-Z0-9_]+)', java_content))
    missing = sorted(java_ids - xml_ids)

    print(f"[{os.path.basename(xml_rel)} <-> {os.path.basename(java_rel)}] XML IDs: {len(xml_ids)}, Java IDs: {len(java_ids)}, Missing: {missing}")
    if missing:
        had_error = True

if had_error:
    sys.exit(1)
