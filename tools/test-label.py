#!/usr/bin/env python3
"""Give non-Play fixed flavors distinct application and car-service labels."""
import sys
import xml.etree.ElementTree as ET

path, package = sys.argv[1:]
labels = {
    'com.mag.anyauto2.test': 'AnyAuto Test',
    'com.mag.anyauto2.oem': 'AnyAuto OEM',
}
if package in labels:
    android = '{http://schemas.android.com/apk/res/android}'
    ET.register_namespace('android', 'http://schemas.android.com/apk/res/android')
    tree = ET.parse(path)
    app = tree.getroot().find('application')
    app.set(android + 'label', labels[package])
    for service in app.findall('service'):
        if service.get(android + 'name') == 'com.mag.anyauto2.car.AnyAutoService':
            service.set(android + 'label', labels[package])
    tree.write(path, encoding='utf-8', xml_declaration=True)
