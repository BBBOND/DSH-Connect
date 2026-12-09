#!/usr/bin/env python3
"""Check the mobile translation resources without needing a device."""
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]

def android_strings(directory):
    nodes = ET.parse(directory / 'strings.xml').getroot()
    names = [node.attrib['name'] for node in nodes]
    assert len(names) == len(set(names)), f'Duplicate Android resource: {directory}'
    return {node.attrib['name']: ''.join(node.itertext()) for node in nodes if node.attrib.get('translatable') != 'false'}

def check():
    res = ROOT / 'android/app/src/main/res'
    en = android_strings(res / 'values')
    zh = android_strings(res / 'values-zh')
    assert en.keys() == zh.keys(), f'Android missing translations: {en.keys() ^ zh.keys()}'
    for key in en:
        assert en[key] and zh[key], key
        assert key == 'language_chinese' or not re.search(r'[\u4e00-\u9fff]', en[key]), f'Untranslated English Android string: {key}'
        assert sorted(re.findall(r'%\d+\$[sd]', en[key])) == sorted(re.findall(r'%\d+\$[sd]', zh[key])), key
    for relative in [str(path.relative_to(ROOT)) for target in ['DSHApp', 'ShareExtension'] for path in (ROOT / 'ios' / target / 'Resources').glob('*.xcstrings')]:
        catalog = json.loads((ROOT / relative).read_text())
        for key, entry in catalog['strings'].items():
            for language in ['en', 'zh-Hans']:
                unit = entry['localizations'][language]['stringUnit']
                assert unit['state'] == 'translated' and unit['value'], (relative, key, language)
                assert key.count('%@') == unit['value'].count('%@'), (key, language)
    print(f'Localization resources OK: {len(en)} Android strings; all iOS catalogs complete.')

if __name__ == '__main__':
    check()
