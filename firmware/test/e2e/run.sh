#!/bin/sh
# App setup -> config JSON -> the board's own parser and router, on the PC. Needs java, g++, python3, git.
set -e
cd "$(dirname "$0")"
[ -d aj ] || git clone -q --depth 1 -b v7.2.0 https://github.com/bblanchon/ArduinoJson aj
A=../../../ratcomms/src/main/java/app/ratcomms
javac -d out org/json/*.java stub/app/ratcomms/*.java $(sed "s|^|$A/|" ../../../ratcomms/pctest/sources.txt) $A/SetupCopy.java ../../../ratcomms/src/product/java/app/ratcomms/Product.java Gen.java
java -cp out:../../../ratcomms/src/main/resources app.ratcomms.Gen > configs.tsv   # resources: presets.json
python3 mk.py
g++ -std=c++17 -I. -Iaj/src -I../../src -fsanitize=address,undefined h.cpp ../../src/router.cpp ../../src/combo.cpp -o e2e
./e2e
