#!/bin/sh
# The app's logic that has no Android in it, tested on the PC: home screen groups, feature map. Needs java.
# Uses the small org.json stand-in from the firmware end-to-end test.
set -e
cd "$(dirname "$0")"
A=../src/main/java/app/ratcomms
J=../../firmware/test/e2e/org/json
S=../../firmware/test/e2e/stub/app/ratcomms   # stand-ins for the Android-only classes Job needs
rm -rf out
javac -d out $J/*.java $S/*.java ../src/product/java/app/ratcomms/Product.java $(cat sources.txt | sed "s|^|$A/|") *.java
for t in $(ls *Test.java | sed 's/.java$//'); do java -ea -cp out:../src/main/resources app.ratcomms.$t; done   # resources: presets.json, boards.json
echo "PC tests passed"
